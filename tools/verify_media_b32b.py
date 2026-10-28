#!/usr/bin/env python3
"""B3.2b safety/architecture guard. Runtime behavior is validated by Kotlin JVM."""
from pathlib import Path
import re

root = Path(__file__).resolve().parents[1]
source = root / "android/app/src/main/kotlin/dev/omniflow/omniflow"
router = (source / "RouterEntryActivity.kt").read_text(encoding="utf-8")
assert "MediaProbeVerifier" not in router
assert "MediaProbePolicy" not in router
browser = (source / "BrowserActivity.kt").read_text(encoding="utf-8")
sniffer = (source / "MediaSniffer.kt").read_text(encoding="utf-8")
policy = (source / "MediaProbePolicy.kt").read_text(encoding="utf-8")
verifier = (source / "MediaProbeVerifier.kt").read_text(encoding="utf-8")
player = (source / "MediaPlayerActivity.kt").read_text(encoding="utf-8")
owner = (source / "PlaybackSessionOwner.kt").read_text(encoding="utf-8")
for required in ("MediaProbePolicy.couldContainMedia", "observePotentialRequest(",
                 "confirmDeepProbe(", "runDeepProbe(", "MediaProbeVerifier()",
                 "Executors.newFixedThreadPool(2)", "onActivityResult",
                 "resultCode == Activity.RESULT_FIRST_USER"):
    assert required in browser, required
for required in ("MAX_PROBES_PER_SCAN = 12", "MAX_PENDING_REQUESTS = 80",
                 "MAX_RESPONSE_BYTES = 2048", "isPublicAddress",
                 "2001", "couldContainMedia", "#EXT-X-STREAM-INF"):
    assert required in policy, required
for required in ("proxy(Proxy.NO_PROXY)", ".dns(object : Dns",
                 "isPublicAddress(it)", "followRedirects(false)",
                 "followSslRedirects(false)", "connectTimeout(2500",
                 "readTimeout(2500", "callTimeout(5",
                 'header("Range",', "input.read(buffer", "cache-control"):
    # HEAD and range reads are deliberately user-triggered and size bounded.
    if required == "cache-control":
        assert 'header("Cache-Control"' in verifier
    else:
        assert required in verifier, required
# Android AlertDialog setMessage() suppresses setItems(), hiding every media
# resource even when the title reports nonzero candidates.
start = browser.index("private fun showMediaList(")
end = browser.index("private fun confirmExternalMediaPlayer(", start)
media_list = browser[start:end]
assert ".setCustomTitle(mediaHeader)" in media_list
assert ".setItems(labels)" in media_list
assert ".setMessage(" not in media_list, "Message hides the candidate list"
assert re.search(r"when\s*\(which\)\s*\{\s*0\s*->\s*openMediaPlayer\(chosen,\s*tab\.title\)", media_list), (
    "The first resource action must open the selected candidate")
assert "MediaProbeVerifier" not in sniffer
assert "fun observeProbeResult(" in sniffer
assert "fun probeTargets()" in sniffer
# Playback error classification moved into the single Media3 session owner.
assert "HttpDataSource.InvalidResponseCodeException" in owner
assert "filterIsInstance<HttpDataSource.InvalidResponseCodeException>()" in owner
# The alternative-source affordance is now an explicit playlist action.
assert '"返回网页选择其他资源" to {' in player
assert "setResult(RESULT_TRY_OTHER" in player
assert "finish()" in player[player.index('"返回网页选择其他资源" to {'):
                       player.index('"返回网页选择其他资源" to {') + 220]
assert "RESULT_TRY_OTHER" in player
gradle = (root / "android/app/build.gradle.kts").read_text(encoding="utf-8")
assert 'com.squareup.okhttp3:okhttp:4.12.0' in gradle
assert (root / "android/app/src/test/kotlin/dev/omniflow/omniflow/MediaProbePolicyTest.kt").exists()
print("B3.2b: opt-in bounded HTTPS media probes and user-directed alternate-source feedback.")
