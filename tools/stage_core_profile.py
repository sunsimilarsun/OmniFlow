#!/usr/bin/env python3
"""Stage an isolated Core-only Flutter/Android build.

No optional source file is copied into the new project. Extraction is gated on
the current source dependency audit; it cannot manufacture a successful APK.
Use --preflight to inspect blockers without requiring Flutter/Android SDK.
"""
from __future__ import annotations

import argparse
import json
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET
import zipfile

from module_boundary_guard import (BoundaryError, KOTLIN_NONCODE, load, report,
                                   kotlin_code_tokens, kotlin_top_level_symbols)
from module_build_profile import ProfileRejected, load_profile, write_asset

ANDROID_PACKAGE = "dev.omniflow.omniflow"
ZIP_HOST_KEEP_RULES = "modules/proguard/omniflow_zip_host_v1.pro"
ANDROID_DIR = "android/app/src/main"
NATIVE_TARGET = "kotlin/dev/omniflow/omniflow"
CORE_RESOURCES = (
    "native/android/res/xml/omniflow_accessibility_service.xml",
    "native/android/res/values/omniflow_accessibility_strings.xml",
    "native/android/res/values/omniflow_glass_theme.xml",
)


def stage_media_resources(bridge: Path, project: Path) -> dict:
    """Prelink the pinned resource closure, without adding a Media engine."""
    from media_resource_bridge import load_inputs
    manifest, symbols = load_inputs(bridge / "resource-inputs.json")
    target = project / "android/app/media-resource-bridge"
    target.mkdir(parents=True)
    shutil.copyfile(bridge / "resource-inputs.json", target / "resource-inputs.json")
    keep = set()
    dependencies = []
    # Older AndroidX AARs publish transitive R symbols. Resolve resource names
    # across the whole pinned closure, not just the AAR declaring each field.
    styles = {}
    for record in manifest["inputs"]:
        with zipfile.ZipFile(bridge / record["resourceAar"]) as aar:
            for name in aar.namelist():
                if name.startswith("res/values") and name.endswith(".xml"):
                    for style in ET.fromstring(aar.read(name)).findall("style"):
                        original = style.attrib["name"]
                        styles[original.replace(".", "_")] = original
    for record, (_, parsed) in zip(manifest["inputs"], symbols, strict=True):
        for key in ("resourceAar", "symbols"):
            destination = target / record[key]
            destination.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(bridge / record[key], destination)
        for kind, field in parsed["scalars"]:
            if kind == "style" and field not in styles:
                raise CoreStageRejected("Media style resource name unresolved: " + field)
            keep.add("@" + kind + "/" + (styles[field] if kind == "style" else field))
            if kind == "style":
                # AGP's resource shrinker indexes style names by their R field
                # spelling; XML's dotted names alone miss otherwise-unused styles.
                keep.add("@style/" + field)
        dependencies.append('    implementation(files("media-resource-bridge/' + record["resourceAar"] + '"))')
    resource = project / ANDROID_DIR / "res/raw/omniflow_media_keep.xml"
    resource.parent.mkdir(parents=True, exist_ok=True)
    element = ET.Element("resources", {"xmlns:tools": "http://schemas.android.com/tools",
                                      "tools:keep": ",".join(sorted(keep))})
    resource.write_bytes(ET.tostring(element, encoding="utf-8", xml_declaration=True))
    with (project / "android/app/build.gradle.kts").open("a", encoding="utf-8") as stream:
        stream.write("\n// Signed ZIP resources; AARs contain zero implementation classes.\ndependencies {\n" +
                     "\n".join(dependencies) + "\n}\n")
    return {"media3Version": manifest["media3Version"],
            "resourceCount": len({key for _, parsed in symbols for key in parsed["scalars"]}),
            "implementationClasses": 0, "inputs": [
                {key: record[key] for key in ("artifact", "sourceSha256", "resourceAarSha256", "symbolsSha256")}
                for record in manifest["inputs"]]}


def zip_abi_plan(root: Path, owners: dict[str, str]) -> list[dict]:
    """Conservative source ABI inventory, not a claim of runtime verification.

    Signed feature DEX links Core without going through R8 with the APK. Keep
    the public/protected API of Core types mentioned by feature sources, plus
    nested Kotlin classes. Included descriptor classes preserve signature types.
    Kotlin top-level helpers need their generated file facade as well.
    """
    consumers = {name: kotlin_code_tokens((root / name).read_text(encoding="utf-8"))
                 for name, owner in owners.items()
                 if owner not in {"core", "full_shell"} and name.endswith(".kt")}
    result = []
    for source, owner in sorted(owners.items()):
        if owner != "core" or not source.endswith(".kt"):
            continue
        raw = (root / source).read_text(encoding="utf-8")
        package = re.search(r"(?m)^\s*package\s+([A-Za-z0-9_.]+)", raw)
        if package is None:
            raise CoreStageRejected("Core Kotlin package missing: " + source)
        code = KOTLIN_NONCODE.sub(lambda match: " " * len(match.group(0)), raw)
        symbols = kotlin_top_level_symbols(raw)
        for symbol in sorted(symbols):
            references = sorted(name for name, tokens in consumers.items() if symbol in tokens)
            if references:
                result.append({"class": package.group(1) + "." + symbol,
                               "source": source, "referencedBy": references})
        # Top-level functions/properties compile into <filename>Kt, not a class
        # matching the source token. Preserve only facades used by a feature.
        functions = set(re.findall(r"(?m)^(?:(?:public|internal|inline|suspend|tailrec|operator|infix|const)\s+)*(?:fun|val|var)\s+(\w+)", code))
        references = sorted(name for name, tokens in consumers.items() if functions & tokens)
        if references:
            jvm_name = re.search(r'@file:JvmName\("([A-Za-z0-9_]+)"\)', raw)
            facade = jvm_name.group(1) if jvm_name else Path(source).stem + "Kt"
            result.append({"class": package.group(1) + "." + facade,
                           "source": source, "referencedBy": references})
    return result


def write_zip_abi_rules(root: Path, destination: Path) -> list[dict]:
    _, owners = load(root)
    inventory = zip_abi_plan(root, owners)
    lines = ["# Generated from Core symbols referenced by optional module sources.",
             "# Preserve external inheritance; private implementation remains eligible for R8."]
    for item in inventory:
        lines.append("# " + item["source"])
        for suffix in ("", "$*"):
            lines.append("-keep,includedescriptorclasses class " +
                         item["class"] + suffix + " { public *; protected *; }")
    destination.write_text("\n".join(lines) + "\n", encoding="utf-8")
    return inventory


def configure_core_gradle(path: Path, *, release_signing: str) -> None:
    if release_signing not in {"local-test", "production"}:
        raise CoreStageRejected("Unknown release signing purpose")
    text = path.read_text(encoding="utf-8")
    if text.count("minSdk = flutter.minSdkVersion") != 1:
        raise CoreStageRejected("Unexpected generated minSdk configuration")
    text = text.replace("minSdk = flutter.minSdkVersion", "minSdk = 24", 1)
    signing = '''
    signingConfigs.getByName("debug") {
        System.getenv("OMNIFLOW_TEST_KEYSTORE")?.let { storeFile = file(it) }
    }
''' if release_signing == "local-test" else '''
    signingConfigs.create("omniflowProduction") {
        storeFile = file(requireNotNull(System.getenv("OMNIFLOW_RELEASE_KEYSTORE")))
        keyAlias = requireNotNull(System.getenv("OMNIFLOW_RELEASE_KEY_ALIAS"))
        storePassword = requireNotNull(System.getenv("OMNIFLOW_RELEASE_STORE_PASSWORD"))
        keyPassword = requireNotNull(System.getenv("OMNIFLOW_RELEASE_KEY_PASSWORD"))
    }
'''
    signing_name = "debug" if release_signing == "local-test" else "omniflowProduction"
    path.write_text(text + "\n// OmniFlow isolated Core release configuration.\nandroid {\n" +
        signing + '''    buildTypes.configureEach {
        ndk {
            // Flutter sets per-build-type filters; override those for plugin JNI too.
            abiFilters.clear()
            abiFilters.add("arm64-v8a")
        }
    }
    buildTypes {
        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles("omniflow_zip_host_v1.pro")
            proguardFiles("omniflow_zip_references.pro")
            signingConfig = signingConfigs.getByName("''' + signing_name + '''")
        }
    }
}
// ZIP dependencies carry Kotlin's JVM migration annotation in DEX metadata.
// Keep the shared definition in Core, alongside the existing Kotlin ABI.
dependencies {
    implementation("org.jetbrains.kotlin:kotlin-annotations-jvm:2.1.0")
}
''', encoding="utf-8")


class CoreStageRejected(ValueError):
    pass


def core_dependencies(root: Path, source_paths: list[str]) -> dict[str, str]:
    """Resolve only packages imported by selected sources, using the real lock."""
    packages: set[str] = set()
    for rel in source_paths:
        if rel.startswith("lib/"):
            code = (root / rel).read_text(encoding="utf-8")
            packages.update(re.findall(
                r"(?:import|export)\s+['\"]package:([a-z][a-z0-9_]*)/", code))
    packages.difference_update({"flutter", "omniflow"})
    if not packages:
        return {}
    lock = (root / "pubspec.lock").read_text(encoding="utf-8")
    dependencies: dict[str, str] = {}
    for package in sorted(packages):
        entry = re.search(r"^  " + re.escape(package) +
                          r":\n((?:    .*\n)+)", lock, re.M)
        version = None if entry is None else re.search(
            r'^    version: "([0-9][^"]*)"$', entry.group(1), re.M)
        if version is None:
            raise CoreStageRejected("Core package is missing from lock: " + package)
        dependencies[package] = version.group(1)
    return dependencies


def plan(root: Path) -> dict:
    catalog, owners = load(root)
    compiled = report(root, catalog, owners, {"core"})
    core = sorted(path for path, owner in owners.items() if owner == "core")
    if "lib/main_core.dart" not in core:
        raise CoreStageRejected("Core-only Flutter target is unowned")
    if "native/android/MainActivity.kt" not in core:
        raise CoreStageRejected("Core native entry is unowned")
    if "native/android/RouterEntryActivity.kt" not in core:
        raise CoreStageRejected("Core Router entry is unowned")
    for resource in CORE_RESOURCES:
        file = root / resource
        if not file.is_file() or file.is_symlink():
            raise CoreStageRejected("Missing or unsafe Core resource: " + resource)
    if not (root / ZIP_HOST_KEEP_RULES).is_file():
        raise CoreStageRejected("Missing R8 keep rules for stable ZIP host ABI")
    profile = load_profile(root, "core")
    return {
        "profile": "core",
        "flutterTarget": "lib/main_core.dart",
        "coreSourceCount": len(core),
        "sourcePaths": core,
        "excludedModuleSources": len(owners) - len(core),
        "installedModules": profile["installedModules"],
        "referenceBlockers": compiled["sourceProfileBlockers"],
        "compileValidated": False,
        "apkGenerated": False,
    }


def patch_manifest(path: Path) -> None:
    # Only touches a fresh flutter-create host inside our private staging dir.
    text = path.read_text(encoding="utf-8")
    import re
    pattern = re.compile(
        r'<activity\b[^>]*android:name="\.MainActivity"[^>]*>.*?</activity>',
        re.DOTALL,
    )
    matches = list(pattern.finditer(text))
    if len(matches) != 1:
        raise CoreStageRejected("Expected one generated Flutter Activity")
    old = matches[0].group(0)
    if old.count("android.intent.category.LAUNCHER") != 1:
        raise CoreStageRejected("Unexpected Flutter launcher filters")
    launcher = re.compile(
        r'<intent-filter\b[^>]*>.*?android.intent.category.LAUNCHER.*?</intent-filter>',
        re.DOTALL,
    )
    replaced, count = launcher.subn("", old)
    if count != 1 or 'android:exported="true"' not in replaced:
        raise CoreStageRejected("Generated MainActivity is not safe to rewrite")
    replaced = replaced.replace('android:exported="true"', 'android:exported="false"', 1)
    replaced = replaced.replace('android:theme="@style/LaunchTheme"',
                                'android:theme="@style/OmniFlowGlassLaunchTheme"', 1)
    replaced = replaced.replace('android:resource="@style/NormalTheme"',
                                'android:resource="@style/OmniFlowGlassTheme"', 1)
    replaced = replaced.replace('android:taskAffinity=""',
                                'android:taskAffinity="dev.omniflow.omniflow.workspace"', 1)
    text = text[:matches[0].start()] + replaced + text[matches[0].end():]
    if ".RouterEntryActivity" in text:
        raise CoreStageRejected("Generated host unexpectedly already contains Router")
    router = """        <activity
            android:name=".RouterEntryActivity"
            android:exported="true"
            android:theme="@style/OmniFlowRouterTheme"
            android:launchMode="singleTask"
            android:taskAffinity="dev.omniflow.omniflow.router"
            android:excludeFromRecents="true"
            android:windowSoftInputMode="adjustResize">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
            <intent-filter>
                <action android:name="android.intent.action.VIEW" />
                <category android:name="android.intent.category.DEFAULT" />
                <category android:name="android.intent.category.BROWSABLE" />
                <data android:scheme="http" />
                <data android:scheme="https" />
            </intent-filter>
            <intent-filter>
                <action android:name="android.intent.action.SEND" />
                <category android:name="android.intent.category.DEFAULT" />
                <data android:mimeType="text/plain" />
            </intent-filter>
            <intent-filter>
                <action android:name="android.intent.action.PROCESS_TEXT" />
                <category android:name="android.intent.category.DEFAULT" />
                <data android:mimeType="text/plain" />
            </intent-filter>
        </activity>
"""
    service = """        <service
            android:name=".OmniFlowAccessibilityService"
            android:label="@string/omniflow_accessibility_label"
            android:exported="true"
            android:permission="android.permission.BIND_ACCESSIBILITY_SERVICE">
            <intent-filter>
                <action android:name="android.accessibilityservice.AccessibilityService" />
            </intent-filter>
            <meta-data android:name="android.accessibilityservice"
                android:resource="@xml/omniflow_accessibility_service" />
        </service>
"""
    if text.count("</application>") != 1:
        raise CoreStageRejected("Unexpected application tag structure")
    text = text.replace("</application>", router + service + "</application>", 1)
    permissions = """    <uses-permission android:name="android.permission.READ_CONTACTS" />
    <uses-permission android:name="android.permission.READ_CALENDAR" />
"""
    if text.count("<application") != 1:
        raise CoreStageRejected("Unexpected application opening")
    # Android 11+ hides unrelated launcher activities without this scoped query.
    # Do not request QUERY_ALL_PACKAGES or optional feature permissions.
    launcher_query = """    <queries>
        <intent>
            <action android:name="android.intent.action.MAIN" />
            <category android:name="android.intent.category.LAUNCHER" />
        </intent>
      <intent><action android:name="org.adw.launcher.THEMES" /></intent>
      <intent><action android:name="android.intent.action.MAIN" /><category android:name="android.intent.category.HOME" /></intent>
      <intent><action android:name="org.adw.ActivityStarter.THEMES" /></intent>
      <intent><action android:name="com.novalauncher.THEME" /></intent>
      <intent><action android:name="com.gau.go.launcherex.theme" /></intent>
      <intent><action android:name="com.dlto.atom.launcher.THEME" /></intent>
      <intent><action android:name="ch.deletescape.lawnchair.ICONPACK" /></intent>
      <intent><action android:name="android.intent.action.MAIN" /><category android:name="com.anddoes.launcher.THEME" /></intent>
    </queries>
"""
    text = text.replace("<application", permissions + launcher_query + "    <application", 1)
    # ZIP proof-of-concept is a private Core Activity; unlike Split installs it
    # never invokes PackageInstaller or requests unknown-app-install permission.
    zip_probe = """        <activity
            android:name=".BrowserHostActivity"
            android:exported="false"
            android:theme="@android:style/Theme.Material.Light.NoActionBar" />
        <activity android:name=".ZipProbeInstallActivity"
            android:exported="false"
            android:theme="@android:style/Theme.Material.Light.NoActionBar" />
        <!-- Generic native screens and non-foreground short jobs. -->
        <activity android:name=".ModuleHostActivity"
            android:exported="false"
            android:theme="@android:style/Theme.Material.Light.NoActionBar" />
        <service android:name=".ModuleHostService" android:exported="false" />

        <!-- Media3 components are declared but DISABLED until a signed
             Media ZIP passes complete ABI verification. The API 28+ factory
             resolves exact class names; no Media3 implementation is in Core. -->
        <activity android:name=".MediaPlayerActivity" android:enabled="false"
            android:exported="false" android:supportsPictureInPicture="true"
            android:theme="@android:style/Theme.Material.Light.NoActionBar"
            android:configChanges="orientation|screenSize|smallestScreenSize|screenLayout" />
        <activity android:name=".MediaDownloadsActivity" android:enabled="false"
            android:exported="false"
            android:theme="@android:style/Theme.Material.Light.NoActionBar" />
        <activity android:name=".MediaShareActivity" android:enabled="false"
            android:exported="true"
            android:theme="@android:style/Theme.Material.Light.NoActionBar">
            <intent-filter>
                <action android:name="android.intent.action.SEND" />
                <category android:name="android.intent.category.DEFAULT" />
                <data android:mimeType="text/plain" />
            </intent-filter>
        </activity>
        <service android:name=".MediaPlaybackService" android:enabled="false"
            android:exported="false" android:foregroundServiceType="mediaPlayback">
            <intent-filter>
                <action android:name="androidx.media3.session.MediaSessionService" />
            </intent-filter>
        </service>
        <service android:name=".MediaDownloadService" android:enabled="false"
            android:exported="false" android:foregroundServiceType="dataSync">
            <intent-filter>
                <action android:name="androidx.media3.exoplayer.downloadService.action.RESTART" />
                <category android:name="android.intent.category.DEFAULT" />
            </intent-filter>
        </service>
        <service android:name="androidx.media3.exoplayer.scheduler.PlatformScheduler$PlatformSchedulerService"
            android:permission="android.permission.BIND_JOB_SERVICE"
            android:enabled="false" android:exported="true" />
        <receiver android:name=".PlayerPipActionReceiver"
            android:enabled="false" android:exported="false" />
        <receiver android:name=".TodoAlarmReceiver"
            android:enabled="false" android:exported="false">
            <intent-filter>
                <action android:name="android.intent.action.BOOT_COMPLETED" />
                <action android:name="android.intent.action.TIME_SET" />
                <action android:name="android.intent.action.TIMEZONE_CHANGED" />
                <action android:name="android.intent.action.MY_PACKAGE_REPLACED" />
            </intent-filter>
        </receiver>
        <!-- The launcher role appears in system settings only after Home
             passes signed ZIP verification and the component is enabled. -->
        <activity android:name=".OmniHomeActivity"
            android:enabled="false" android:exported="true"
            android:theme="@android:style/Theme.Material.Light.NoActionBar">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.HOME" />
                <category android:name="android.intent.category.DEFAULT" />
            </intent-filter>
        </activity>
"""
    text = text.replace("</application>", zip_probe + "    </application>", 1)
    text = text.replace('<application', '''<uses-permission android:name="android.permission.INTERNET" />
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK" />
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE_DATA_SYNC" />
    <uses-permission android:name="android.permission.POST_NOTIFICATIONS" />
    <uses-permission android:name="android.permission.WAKE_LOCK" />
    <uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />
    <uses-permission android:name="android.permission.RECEIVE_BOOT_COMPLETED" />
    <uses-permission android:name="android.permission.SCHEDULE_EXACT_ALARM" />
    <uses-permission android:name="com.android.alarm.permission.SET_ALARM" />
    <application android:usesCleartextTraffic="true"''', 1)
    # The generated Flutter template must have exactly one application placeholder.
    # No dynamic package may alter this Android entry or its own permissions.
    if text.count('android:name="${applicationName}"') != 1:
        raise CoreStageRejected("Expected one generated Application placeholder")
    text = text.replace('android:name="${applicationName}"',
                        'android:name=".OmniHostApplication"', 1)
    if text.count('<application android:usesCleartextTraffic="true"') != 1:
        raise CoreStageRejected("Core-only application manifest ambiguity")
    text = text.replace('<application android:usesCleartextTraffic="true"',
        '<application android:usesCleartextTraffic="true" android:appComponentFactory=".OmniHostComponentFactory" tools:replace="android:appComponentFactory"', 1)
    if 'xmlns:tools=' not in text:
        text = text.replace('<manifest ', '<manifest xmlns:tools="http://schemas.android.com/tools" ', 1)
    path.write_text(text, encoding="utf-8")


def stage(root: Path, destination: Path, *, flutter: str = "flutter",
          release_signing: str = "local-test", media_resource_bridge: Path | None = None) -> dict:
    plan_data = plan(root)
    if plan_data["referenceBlockers"]:
        raise CoreStageRejected(
            "Core source dependency closure has " +
            str(len(plan_data["referenceBlockers"])) +
            " cross-module reference groups; fix before staging a build")
    if destination.exists() or destination.is_symlink():
        raise CoreStageRejected("Core stage output already exists; no overwrite")
    resolved = destination.resolve()
    build_root = root.resolve() / "build"
    if root.resolve() in resolved.parents and not (
        resolved == build_root or build_root in resolved.parents
    ):
        raise CoreStageRejected("Core build output must be under build/ or outside the source checkout")
    destination.parent.mkdir(parents=True, exist_ok=True)
    temporary = Path(tempfile.mkdtemp(prefix=".omniflow-core-", dir=destination.parent))
    try:
        # Windows CreateProcess does not apply PATHEXT to a bare command.
        # Resolve Flutter's existing .bat launcher before invoking it.
        flutter_executable = shutil.which(flutter)
        if flutter_executable is None:
            raise CoreStageRejected("Flutter executable was not found: " + flutter)
        completed = subprocess.run([
            flutter_executable, "create", "--no-pub", "--platforms=android",
            "--org", "dev.omniflow", "--project-name", "omniflow",
            str(temporary),
        ], text=True, capture_output=True, timeout=180)
        if completed.returncode:
            raise CoreStageRejected("flutter create failed: " +
                                    completed.stderr[-500:])
        # Generated starter lib/main.dart is intentionally NOT shipped.
        shutil.rmtree(temporary / "lib")
        # flutter create also emits tests importing that removed starter app and
        # a lint include whose dev dependency does not belong to the Core app.
        starter_tests = temporary / "test"
        if starter_tests.exists():
            shutil.rmtree(starter_tests)
        (temporary / "analysis_options.yaml").write_text(
            "analyzer:\n  exclude:\n    - build/**\n    - android/**\n",
            encoding="utf-8",
        )
        for rel in plan_data["sourcePaths"]:
            original = root / rel
            if rel.startswith("lib/"):
                target = temporary / rel
            elif rel.startswith("native/android/"):
                suffix = rel.removeprefix("native/android/")
                target = temporary / ANDROID_DIR / NATIVE_TARGET / suffix
            else:
                raise CoreStageRejected("Unexpected Core source path")
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(original, target)
        for rel in CORE_RESOURCES:
            suffix = rel.removeprefix("native/android/res/")
            target = temporary / ANDROID_DIR / "res" / suffix
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(root / rel, target)

        # Existing repository version, without broad third-party dependencies.
        pubspec = (root / "pubspec.yaml").read_text(encoding="utf-8")
        version = re.search(r"^version:\s*([0-9][^\s]*)\s*$", pubspec, re.M)
        if version is None:
            raise CoreStageRejected("Original pubspec version is missing")
        # Direct Gradle builds read versionCode/versionName from Android
        # local.properties, NOT from the staged pubspec alone. flutter create
        # may default these to 1/1.0 despite OmniFlow's 0.3.0+9 pubspec.
        explicit_version = re.fullmatch(r"([0-9]+\.[0-9]+\.[0-9]+)\+([1-9][0-9]*)",
                                        version.group(1))
        if explicit_version is None:
            raise CoreStageRejected("Core requires explicit X.Y.Z+positiveVersionCode")
        android_version_name, android_version_code = explicit_version.groups()
        android_local = temporary / "android/local.properties"
        local_text = android_local.read_text(encoding="utf-8") if android_local.exists() else ""
        # Refuse duplicates rather than leaving conflicting version properties.
        for key, value in (
            ("flutter.versionCode", android_version_code),
            ("flutter.versionName", android_version_name),
        ):
            matches = re.findall(r"^" + re.escape(key) + r"\s*=.*$", local_text, re.M)
            if len(matches) > 1:
                raise CoreStageRejected("Duplicate Android local version property: " + key)
            if matches:
                local_text = re.sub(r"^" + re.escape(key) + r"\s*=.*$",
                                    key + "=" + value, local_text, count=1, flags=re.M)
            else:
                local_text += ("\n" if local_text and not local_text.endswith("\n") else "") + key + "=" + value + "\n"
        android_local.write_text(local_text, encoding="utf-8")
        dependencies = core_dependencies(root, plan_data["sourcePaths"])
        package_lines = "".join("  " + name + ": " + version + "\n"
                                for name, version in dependencies.items())
        (temporary / "pubspec.yaml").write_text(
            "name: omniflow\n"
            "description: OmniFlow isolated Core-only candidate\n"
            "publish_to: none\n"
            "version: " + version.group(1) + "\n"
            "environment:\n  sdk: '>=3.9.0 <4.0.0'\n"
            "dependencies:\n  flutter:\n    sdk: flutter\n" + package_lines +
            "flutter:\n  uses-material-design: true\n",
            encoding="utf-8",
        )
        if (root / "pubspec.lock").is_file():
            shutil.copyfile(root / "pubspec.lock", temporary / "pubspec.lock")
        gradle_properties = temporary / "android/gradle.properties"
        if gradle_properties.is_file():
            # This is a small isolated build, not the full media/browser app.
            # Avoid Flutter template heap sizes and unconstrained worker pools
            # exhausting memory when verifying multiple build profiles locally.
            properties = gradle_properties.read_text(encoding="utf-8")
            properties = re.sub(r"^org\.gradle\.jvmargs=.*$",
                                "org.gradle.jvmargs=-Xmx2G -XX:MaxMetaspaceSize=768M "
                                "-XX:ReservedCodeCacheSize=256m", properties, flags=re.M)
            properties += ("\norg.gradle.workers.max=2\n"
                           "kotlin.compiler.execution.strategy=in-process\n")
            gradle_properties.write_text(properties, encoding="utf-8")
        patch_manifest(temporary / ANDROID_DIR / "AndroidManifest.xml")
        # Separate signed ZIPs depend on stable Core class/member names under
        # R8. Keep only the public host ABI and known entry identities.
        rules = temporary / "android/app/omniflow_zip_host_v1.pro"
        shutil.copyfile(root / ZIP_HOST_KEEP_RULES, rules)
        abi = write_zip_abi_rules(root, temporary / "android/app/omniflow_zip_references.pro")
        (temporary / "CORE_ZIP_ABI.json").write_text(json.dumps(abi, indent=2) + "\n", encoding="utf-8")
        configure_core_gradle(temporary / "android/app/build.gradle.kts",
                              release_signing=release_signing)
        media_resources = (stage_media_resources(media_resource_bridge, temporary)
                           if media_resource_bridge is not None else None)
        write_asset(
            temporary / ANDROID_DIR / "assets/omniflow/module_profile.json",
            load_profile(root, "core"),
        )
        (temporary / "CORE_STAGE_STATUS.json").write_text(json.dumps({
            "schemaVersion": 1,
            "profile": "core",
            "sourceCount": plan_data["coreSourceCount"],
            "excludedSources": plan_data["excludedModuleSources"],
            "flutterTarget": plan_data["flutterTarget"],
            "androidVersionName": android_version_name,
            "androidVersionCode": int(android_version_code),
            "releaseSigningPurpose": release_signing,
            "releaseMinifyEnabled": True,
            "releaseShrinkResources": True,
            "zipAbiClassCount": len(abi),
            "mediaResourceBridge": media_resources,
            "androidGradleCompiled": False,
            "apkGenerated": False,
        }, indent=2) + "\n", encoding="utf-8")
        temporary.rename(destination)
        return plan_data
    finally:
        if temporary.exists():
            shutil.rmtree(temporary)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[1])
    parser.add_argument("--preflight", action="store_true")
    parser.add_argument("--output", type=Path)
    parser.add_argument("--flutter", default="flutter")
    parser.add_argument("--release-signing", choices=("local-test", "production"), default="local-test")
    parser.add_argument("--media-resource-bridge", type=Path)
    args = parser.parse_args()
    try:
        root = args.root.resolve()
        if args.preflight:
            data = plan(root)
            print(json.dumps(data, ensure_ascii=False, indent=2))
            return 3 if data["referenceBlockers"] else 0
        if args.output is None:
            raise CoreStageRejected("--output is required unless --preflight")
        version = re.search(r"(?m)^version:\s*[^\s+]+\+([0-9]+)",
                            (root / "pubspec.yaml").read_text(encoding="utf-8"))
        if version and int(version.group(1)) >= 15 and args.media_resource_bridge is None:
            raise CoreStageRejected("Core 15+ requires --media-resource-bridge from the resolved Media runtime")
        stage(root, args.output.absolute(), flutter=args.flutter,
              release_signing=args.release_signing, media_resource_bridge=args.media_resource_bridge)
        print("Core-only project staged; run Flutter/Gradle tests before using an APK")
        return 0
    except (CoreStageRejected, BoundaryError, ProfileRejected, OSError,
            subprocess.TimeoutExpired) as exc:
        print("CORE_STAGE_REFUSED: " + str(exc), file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
