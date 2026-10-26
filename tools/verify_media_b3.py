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
owner = (src / "PlaybackSessionOwner.kt").read_text(encoding="utf-8")
for required in ("showMediaCandidates()", "MediaSniffer.DOM_SCAN_JS",
                 "tab.sniffer.observeRequest", "tab.sniffer.observeDom",
                 "mediaScanGeneration", "MediaPlayerActivity::class.java"):
    assert required in browser, required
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
assert "panel.videoView.player=owner.player" in playback
assert "player.release()" in owner and "owner.close()" in playback
assert "setMimeType(MimeTypes.APPLICATION_M3U8)" in owner
assert "setMimeType(MimeTypes.APPLICATION_MPD)" in owner
assert "setResult(RESULT_CANCELED)" in playback
assert "androidx.media3" not in (root / "pubspec.yaml").read_text(encoding="utf-8")
gradle = (android / "build.gradle.kts").read_text(encoding="utf-8")
for artifact in ("media3-exoplayer", "media3-exoplayer-hls",
                 "media3-exoplayer-dash", "media3-ui"):
    assert "androidx.media3:" + artifact + ":1.9.4" in gradle, artifact
assert (android / "src/test/kotlin/dev/omniflow/omniflow/MediaSnifferTest.kt").is_file()
print("B3: per-tab bounded sniffer, private on-demand Media3 Activity and JVM test sources verified.")
