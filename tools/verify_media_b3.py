#!/usr/bin/env python3
"""B3.0/B3.1 integration guard; Kotlin/Gradle tests are separately mandatory."""
from pathlib import Path
from xml.etree import ElementTree as ET

root = Path(__file__).resolve().parents[1]
android = root / "android/app"
src = android / "src/main/kotlin/dev/omniflow/omniflow"
manifest = ET.parse(android / "src/main/AndroidManifest.xml").getroot()
ns = "{http://schemas.android.com/apk/res/android}"
app = manifest.find("application")
assert app is not None
activities = {a.get(ns + "name"): a for a in app.findall("activity")}
player = activities[".MediaPlayerActivity"]
assert player.get(ns + "exported") == "false"
assert not player.findall("intent-filter"), "Player must never accept external URLs directly"
assert player.get(ns + "theme") == "@style/OmniFlowBrowserTheme"

router = (src / "RouterEntryActivity.kt").read_text(encoding="utf-8")
assert "MediaPlayerActivity" not in router
assert "MediaSniffer" not in router
assert "WebView(" not in router and "ExoPlayer" not in router
browser = (src / "BrowserActivity.kt").read_text(encoding="utf-8")
sniffer = (src / "MediaSniffer.kt").read_text(encoding="utf-8")
playback = (src / "MediaPlayerActivity.kt").read_text(encoding="utf-8")
service_source = (src / "MediaPlaybackService.kt").read_text(encoding="utf-8")
owner = (src / "PlaybackSessionOwner.kt").read_text(encoding="utf-8")
for required in ("showMediaCandidates()", "MediaSniffer.DOM_SCAN_JS",
                 "tab.sniffer.observeRequest", "tab.sniffer.observeDom",
                 "mediaScanGeneration", "FeatureEntryPoints.MEDIA_PLAYER_ACTIVITY"):
    assert required in browser, required
assert "MediaPlayerActivity::class.java" not in browser
assert "MediaRequestContext.forCandidate" in browser
assert "candidate.safeHeaders" in browser
assert "rankedSnapshot()" in browser
assert "MediaRequestContext.kt" not in router
assert "shouldInterceptRequest" in browser
assert "onPageStarted" in browser and "tab.sniffer.clear()" in browser
assert "isForMainFrame" in browser
assert "evaluateJavascript(MediaSniffer.DOM_SCAN_JS)" in browser
assert "MAX_CANDIDATES = 40" in sniffer
assert "safeHttpUrl" in sniffer and "observeRequest" in sniffer
assert "new URL(raw, document.baseURI)" in sniffer
assert "if (raw.length > MAX_URL_LENGTH" in sniffer
assert "ExoPlayer.Builder(app).build()" in owner
assert "setWakeMode(C.WAKE_MODE_LOCAL)" in owner
assert "setHandleAudioBecomingNoisy(true)" in owner
assert "ExoPlayer.Builder(" not in playback and "ExoPlayer.Builder(" not in service_source
assert "panel.videoView.player = owner.player" in playback
assert "PlaybackSessionOwner(applicationContext" in service_source
assert "MediaSession.Builder(this, owner.player)" in service_source
assert "player.release()" in owner and "owner.close()" in service_source
assert "PlaybackSessionClient" in playback
assert "setMimeType(MimeTypes.APPLICATION_M3U8)" in owner
assert "setMimeType(MimeTypes.APPLICATION_MPD)" in owner
assert "setResult(RESULT_CANCELED)" in playback
assert "androidx.media3" not in (root / "pubspec.yaml").read_text(encoding="utf-8")
gradle = (android / "build.gradle.kts").read_text(encoding="utf-8")
for artifact in ("media3-exoplayer", "media3-exoplayer-hls",
                 "media3-exoplayer-dash", "media3-ui", "media3-session"):
    assert "androidx.media3:" + artifact + ":1.9.4" in gradle, artifact
permissions = {p.get(ns + "name") for p in manifest.findall("uses-permission")}
assert "android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK" in permissions
assert "android.permission.WAKE_LOCK" in permissions
services = {s.get(ns + "name"): s for s in app.findall("service")}
session_service = services[".MediaPlaybackService"]
assert session_service.get(ns + "exported") == "false"
assert session_service.get(ns + "foregroundServiceType") == "mediaPlayback"
assert any(a.get(ns + "name") == "androidx.media3.session.MediaSessionService"
           for f in session_service.findall("intent-filter")
           for a in f.findall("action"))
assert (android / "src/test/kotlin/dev/omniflow/omniflow/MediaSnifferTest.kt").is_file()
print("B3/MEDIA-A2: bounded sniffer, private player UI and service-owned Media3 session verified.")
