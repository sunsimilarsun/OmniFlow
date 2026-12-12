package dev.omniflow.omniflow

/** Manual JVM entry point for apps/browser/tools/fixture_server.py, using production media logic. */
object BrowserMediaFixtureSmoke {
    @JvmStatic fun main(args: Array<String>) {
        require(args.size == 2) { "Pass the fixture and peer HTTP loopback origins" }
        val verifier = MediaProbeVerifier.forLocalTests(args[0], args[1])
        val cases = linkedMapOf(
            "/media/sample.mp4" to MediaSniffer.Status.VERIFIED,
            "/media/no-extension" to MediaSniffer.Status.VERIFIED,
            "/hls/master.m3u8" to MediaSniffer.Status.VERIFIED,
            "/hls/protected.m3u8" to MediaSniffer.Status.PROTECTED,
            "/dash/manifest.mpd" to MediaSniffer.Status.UNSUPPORTED,
            "/dash/protected.mpd" to MediaSniffer.Status.PROTECTED,
            "/redirect.mp4" to MediaSniffer.Status.VERIFIED,
            "/cross-origin.mp4" to MediaSniffer.Status.VERIFIED,
            "/head-405.mp4" to MediaSniffer.Status.VERIFIED,
            "/forbidden.mp4" to MediaSniffer.Status.NEEDS_CONTEXT,
            "/expired.mp4" to MediaSniffer.Status.EXPIRED,
            "/headers.mp4" to MediaSniffer.Status.NEEDS_CONTEXT,
            "/cookie.mp4" to MediaSniffer.Status.NEEDS_CONTEXT,
            "/large.mp4" to MediaSniffer.Status.VERIFIED
        )
        var variants = 0
        for ((path, expected) in cases) {
            val result = verifier.verify(args[0] + path,
                mapOf("User-Agent" to "OmniFlow-Browser-Fixture", "Cookie" to "fixture_session=yes"))
            check(result.state == expected) { "$path expected=$expected actual=${result.state}: ${result.evidence}" }
            check(result.bytesRead <= MediaProbePolicy.MAX_RESPONSE_BYTES)
            check(result.requestCount <= MediaProbePolicy.MAX_EXCHANGES)
            if (path == "/hls/master.m3u8") {
                val manifest = requireNotNull(result.manifest)
                check(manifest.variants.size == 2)
                check(manifest.variants.map { it.resolution }.distinct().size == 2)
                for (variant in manifest.variants) {
                    val outcome = verifier.verify(variant.url, emptyMap())
                    check(outcome.state == MediaSniffer.Status.VERIFIED)
                    check(outcome.playlistType == "MEDIA")
                    check(outcome.manifest!!.durationSeconds!! > 0)
                    variants++
                }
            }
            println("PASS $path ${result.state} requests=${result.requestCount} bytes=${result.bytesRead}")
        }
        println("PASS ${cases.size + variants} production-verifier fixture checks (JVM HTTP only)")
    }
}
