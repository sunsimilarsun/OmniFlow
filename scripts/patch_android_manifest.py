#!/usr/bin/env python3
"""Idempotently split the generated Flutter Android manifest into native launcher + Flutter host.

Runs after flutter create and after the existing bootstrap permissions/theme updates.
Never overwrites non-OmniFlow intent filters, permissions or accessibility service.
"""
from pathlib import Path
import re
import sys

manifest = Path(sys.argv[1]) if len(sys.argv) > 1 else Path("android/app/src/main/AndroidManifest.xml")
xml = manifest.read_text(encoding="utf-8")
pattern = re.compile(r'<activity\b[^>]*android:name="\.MainActivity"[^>]*>.*?</activity>', re.S)
matches = list(pattern.finditer(xml))
if len(matches) != 1:
    raise SystemExit("Expected one Flutter MainActivity block")
block = matches[0].group(0)
filters = re.findall(r'<intent-filter\b[^>]*>.*?</intent-filter>', block, flags=re.S)
launcher_filters = [f for f in filters
                    if 'android.intent.action.MAIN' in f
                    and 'android.intent.category.LAUNCHER' in f]
if len(launcher_filters) > 1:
    raise SystemExit("Multiple Flutter LAUNCHER filters; refusing to rewrite")
for launcher in launcher_filters:
    block = block.replace(launcher, "", 1)
block = block.replace('android:exported="true"', 'android:exported="false"', 1)
if 'android:taskAffinity=' not in block:
    block = block.replace('android:name=".MainActivity"',
                          'android:name=".MainActivity"\n            android:taskAffinity="dev.omniflow.omniflow.workspace"',
                          1)
xml = xml[:matches[0].start()] + block + xml[matches[0].end():]

router_activity = """        <activity
            android:name=".RouterEntryActivity"
            android:exported="true"
            android:theme="@style/OmniFlowRouterTheme"
            android:taskAffinity="dev.omniflow.omniflow.router"
            android:launchMode="singleTask"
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
if 'android:name=".RouterEntryActivity"' not in xml:
    xml = xml.replace('</application>', router_activity + '    </application>', 1)
else:
    # Migrate existing generated Android hosts without deleting the android directory.
    router_pattern = re.compile(
        r'<activity\b[^>]*android:name="\.RouterEntryActivity"[^>]*>.*?</activity>',
        re.S,
    )
    existing = list(router_pattern.finditer(xml))
    if len(existing) != 1:
        raise SystemExit("Expected one complete RouterEntryActivity declaration")
    start, end = existing[0].span()
    current_router = existing[0].group(0)
    if 'android.intent.action.VIEW' not in current_router:
        if 'android.intent.action.MAIN' not in current_router or (
                'android.intent.category.LAUNCHER' not in current_router):
            raise SystemExit("Legacy RouterEntryActivity has no launcher; refusing migration")
        view_filter = """            <intent-filter>
                <action android:name="android.intent.action.VIEW" />
                <category android:name="android.intent.category.DEFAULT" />
                <category android:name="android.intent.category.BROWSABLE" />
                <data android:scheme="http" />
                <data android:scheme="https" />
            </intent-filter>
"""
        current_router = current_router.replace(
            '</activity>', view_filter + '        </activity>', 1)
        xml = xml[:start] + current_router + xml[end:]
    else:
        # Do not silently accept incomplete or over-broad VIEW declarations.
        view_filters = [
            fragment for fragment in re.findall(
                r'<intent-filter\b[^>]*>.*?</intent-filter>', current_router, re.S)
            if 'android.intent.action.VIEW' in fragment
        ]
        if len(view_filters) != 1 or any(
                token not in view_filters[0]
                for token in (
                    'android.intent.category.DEFAULT',
                    'android.intent.category.BROWSABLE',
                    'android:scheme="http"',
                    'android:scheme="https"',
                )):
            raise SystemExit("Unexpected Router VIEW filter; refusing partial migration")


home_activity = """        <activity
            android:name=".OmniHomeActivity"
            android:exported="true"
            android:theme="@style/OmniFlowHomeTheme"
            android:taskAffinity="dev.omniflow.omniflow.home"
            android:launchMode="singleTask"
            android:excludeFromRecents="true">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.HOME" />
                <category android:name="android.intent.category.DEFAULT" />
            </intent-filter>
        </activity>
"""
if 'android:name=".OmniHomeActivity"' not in xml:
    xml = xml.replace('</application>', home_activity + '    </application>', 1)
else:
    home_blocks = re.findall(
        r'<activity\b[^>]*android:name="\.OmniHomeActivity"[^>]*>.*?</activity>',
        xml, re.S)
    if len(home_blocks) != 1 or any(
            required not in home_blocks[0]
            for required in ('android:exported="true"',
                             'android:theme="@style/OmniFlowHomeTheme"',
                             'android.intent.category.HOME',
                             'android.intent.category.DEFAULT',
                             'android.intent.action.MAIN')):
        raise SystemExit("Unsafe OmniHomeActivity declaration")

browser_activity = """        <activity
            android:name=".BrowserActivity"
            android:exported="false"
            android:theme="@style/OmniFlowBrowserTheme"
            android:taskAffinity="dev.omniflow.omniflow.browser"
            android:launchMode="standard"
            android:documentLaunchMode="always"
            android:excludeFromRecents="false"
            android:configChanges="orientation|screenSize|keyboardHidden" />
"""
if 'android:name=".BrowserActivity"' not in xml:
    xml = xml.replace('</application>', browser_activity + '    </application>', 1)
else:
    if len(re.findall(r'<activity\b[^>]*android:name="\.BrowserActivity"', xml)) != 1:
        raise SystemExit("Expected one BrowserActivity declaration")
    for item in ('android:exported="false"', 'android:documentLaunchMode="always"',
                 'android:taskAffinity="dev.omniflow.omniflow.browser"'):
        browser_tag = re.search(r'<activity\b[^>]*android:name="\.BrowserActivity"[^>]*>', xml, re.S)
        if not browser_tag or item not in browser_tag.group(0):
            raise SystemExit("Unexpected BrowserActivity manifest; refusing partial upgrade")

# Explicit B3 player never receives external intents or registers a launcher.
player_activity = """        <activity
            android:name=".MediaPlayerActivity"
            android:exported="false"
            android:theme="@style/OmniFlowBrowserTheme" />
"""
if 'android:name=".MediaPlayerActivity"' not in xml:
    xml = xml.replace('</application>', player_activity + '    </application>', 1)
else:
    player_tag = re.search(r'<activity\b[^>]*android:name="\.MediaPlayerActivity"[^>]*>', xml, re.S)
    if not player_tag or 'android:exported="false"' not in player_tag.group(0):
        raise SystemExit("Unsafe MediaPlayerActivity declaration")

# Explicit B4 persistent-download UI and private foreground service.
download_activity = """        <activity
            android:name=".MediaDownloadsActivity"
            android:exported="false"
            android:theme="@style/OmniFlowBrowserTheme" />
"""
if 'android:name=".MediaDownloadsActivity"' not in xml:
    xml = xml.replace('</application>', download_activity + '    </application>', 1)
else:
    match = re.search(r'<activity\b[^>]*android:name="\.MediaDownloadsActivity"[^>]*>', xml, re.S)
    if not match or 'android:exported="false"' not in match.group(0):
        raise SystemExit("Unsafe MediaDownloadsActivity declaration")

download_service = """        <service
            android:name=".MediaDownloadService"
            android:exported="false"
            android:foregroundServiceType="dataSync">
            <intent-filter>
                <action android:name="androidx.media3.exoplayer.downloadService.action.RESTART" />
                <category android:name="android.intent.category.DEFAULT" />
            </intent-filter>
        </service>
"""
if 'android:name=".MediaDownloadService"' not in xml:
    xml = xml.replace('</application>', download_service + '    </application>', 1)
else:
    match = re.search(r'<service\b[^>]*android:name="\.MediaDownloadService"[^>]*>', xml, re.S)
    if not match or 'android:exported="false"' not in match.group(0) or (
            'android:foregroundServiceType="dataSync"' not in match.group(0)):
        raise SystemExit("Unsafe MediaDownloadService declaration")

# JobScheduler endpoint required by Media3 PlatformScheduler. Android's system
# binds with BIND_JOB_SERVICE, while the Activity remains the only launcher.
scheduler_service = """        <service
            android:name="androidx.media3.exoplayer.scheduler.PlatformScheduler$PlatformSchedulerService"
            android:permission="android.permission.BIND_JOB_SERVICE"
            android:exported="true" />
"""
if 'android:name="androidx.media3.exoplayer.scheduler.PlatformScheduler$PlatformSchedulerService"' not in xml:
    xml = xml.replace('</application>', scheduler_service + '    </application>', 1)
else:
    tag = re.search(r'<service\b[^>]*android:name="androidx\.media3\.exoplayer\.scheduler\.PlatformScheduler\$PlatformSchedulerService"[^>]*>', xml, re.S)
    if not tag or 'android:permission="android.permission.BIND_JOB_SERVICE"' not in tag.group(0):
        raise SystemExit("Unsafe PlatformSchedulerService declaration")

# PlatformScheduler requires RECEIVE_BOOT_COMPLETED for persisted job recovery.
# This does not register any exported boot receiver in OmniFlow itself.
if 'android.permission.RECEIVE_BOOT_COMPLETED' not in xml:
    xml = xml.replace('<application',
                      '    <uses-permission android:name="android.permission.RECEIVE_BOOT_COMPLETED" />\n    <application', 1)

# Browser-only subscription manager; no LAUNCHER or exported entry point.
subscription_activity = """        <activity
            android:name=".BrowserSubscriptionsActivity"
            android:exported="false"
            android:theme="@style/OmniFlowBrowserTheme" />
"""
if 'android:name=".BrowserSubscriptionsActivity"' not in xml:
    xml = xml.replace('</application>',
                      subscription_activity + '    </application>', 1)
else:
    tag = re.search(r'<activity\b[^>]*android:name="\.BrowserSubscriptionsActivity"[^>]*>',
                    xml, re.S)
    if not tag or 'android:exported="false"' not in tag.group(0):
        raise SystemExit("Unsafe BrowserSubscriptionsActivity declaration")

# System WebView must be able to load explicitly requested legacy HTTP pages
# on Android 9+; it otherwise inherits the app's default cleartext block.
# BrowserActivity displays an "unencrypted HTTP" warning in its own chrome.
app_tag = re.search(r'<application\b[^>]*>', xml, re.S)
if app_tag is None:
    raise SystemExit("Missing Android application tag")
if 'android:usesCleartextTraffic=' not in app_tag.group(0):
    tag = app_tag.group(0).replace('<application',
                                   '<application android:usesCleartextTraffic="true"', 1)
    xml = xml[:app_tag.start()] + tag + xml[app_tag.end():]
elif 'android:usesCleartextTraffic="true"' not in app_tag.group(0):
    raise SystemExit("Existing cleartext policy conflicts with B1 HTTP browsing")

if xml.count('android.intent.category.LAUNCHER') < 2:
    # One LAUNCHER is the query-visibility declaration; one is the actual activity.
    raise SystemExit("Missing launcher entry or package visibility query")

# Native Core module installer is never exported. Android system confirms each session.
installer_activity = """        <activity
            android:name=".ModuleInstallActivity"
            android:exported="false"
            android:theme="@android:style/Theme.Material.Light.NoActionBar"
            android:launchMode="singleTop" />
"""
if 'android:name=".ModuleInstallActivity"' not in xml:
    xml = xml.replace('</application>', installer_activity + '    </application>', 1)
else:
    declared = re.search(r'<activity\b[^>]*android:name="\.ModuleInstallActivity"[^>]*/>', xml, re.S)
    if not declared or 'android:exported="false"' not in declared.group(0):
        raise SystemExit("Unsafe module installer declaration")
# ZIP Z1 is an explicitly private Activity. This install path does not use
# PackageInstaller and does not require unknown-source installation privileges.
zip_probe_activity = """        <activity
            android:name=".ZipProbeInstallActivity"
            android:exported="false"
            android:theme="@android:style/Theme.Material.Light.NoActionBar" />
"""
if 'android:name=".ZipProbeInstallActivity"' not in xml:
    xml = xml.replace('</application>', zip_probe_activity + '    </application>', 1)
else:
    declared = re.search(r'<activity\\b[^>]*android:name="\\.ZipProbeInstallActivity"[^>]*/>', xml, re.S)
    if not declared or 'android:exported="false"' not in declared.group(0):
        raise SystemExit("Unsafe ZIP probe installer declaration")

if 'android.permission.REQUEST_INSTALL_PACKAGES' not in xml:
    xml = xml.replace('<application',
        '    <uses-permission android:name="android.permission.REQUEST_INSTALL_PACKAGES" />\n'
        '    <application', 1)

manifest.write_text(xml, encoding="utf-8")
print("Android host split: native RouterEntryActivity launcher + on-demand Flutter MainActivity")
