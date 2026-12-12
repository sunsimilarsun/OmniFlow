package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test

/** Full-read eligibility is separate from the small set of URLs retained for discovery. */
class BrowserLongHlsManifestTest {
    private val base = "https://cdn.example/vod/index.m3u8"
    private val end = "#EXT-X-ENDLIST"
    private val header = "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:6\n#EXT-X-MEDIA-SEQUENCE:0\n"
    private fun key(name: String) = "#EXT-X-KEY:METHOD=AES-128,URI=\"$name\"\n"
    private fun parse(text: String, complete: Boolean = true) = BrowserMediaManifest.parseHls(base, text, complete)
    private fun manifest(count: Int, longUrls: Boolean = false): String = buildString {
        append(header).append(key("content.key"))
        repeat(count) { index ->
            append("#EXTINF:6,\nsegment-").append(index)
            if (longUrls) append('-').append("x".repeat(150))
            append(".bin\n")
        }
        append(end)
    }

    @Test fun completeLongPlaylistKeepsAllMetadataButOnlyTheBoundedDiscoverySample() {
        val text = manifest(291, longUrls = true)
        assertTrue(text.toByteArray(Charsets.UTF_8).size > MediaProbePolicy.MAX_RESPONSE_BYTES)
        val summary = parse(text)
        assertTrue(summary.supported)
        assertTrue(summary.standardEncryption)
        assertTrue(summary.aes128SaveEligible)
        assertFalse(summary.needsFullReadForSave)
        assertEquals(291, summary.segmentCount)
        assertEquals(1746.0, summary.durationSeconds!!, 0.0)
        assertEquals(BrowserMediaManifest.MAX_SEGMENTS, summary.segmentUrls.size)
        assertTrue(summary.segmentUrls.contains("https://cdn.example/vod/segment-0-${"x".repeat(150)}.bin"))
        assertFalse(summary.segmentUrls.any { it.endsWith("content.key") })
    }

    @Test fun incompleteManifestOnlyAllowsAnotherReadAndNeverAuthorizesSaving() {
        val long = manifest(291, longUrls = true).toByteArray(Charsets.UTF_8)
        val sample = long.copyOf(MediaProbePolicy.MAX_RESPONSE_BYTES).toString(Charsets.UTF_8)
        for (text in listOf(sample, manifest(1))) {
            val summary = parse(text, complete = false)
            assertTrue(summary.needsFullReadForSave)
            assertFalse(summary.aes128SaveEligible)
            assertFalse(summary.supported)
            assertNull(summary.segmentCount)
        }
        val invalid = parse("<html>not a playlist</html>", complete = false)
        assertFalse(invalid.needsFullReadForSave)
        assertFalse(invalid.aes128SaveEligible)
    }

    @Test fun unterminatedSampleTailCannotCreateProtectionButCompleteLinesStillCan() {
        val prefix = manifest(1).removeSuffix(end)
        val protection = "#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"skd://synthetic\""
        for (tail in listOf("#EXT-X-KEY:METHOD=AES-", "#EXT-X-KEY:METHOD=SAMPLE-AES", protection)) {
            val partial = parse(prefix + tail, complete = false)
            assertFalse(tail, partial.protectedContent)
            assertTrue(tail, partial.needsFullReadForSave)
            assertFalse(tail, partial.aes128SaveEligible)
        }
        for (separator in listOf("\n", "\r\n", "\r")) {
            val protected = parse(prefix + protection + separator + "#EXT-X-KEY:METHOD=AES-", complete = false)
            assertTrue(protected.protectedContent)
            assertFalse(protected.needsFullReadForSave)
        }
        assertTrue(parse(prefix + protection, complete = true).protectedContent)
        assertTrue(parse(manifest(1), complete = true).aes128SaveEligible)
    }

    @Test fun fullSegmentLimitDoesNotUseTheDiscoveryUrlSampleLimit() {
        val atLimit = parse(manifest(BrowserMediaManifest.MAX_SAVE_SEGMENTS))
        assertTrue(atLimit.aes128SaveEligible)
        assertEquals(BrowserMediaManifest.MAX_SAVE_SEGMENTS, atLimit.segmentCount)
        assertEquals(BrowserMediaManifest.MAX_SEGMENTS, atLimit.segmentUrls.size)
        val over = parse(manifest(BrowserMediaManifest.MAX_SAVE_SEGMENTS + 1))
        assertFalse(over.aes128SaveEligible)
        assertFalse(over.needsFullReadForSave)
        assertTrue(over.segmentUrls.size <= BrowserMediaManifest.MAX_SEGMENTS)
    }

    @Test fun keyLimitCountsOnlyDistinctKeysActuallyUsedByMediaSegments() {
        fun rotations(count: Int) = buildString {
            append(header)
            repeat(count) { index -> append(key("key-$index.bin")).append("#EXTINF:6,\nsegment-$index.bin\n") }
            append(end)
        }
        assertTrue(parse(rotations(BrowserMediaManifest.MAX_SAVE_KEYS)).aes128SaveEligible)
        val over = parse(rotations(BrowserMediaManifest.MAX_SAVE_KEYS + 1))
        assertFalse(over.aes128SaveEligible)
        assertFalse(over.needsFullReadForSave)

        val unusedDeclarations = buildString {
            append(header)
            repeat(BrowserMediaManifest.MAX_SAVE_KEYS + 1) { append(key("unused-$it.bin")) }
            append(key("used.bin")).append("#EXTINF:6,\nsegment.bin\n")
            append("#EXT-X-KEY:METHOD=NONE\n#EXTINF:6,\nclear.bin\n").append(end)
        }
        assertTrue(parse(unusedDeclarations).aes128SaveEligible)
    }

    @Test fun bodyLimitIsAnExactUtf8ByteLimitIncludingTrailingBytes() {
        val exact = paddedBody(BrowserMediaManifest.MAX_MANIFEST_BYTES)
        assertEquals(BrowserMediaManifest.MAX_MANIFEST_BYTES, exact.toByteArray(Charsets.UTF_8).size)
        assertTrue(parse(exact).aes128SaveEligible)
        val extraByte = parse(exact + " ")
        assertFalse(extraByte.supported)
        assertFalse(extraByte.aes128SaveEligible)
        assertFalse(extraByte.needsFullReadForSave)

        val multibyte = exact.replaceFirst("x", "界")
        assertEquals(exact.length, multibyte.length)
        assertEquals(BrowserMediaManifest.MAX_MANIFEST_BYTES + 2, multibyte.toByteArray(Charsets.UTF_8).size)
        assertFalse(parse(multibyte).aes128SaveEligible)
    }

    @Test fun lineCountLimitAcceptsItsBoundaryWithoutAuthorizingAnAdditionalLine() {
        val minimal = manifest(1)
        val extraLines = BrowserMediaManifest.MAX_MANIFEST_LINES - minimal.lineSequence().count()
        val exact = minimal.removeSuffix(end) + "#\n".repeat(extraLines) + end
        assertEquals(BrowserMediaManifest.MAX_MANIFEST_LINES, exact.lineSequence().count())
        assertTrue(parse(exact).aes128SaveEligible)
        val over = parse(exact.removeSuffix(end) + "#\n" + end)
        assertFalse(over.supported)
        assertFalse(over.aes128SaveEligible)
        assertFalse(over.needsFullReadForSave)
    }

    @Test fun lineLengthLimitRejectsAnOverlongCommentEvenWhenTheBodyIsSmall() {
        val prefix = manifest(1).removeSuffix(end)
        val comment = "#" + "x".repeat(BrowserMediaManifest.MAX_LINE_LENGTH - 1)
        assertEquals(BrowserMediaManifest.MAX_LINE_LENGTH, comment.length)
        assertTrue(parse(prefix + comment + "\n" + end).aes128SaveEligible)
        val over = parse(prefix + comment + "x\n" + end)
        assertFalse(over.supported)
        assertFalse(over.aes128SaveEligible)
        assertFalse(over.needsFullReadForSave)
    }

    @Test fun lateProtectionAndCompleteLiveManifestsCannotBecomeFullReadSaveProof() {
        val tailProtection = manifest(291, longUrls = true).removeSuffix(end) +
            "#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"skd://synthetic\"\n#EXTINF:6,\nprotected.bin\n" + end
        for (complete in listOf(true, false)) {
            val protected = parse(tailProtection, complete)
            assertTrue(protected.protectedContent)
            assertFalse(protected.aes128SaveEligible)
            assertFalse(protected.needsFullReadForSave)
        }
        val live = parse(manifest(291).removeSuffix(end))
        assertEquals(true, live.isLive)
        assertFalse(live.aes128SaveEligible)
        assertFalse(live.needsFullReadForSave)
    }

    /** Comment lines fill the byte budget without breaking the independent line limits. */
    private fun paddedBody(bytes: Int): String {
        val prefix = manifest(1).removeSuffix(end)
        var remaining = bytes - (prefix + end).toByteArray(Charsets.UTF_8).size
        return buildString(bytes) {
            append(prefix)
            while (remaining > 0) {
                val chunk = minOf(BrowserMediaManifest.MAX_LINE_LENGTH + 1, remaining)
                if (chunk == 1) append('\n')
                else append('#').append("x".repeat(chunk - 2)).append('\n')
                remaining -= chunk
            }
            append(end)
        }
    }
}
