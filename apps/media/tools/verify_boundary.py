#!/usr/bin/env python3
"""Check the actual independent compilation boundary; not an Android build test."""
import argparse
import json
from pathlib import Path
import re
import xml.etree.ElementTree as ET


def verify(root):
    project = root / "apps/media"
    names = [line.strip() for line in (project / "native-sources.txt").read_text(encoding="utf-8").splitlines()
             if line.strip() and not line.startswith("#")]
    assert len(names) == len(set(names)), "Duplicate native source mapping"
    native = root / "native/android"
    sources = [native / name for name in names] + list((project / "app/src/main/java").rglob("*.kt"))
    assert sources and all(path.is_file() for path in sources), [str(p) for p in sources if not p.is_file()]
    banned = re.compile(r'\b(?:android\.webkit\.(?:WebView|WebViewClient|WebChromeClient|CookieManager)|BrowserActivity|BrowserHostActivity|CookieManager|MediaZipEntry|ZipMediaEntrypoint|CoreHost|FlutterActivity|io\.flutter\.|SearchMainActivity)')
    for path in sources:
        # Comments describe removed dependencies and are not runtime references.
        text = re.sub(r'/\*.*?\*/|//[^\n]*', '', path.read_text(encoding="utf-8"), flags=re.S)
        assert not banned.search(text), f"Forbidden independent Media dependency: {path}"
    combined = "\n".join(p.read_text(encoding="utf-8") for p in sources)
    builders = [p.name for p in sources if re.search(r'\bExoPlayer\.Builder\s*\(', p.read_text(encoding="utf-8"))]
    assert sorted(builders) == ['MediaTrialPlayerOwner.kt', 'PlaybackSessionOwner.kt'], \
        "Only the persistent playback owner and Browser playback owner may create players"
    trial = (project / 'app/src/main/java/dev/omniflow/media/MediaTrialPlayerOwner.kt').read_text(encoding="utf-8")
    assert not re.search(r'\b(?:SimpleCache|MediaPlaylistStore|MediaRecentItems|MediaHandoffLedger)\b', trial), \
        "Browser playback must not create a second cache or implicitly write history/legacy ledgers"
    assert 'MediaTrialCacheDataSource' in trial, 'Default Browser playback must use the shared-cache bridge'
    private_context = (native / 'MediaPrivateRequestContext.kt').read_text(encoding='utf-8')
    assert all(marker in private_context for marker in ('noBackupFilesDir', 'AndroidKeyStore', 'AES/GCM/NoPadding')), \
        'Extended request context must use encrypted private, non-backed-up storage'
    assert len(re.findall(r'\bSimpleCache\s*\(', combined)) == 1, "One process-wide persistent media cache owner required"
    manifest = ET.parse(project / "app/src/main/AndroidManifest.xml").getroot()
    a = '{http://schemas.android.com/apk/res/android}'
    app = manifest.find('application')
    assert app.get(a + 'allowBackup') == 'false', 'Signed URLs / credentials must not enter ordinary backup'
    components = {item.get(a + 'name'): item for item in app}
    assert components['dev.omniflow.omniflow.MediaDownloadService'].get(a + 'foregroundServiceType') == 'dataSync'
    assert components['dev.omniflow.omniflow.MediaPlaybackService'].get(a + 'foregroundServiceType') == 'mediaPlayback'
    assert components['dev.omniflow.media.MediaHandoffActivity'].get(a + 'exported') == 'true'
    assert components['dev.omniflow.media.MediaTrialPlayerActivity'].get(a + 'exported') == 'false'
    for component in ('MediaPlayerActivity', 'MediaDownloadsActivity', 'MediaDownloadService', 'MediaPlaybackService'):
        assert components['dev.omniflow.omniflow.' + component].get(a + 'exported') == 'false'
    for component in ('MediaAutoCacheJobService', 'MediaAutoSaveService', 'MediaAutoSaveLocationActivity'):
        assert components['dev.omniflow.omniflow.' + component].get(a + 'exported') == 'false'
    assert not any('ACCESSIBILITY' in item.get(a + 'name', '') or 'QUERY_ALL_PACKAGES' in item.get(a + 'name', '') for item in manifest)
    gradle = (project / 'app/build.gradle.kts').read_text(encoding="utf-8")
    assert 'applicationId = "dev.omniflow.media"' in gradle
    assert '"arm64-v8a"' in gradle
    assert 'project(":core")' not in gradle and 'project(":browser")' not in gradle
    print(json.dumps({'status': 'PASS', 'canonicalMediaSources': len(names), 'totalProductionSources': len(sources),
                      'scope': 'source and manifest boundary only; no Android compilation or device execution'}, indent=2))


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('--root', type=Path, default=Path(__file__).resolve().parents[3])
    verify(parser.parse_args().root.resolve())
