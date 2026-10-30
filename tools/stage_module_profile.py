#!/usr/bin/env python3
"""Stage Core + one optional module with separate Android library compilers.

The resulting APK is an isolated verification host, not a dynamically
installable split. Dart is compiled separately for each selected profile.
"""
from __future__ import annotations

import argparse
import json
from pathlib import Path
import re
import shutil
import subprocess
import sys
import xml.etree.ElementTree as ET

from module_boundary_guard import BoundaryError, load, report
from module_build_profile import load_profile, write_asset, ProfileRejected
from stage_core_profile import CoreStageRejected, stage, core_dependencies

A = '{http://schemas.android.com/apk/res/android}'
ET.register_namespace('android', A[1:-1])


def plan(root: Path, module: str) -> dict:
    catalog, owners = load(root)
    ids = {m['id'] for m in catalog['modules']}
    if module not in ids | {'core'}:
        raise CoreStageRejected('Unknown independent module: ' + module)
    selected = {'core', module}
    audit = report(root, catalog, owners, selected)
    if audit['sourceProfileBlockers']:
        raise CoreStageRejected('Cross-module implementation references: ' +
                                json.dumps(audit['sourceProfileBlockers']))
    profile = load_profile(root, module)
    expected = [] if module == 'core' else [module]
    if profile['installedModules'] != expected:
        raise CoreStageRejected('Independent profile must contain exactly its selected module')
    templates = [root / 'modules/flutter_entries' / (module + '.dart')]
    if module != 'core':
        templates.append(root / 'modules/android_manifests' / (module + '.xml'))
    if any(not p.is_file() or p.is_symlink() for p in templates):
        raise CoreStageRejected('Missing or unsafe module entry/manifest template')
    sources = sorted(p for p, owner in owners.items() if owner in selected)
    return {'module': module, 'sourcePaths': sources,
            'sourceCounts': {owner: sum(v == owner for v in owners.values())
                             for owner in sorted(selected)},
            'excludedSources': len(owners) - len(sources),
            'installedModules': expected, 'nativeCompilationUnits':
            ['core'] + ([] if module == 'core' else ['feature']),
            'dynamicSplit': False}


def module_main(root: Path, module: str) -> str:
    body = (root / 'modules/flutter_entries' / (module + '.dart')).read_text(encoding='utf-8')
    return body


def library_gradle(module: str, engine: str) -> str:
    # Stable class-based callbacks keep Media's original member inventory
    # comparable through D8/R8; Kotlin SAM helpers may lack ACC_SYNTHETIC.
    callback_flags = ('; freeCompilerArgs += listOf("-Xsam-conversions=class", "-Xlambdas=class")'
                      if module == 'media' else '')
    deps = ['    compileOnly("io.flutter:flutter_embedding_debug:1.0.0-' + engine + '")']
    if module != 'core':
        deps.append('    implementation(project(":core"))')
    deps.append('    implementation("androidx.annotation:annotation:1.8.1")')
    if module == 'browser':
        deps.append('    implementation("com.squareup.okhttp3:okhttp:4.12.0")')
    if module == 'media':
        # Match the existing full Host's resolved AndroidX graph. Media's
        # isolated library cannot inherit :app's consistent-resolution rules.
        deps.append('    implementation("androidx.annotation:annotation-experimental:1.4.0")')
        deps += ['    implementation("androidx.media3:media3-' + name + ':1.9.4")'
                 for name in ['exoplayer', 'exoplayer-hls', 'exoplayer-dash',
                              'ui', 'database', 'datasource', 'session']]
        deps.append('    implementation("com.squareup.okhttp3:okhttp:4.12.0")')
    return '''plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "dev.omniflow.omniflow.library_''' + module + '''"
    compileSdk = 36
    defaultConfig { minSdk = 24 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = JavaVersion.VERSION_17.toString()''' + callback_flags + ''' }
}
dependencies {
''' + '\n'.join(deps) + '\n}\n'


def generate(root: Path, output: Path, module: str) -> dict:
    data = plan(root, module)
    # Reuse the fail-closed Core generator, including pinned dependencies,
    # manifest security, scoped package queries and resource ownership.
    stage(root, output)
    _, owners = load(root)
    for rel in data['sourcePaths']:
        if rel.startswith('lib/'):
            target = output / rel
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(root / rel, target)
    (output / 'lib/main_module.dart').write_text(module_main(root, module), encoding='utf-8')
    dependencies = core_dependencies(root, data['sourcePaths'])
    spec = output / 'pubspec.yaml'
    text = spec.read_text(encoding='utf-8')
    text = text[:text.index('dependencies:')] + 'dependencies:\n  flutter:\n    sdk: flutter\n'
    text += ''.join('  ' + name + ': ' + version + '\n' for name, version in dependencies.items())
    text += 'flutter:\n  uses-material-design: true\n'
    spec.write_text(text, encoding='utf-8')
    sdk = shutil.which('flutter')
    if sdk is None:
        raise CoreStageRejected('Existing Flutter SDK is unavailable')
    flutter_root = Path(sdk).resolve().parent.parent
    engine = (flutter_root / 'bin/cache/engine.stamp').read_text(encoding='utf-8').strip()
    if not re.fullmatch('[0-9a-f]{40}', engine):
        raise CoreStageRejected('Unknown Flutter engine version')
    android = output / 'android'
    settings = android / 'settings.gradle.kts'
    text = settings.read_text(encoding='utf-8')
    agp = re.search(r'id\("com.android.application"\) version "([^"]+)"', text).group(1)
    text = text.replace('id("com.android.application") version',
                        'id("com.android.library") version "' + agp + '" apply false\n    id("com.android.application") version', 1)
    units = ['core'] + ([] if module == 'core' else ['feature'])
    text += '\n' + ''.join('include(":' + name + '")\n' for name in units)
    settings.write_text(text, encoding='utf-8')
    # Flutter already supplies this Maven repository to :app; the libraries
    # independently resolve the same SDK-matched embedding API.
    build = android / 'build.gradle.kts'
    text = build.read_text(encoding='utf-8').replace('google()',
        'maven { url = uri("https://storage.googleapis.com/download.flutter.io"); content { includeGroup("io.flutter") } }\n        google()', 1)
    build.write_text(text, encoding='utf-8')
    native_app = android / 'app/src/main/kotlin'
    # This directory contains only the fresh generator's Core source copies.
    # Move them into the Core library before compiling, never duplicate them.
    core_native = android / 'core/src/main/kotlin'
    core_native.parent.mkdir(parents=True, exist_ok=True)
    native_app.rename(core_native)
    for unit in units:
        directory = android / unit
        directory.mkdir(parents=True, exist_ok=True)
        owner = 'core' if unit == 'core' else module
        (directory / 'build.gradle.kts').write_text(library_gradle(owner, engine), encoding='utf-8')
        manifest = directory / 'src/main/AndroidManifest.xml'
        manifest.parent.mkdir(parents=True, exist_ok=True)
        if unit == 'core':
            manifest.write_text('<manifest xmlns:android="http://schemas.android.com/apk/res/android" />\n', encoding='utf-8')
        else:
            shutil.copyfile(root / 'modules/android_manifests' / (module + '.xml'), manifest)
            # Library resource verification runs independently of :app. Copy
            # only the unchanged Core themes referenced by this manifest; the
            # other glass themes depend on Flutter's app-only template styles.
            theme_names = {value.removeprefix('@style/')
                           for node in ET.parse(manifest).iter()
                           for value in node.attrib.values() if value.startswith('@style/')}
            if theme_names:
                styles = {node.attrib['name']: node for node in ET.parse(
                    root / 'native/android/res/values/omniflow_glass_theme.xml').getroot().findall('style')}
                if theme_names - styles.keys():
                    raise CoreStageRejected('Unknown Core theme in module manifest')
                resources = ET.Element('resources')
                for name in sorted(theme_names):
                    resources.append(styles[name])
                values = directory / 'src/main/res/values/omniflow_host_theme.xml'
                values.parent.mkdir(parents=True, exist_ok=True)
                values.write_bytes(ET.tostring(resources, encoding='utf-8', xml_declaration=True))
            for rel, source_owner in owners.items():
                if source_owner != module or not rel.endswith('.kt'):
                    continue
                target = directory / 'src/main/kotlin/dev/omniflow/omniflow' / rel.removeprefix('native/android/')
                target.parent.mkdir(parents=True, exist_ok=True)
                shutil.copyfile(root / rel, target)
    app_gradle = android / 'app/build.gradle.kts'
    text = app_gradle.read_text(encoding='utf-8')
    text = text.replace('minSdk = flutter.minSdkVersion', 'minSdk = 24')
    text += '\ndependencies {\n' + ''.join('    implementation(project(":' + unit + '"))\n' for unit in units) + '}\n'
    app_gradle.write_text(text, encoding='utf-8')
    local_properties = android / 'local.properties'
    properties = local_properties.read_text(encoding='utf-8')
    version = re.search(r'^version:\s*([^\s]+)', (root / 'pubspec.yaml').read_text(encoding='utf-8'), re.M).group(1)
    version_name, _, version_code = version.partition('+')
    properties += '\nflutter.buildMode=debug\nflutter.versionName=' + version_name + '\nflutter.versionCode=' + (version_code or '1') + '\n'
    local_properties.write_text(properties, encoding='utf-8')
    with (android / 'gradle.properties').open('a', encoding='utf-8') as stream:
        stream.write('\norg.gradle.caching=true\n')
    write_asset(android / 'app/src/main/assets/omniflow/module_profile.json', load_profile(root, module))
    (output / 'MODULE_STAGE_STATUS.json').write_text(json.dumps(data, indent=2) + '\n', encoding='utf-8')
    return data


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--root', type=Path, default=Path(__file__).resolve().parents[1])
    parser.add_argument('--module', required=True)
    parser.add_argument('--output', type=Path)
    parser.add_argument('--preflight', action='store_true')
    args = parser.parse_args()
    try:
        if args.preflight:
            data = plan(args.root.resolve(), args.module)
        else:
            if args.output is None:
                raise CoreStageRejected('--output is required')
            data = generate(args.root.resolve(), args.output.absolute(), args.module)
        print(json.dumps(data, ensure_ascii=False, indent=2))
        return 0
    except (BoundaryError, CoreStageRejected, ProfileRejected, OSError, ValueError,
            subprocess.SubprocessError) as exc:
        print('MODULE_STAGE_REFUSED: ' + str(exc), file=sys.stderr)
        return 2


if __name__ == '__main__':
    raise SystemExit(main())
