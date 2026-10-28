package dev.omniflow.omniflow

internal object ExternalMediaRouteChecks {
    fun runAll(): Int {
        var count = 0
        fun expect(url: String, kind: String?, accepted: Boolean, mime: String? = null) {
            val result = ExternalMediaRoutePolicy.prepare(url, kind)
            check((result != null) == accepted) { "Unexpected acceptance for: " + url }
            if (mime != null) check(result?.mimeType == mime)
            count++
        }
        expect("https://media.example/stream.m3u8", "HLS", true, "video/*")
        expect("https://media.example/movie.mp4", "MP4", true, "video/*")
        expect("https://media.example/music.mp3", "AUDIO", true, "audio/*")
        expect("http://media.example/video.mp4", "VIDEO", true, "video/*")
        expect("https://media.example/v?token=abc", "DASH", true, "video/*")
        expect("https://media.example/v?token=abc", null, true, "video/*")
        expect("https://media.example/video.mp4#secret", "VIDEO", false)
        expect("https://name:password@media.example/a.mp4", "VIDEO", false)
        expect("file:///sdcard/secret.mp4", "VIDEO", false)
        expect("content://app.provider/file/5", "VIDEO", false)
        expect("intent://media.example/file", "VIDEO", false)
        expect("javascript:alert(1)", "VIDEO", false)
        expect("https://", "VIDEO", false)
        expect("https://media.example:0/movie.mp4", "VIDEO", false)
        expect("https://media.example:99999/movie.mp4", "VIDEO", false)
        expect("https://media.example/v\nmalicious", "VIDEO", false)
        expect("https://media.example/v\u0000", "VIDEO", false)
        expect("https://media.example/" + "a".repeat(ExternalMediaRoutePolicy.MAX_URL_LENGTH), "VIDEO", false)
        val result = ExternalMediaRoutePolicy.prepare(
            "https://media.example/v?sig=private", "HLS")
        check(result != null && result.hasQuery && result.host == "media.example")
        count++
        return count
    }
}
