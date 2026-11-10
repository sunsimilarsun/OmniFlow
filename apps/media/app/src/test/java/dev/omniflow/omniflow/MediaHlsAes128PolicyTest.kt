package dev.omniflow.omniflow

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Uses Media3's production URI resolver, including Android TextUtils through Robolectric. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class MediaHlsAes128PolicyTest {
    @Test fun defaultIdentityAndSequenceNeedNeitherVersionNorTargetDuration() {
        val result = inspect(vod())
        assertEquals(MediaHlsAes128Policy.Kind.MEDIA, result.kind)
        assertTrue(result.encrypted)
        assertEquals(setOf("$DIRECTORY/keys/first.bin"), result.keyUris)
        assertTrue(result.childManifestUris.isEmpty())
        assertEquals(result, inspect("\uFEFF" + vod().replace("\n", "\r\n")))
    }

    @Test fun quotedIdentityAndVersionOneAcceptExtensionlessAndBinResources() {
        val text = vod(key = "METHOD=AES-128,URI=\"../key?token=a%2Bb,c\",KEYFORMAT=\"identity\",KEYFORMATVERSIONS=\"1\"",
            segments = segment("asset") + segment("another.bin"))
        val result = inspect(text)
        assertTrue(result.encrypted)
        assertEquals(setOf("https://media.example/key?token=a%2Bb,c"), result.keyUris)
    }

    @Test fun hexadecimalIvIsAnUnsignedIntegerOfAtMost128Bits() {
        listOf("0x0", "0x1", "0XabcDEF", "0x123456789abcdef", "0x" + "0".repeat(32),
            "0x" + "f".repeat(32)).forEach { iv ->
            assertTrue(iv, inspect(vod(key = "$KEY,IV=$iv")).encrypted)
        }
    }

    @Test fun malformedOrOversizedIvIsRejectedBeforeParserTruncation() {
        listOf("15", "0x", "-0x1", "0x-1", "0xGG", "\"0x1\"", "0x" + "1".repeat(33),
            "0x1 ", "0x1,IV=0x2").forEach { iv ->
            // Add another attribute so whitespace in IV is not removed as trailing line whitespace.
            rejected(INVALID, vod(key = "$KEY,IV=$iv,KEYFORMAT=\"identity\""), iv)
        }
    }

    @Test fun rotationAndNoneTrackOnlyKeysActuallyUsedBySegments() {
        val text = "#EXTM3U\n#EXT-X-MEDIA-SEQUENCE:41\n" +
            "#EXT-X-KEY:METHOD=AES-128,URI=\"unused.bin\"\n" +
            "#EXT-X-KEY:$KEY,IV=0x29\n" + segment("encrypted-a.bin") +
            "#EXT-X-KEY:METHOD=NONE\n" + segment("clear.bin") +
            "#EXT-X-KEY:METHOD=AES-128,URI=\"keys/second.bin\",IV=0x2b\n" + segment("encrypted-b.bin") +
            "#EXT-X-KEY:$KEY\n" + segment("encrypted-c.bin") + "#EXT-X-ENDLIST\n"
        val result = inspect(text)
        assertTrue(result.encrypted)
        assertEquals(setOf("$DIRECTORY/keys/first.bin", "$DIRECTORY/keys/second.bin"), result.keyUris)
    }

    @Test fun unsupportedMethodCannotBeHiddenByALaterNoneOrValidKey() {
        listOf("SAMPLE-AES", "SAMPLE-AES-CTR", "AES-256", "UNKNOWN", "aes-128").forEach { method ->
            listOf("METHOD=NONE", KEY).forEach { replacement ->
                rejected(UNSUPPORTED, "#EXTM3U\n#EXT-X-KEY:METHOD=$method,URI=\"key.bin\"\n" +
                    "#EXT-X-KEY:$replacement\n" + segment() + "#EXT-X-ENDLIST\n", "$method -> $replacement")
            }
        }
    }

    @Test fun unsupportedKeyFormatAndVersionCannotBeHiddenByNone() {
        listOf("KEYFORMAT=\"com.apple.streamingkeydelivery\"", "KEYFORMAT=\"unknown\"",
            "KEYFORMAT=\"Identity\"", "KEYFORMATVERSIONS=\"2\"", "KEYFORMATVERSIONS=\"1/2\"").forEach { attribute ->
            rejected(UNSUPPORTED, vod(key = "$KEY,$attribute", segments = "#EXT-X-KEY:METHOD=NONE\n" + segment()), attribute)
        }
    }

    @Test fun sessionKeysAreRejectedEvenForOtherwiseClearMediaOrMaster() {
        listOf("#EXT-X-SESSION-KEY:$KEY", "#EXT-X-SESSION-KEY:METHOD=NONE",
            "#EXT-X-SESSION-KEY:METHOD=SAMPLE-AES,URI=\"key.bin\"").forEach { tag ->
            rejected(UNSUPPORTED, "#EXTM3U\n$tag\n" + segment() + "#EXT-X-ENDLIST\n", tag)
            rejected(UNSUPPORTED, "#EXTM3U\n$tag\n#EXT-X-STREAM-INF:BANDWIDTH=1\nchild.m3u8\n", tag)
        }
    }

    @Test fun ambiguousOrUnquotedKeyAttributesAreRejected() {
        listOf("$KEY,KEYFORMAT=identity", "$KEY,KEYFORMATVERSIONS=1",
            "$KEY,KEYFORMAT=\"identity\",KEYFORMAT=\"identity\"", "$KEY,KEYFORMATVERSIONS=\"1\",KEYFORMATVERSIONS=\"1\"",
            "$KEY,METHOD=AES-128", "$KEY,URI=\"other.bin\"", "$KEY,UNKNOWN=value",
            "METHOD=\"AES-128\",URI=\"key.bin\"", "METHOD=AES-128,URI=key.bin", "METHOD=AES-128,URI=\"\"",
            "METHOD=AES-128", "URI=\"key.bin\"", "$KEY,", "$KEY, KEYFORMAT=\"identity\"",
            "METHOD=AES-128,URI=\"key.bin", "METHOD=AES-128,URI=\"key.bin\"suffix").forEach { key ->
            rejected(INVALID, vod(key = key), key)
        }
    }

    @Test fun noneMustNotCarryStaleEncryptionAttributes() {
        listOf("METHOD=NONE,URI=\"key.bin\"", "METHOD=NONE,IV=0x1",
            "METHOD=NONE,KEYFORMAT=\"identity\"", "METHOD=NONE,KEYFORMATVERSIONS=\"1\"").forEach { key ->
            rejected(INVALID, vod(key = key), key)
        }
        val clear = inspect(vod(key = "METHOD=NONE"))
        assertFalse(clear.encrypted)
        assertTrue(clear.keyUris.isEmpty())
    }

    @Test fun keyAndSegmentUrisRejectDowngradesFragmentsUserInfoAndNonHttpSchemes() {
        listOf("http://media.example/plain.bin", "https://media.example/part.bin#fragment", "part.bin#fragment",
            "https://user:pass@media.example/part.bin", "//user@media.example/part.bin", "file:///part.bin",
            "data:application/octet-stream,bytes", "javascript:invalid", "https://media.example:0/part.bin",
            "https://media.example:65536/part.bin", "bad space.bin", "bad%xx.bin").forEach { uri ->
            rejected(INVALID, vod(key = "METHOD=AES-128,URI=\"$uri\""), "key URI $uri")
            rejected(INVALID, vod(segments = segment(uri)), "segment URI $uri")
        }
    }

    @Test fun manifestUriMustAlsoBeSafeAndRelativeKeysKeepTheirQuery() {
        listOf("https://user@media.example/list.m3u8", "$BASE#fragment", "file:///list.m3u8",
            "https://media.example:0/list.m3u8").forEach { uri -> rejected(INVALID, vod(), uri, uri) }
        val result = MediaHlsAes128Policy.inspect("$BASE?signature=manifest",
            vod(key = "METHOD=AES-128,URI=\"../key.bin?signature=a%2Bb&n=1\""))
        assertEquals(setOf("https://media.example/key.bin?signature=a%2Bb&n=1"), result.keyUris)
        assertEquals(setOf("https://cdn.example/key.bin"), inspect(vod(key =
            "METHOD=AES-128,URI=\"https://cdn.example/key.bin\"")).keyUris)
    }

    @Test fun queryOnlyReferenceKeepsTheManifestPathLikeMedia3() {
        val result = MediaHlsAes128Policy.inspect("$BASE?signature=manifest",
            vod(key = "METHOD=AES-128,URI=\"?signature=key%2Bvalue\"", segments = segment("?part=41")))
        assertEquals(setOf("$BASE?signature=key%2Bvalue"), result.keyUris)
    }

    @Test fun sequenceIsANonNegativeLongDeclaredAtMostOnceBeforeSegments() {
        listOf("-1", "+1", "1.0", "1e2", "", "9223372036854775808").forEach { sequence ->
            rejected(INVALID, vod(extra = "#EXT-X-MEDIA-SEQUENCE:$sequence\n"), sequence)
        }
        rejected(INVALID, vod(extra = "#EXT-X-MEDIA-SEQUENCE:1\n#EXT-X-MEDIA-SEQUENCE:1\n"))
        rejected(INVALID, vod(segments = segment() + "#EXT-X-MEDIA-SEQUENCE:1\n" + segment("next.bin")))
        rejected(INVALID, vod(segments = "#EXTINF:1,\n#EXT-X-MEDIA-SEQUENCE:1\npart.bin\n"))
        listOf("0", "41", "00041").forEach { sequence ->
            assertTrue(inspect(vod(extra = "#EXT-X-MEDIA-SEQUENCE:$sequence\n")).encrypted)
        }
    }

    @Test fun sequencePlusLastSegmentIndexMustNotOverflow() {
        assertTrue(inspect(vod(extra = "#EXT-X-MEDIA-SEQUENCE:${Long.MAX_VALUE}\n")).encrypted)
        rejected(INVALID, vod(extra = "#EXT-X-MEDIA-SEQUENCE:${Long.MAX_VALUE}\n", segments = segments(2)))
        assertTrue(inspect(vod(extra = "#EXT-X-MEDIA-SEQUENCE:${Long.MAX_VALUE - 1}\n", segments = segments(2))).encrypted)
        rejected(INVALID, vod(extra = "#EXT-X-MEDIA-SEQUENCE:${Long.MAX_VALUE - 1}\n", segments = segments(3)))
    }

    @Test fun endListMustFollowCompleteSegmentsAndBeFinalForMediaData() {
        listOf(segment() + "#EXT-X-ENDLIST\n" + segment("later.bin"),
            segment() + "#EXT-X-ENDLIST\n", "#EXTINF:1,\n", "part.bin\n",
            "#EXTINF:1,\n#EXTINF:2,\npart.bin\n", "").forEach { body ->
            rejected(INVALID, vod(segments = body), body)
        }
    }

    @Test fun finitePositiveTotalDurationIsRequiredButZeroDurationOneSegmentIsAllowed() {
        listOf("-1", "NaN", "Infinity", "-Infinity", "invalid", "").forEach { duration ->
            rejected(INVALID, vod(segments = segment(duration = duration)), duration)
        }
        rejected(INVALID, vod(segments = segment(duration = "0")))
        rejected(INVALID, vod(segments = segment(duration = "1e308") + segment("next.bin", "1e308")))
        assertTrue(inspect(vod(segments = segment(duration = "0") + segment("next.bin", "0.25"))).encrypted)
    }

    @Test fun liveAesMediaNeedsAFiniteEndList() {
        rejected(LAYOUT, vod().replace("#EXT-X-ENDLIST\n", ""))
        // PLAYLIST-TYPE=VOD alone does not prove that the complete segment set was received.
        rejected(LAYOUT, vod(extra = "#EXT-X-PLAYLIST-TYPE:VOD\n").replace("#EXT-X-ENDLIST\n", ""))
    }

    @Test fun unsupportedAesLayoutsAreRejectedWhereverTheirTagsOccur() {
        listOf("#EXT-X-MAP:URI=\"init.bin\"", "#EXT-X-BYTERANGE:10@0",
            "#EXT-X-PART:DURATION=0.5,URI=\"part.bin\"", "#EXT-X-PART-INF:PART-TARGET=0.5",
            "#EXT-X-PRELOAD-HINT:TYPE=PART,URI=\"next.bin\"", "#EXT-X-SERVER-CONTROL:CAN-BLOCK-RELOAD=YES",
            "#EXT-X-SKIP:SKIPPED-SEGMENTS=1", "#EXT-X-RENDITION-REPORT:URI=\"other.m3u8\"",
            "#EXT-X-GAP", "#EXT-X-DISCONTINUITY", "#EXT-X-DISCONTINUITY-SEQUENCE:1",
            "#EXT-X-I-FRAMES-ONLY").forEach { tag ->
            rejected(LAYOUT, vod(extra = "$tag\n"), tag)
            rejected(LAYOUT, vod(segments = segment() + "$tag\n"), "late $tag")
        }
    }

    @Test fun aesMasterAndMixedMasterMediaAreNotPromotedToSupportedMedia() {
        listOf("#EXT-X-STREAM-INF:BANDWIDTH=1000\nchild.m3u8\n",
            "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"Audio\",URI=\"audio.m3u8\"\n",
            "#EXT-X-I-FRAME-STREAM-INF:BANDWIDTH=1000,URI=\"iframe.m3u8\"\n").forEach { master ->
            rejected(LAYOUT, vod(extra = master), master)
        }
    }

    @Test fun clearMasterKeepsVariantAndRenditionUris() {
        val result = inspect("#EXTM3U\n" +
            "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"Audio\",URI=\"audio.m3u8\"\n" +
            "#EXT-X-STREAM-INF:BANDWIDTH=1000,AUDIO=\"a\"\nvideo.m3u8?token=1\n" +
            "#EXT-X-I-FRAME-STREAM-INF:BANDWIDTH=200,URI=\"iframe.m3u8\"\n")
        assertEquals(MediaHlsAes128Policy.Kind.MASTER, result.kind)
        assertFalse(result.encrypted)
        assertTrue(result.keyUris.isEmpty())
        assertEquals(setOf("$DIRECTORY/audio.m3u8", "$DIRECTORY/video.m3u8?token=1",
            "$DIRECTORY/iframe.m3u8"), result.childManifestUris)
    }

    @Test fun aesAcceptsTwentyThousandSegmentsButRejectsTheNextOne() {
        assertTrue(inspect(vod(segments = segments(20_000))).encrypted)
        rejected("AES128_LIMIT_EXCEEDED", vod(segments = segments(20_001)))
    }

    @Test fun aesManifestByteLimitIsInclusive() {
        val base = vod()
        val exact = base + "#" + "x".repeat(2 * 1024 * 1024 - base.toByteArray(Charsets.UTF_8).size - 2) + "\n"
        assertEquals(2 * 1024 * 1024, exact.toByteArray(Charsets.UTF_8).size)
        assertTrue(inspect(exact).encrypted)
        rejected("AES128_LIMIT_EXCEEDED", exact.dropLast(1) + "x\n")
    }

    @Test fun aesManifestLimitCountsUtf8BytesRatherThanCharacters() {
        val text = vod() + "#" + "密".repeat(700_000) + "\n"
        assertTrue(text.length < 2 * 1024 * 1024)
        assertTrue(text.toByteArray(Charsets.UTF_8).size > 2 * 1024 * 1024)
        rejected("AES128_LIMIT_EXCEEDED", text)
    }

    @Test fun clearMediaAndMasterRemainCompatibleWithLargeSamples() {
        val largeComment = "#" + "x".repeat(33000) + "\n"
        val clearMedia = "#EXTM3U\n" + segments(300) + "#EXT-X-ENDLIST\n" + largeComment
        val media = inspect(clearMedia)
        assertEquals(MediaHlsAes128Policy.Kind.MEDIA, media.kind)
        assertFalse(media.encrypted)
        val master = inspect("#EXTM3U\n$largeComment#EXT-X-STREAM-INF:BANDWIDTH=1\nvideo.m3u8\n")
        assertEquals(MediaHlsAes128Policy.Kind.MASTER, master.kind)
        assertFalse(master.encrypted)
        assertEquals(setOf("$DIRECTORY/video.m3u8"), master.childManifestUris)
    }

    @Test fun actualUniqueKeysAreBoundedBeforeNetworkWithoutLimitingRepeatedDeclarations() {
        fun rotation(count: Int) = "#EXTM3U\n" + (0 until count).joinToString("") {
            "#EXT-X-KEY:METHOD=AES-128,URI=\"key-$it.bin\"\n#EXTINF:1,\nsegment-$it.bin\n"
        } + "#EXT-X-ENDLIST\n"
        assertEquals(256, inspect(rotation(256)).keyUris.size)
        rejected("AES128_LIMIT_EXCEEDED", rotation(257))
        val repeated = rotation(1000).replace(Regex("key-[0-9]+\\.bin"), "same.bin")
        assertEquals(1, inspect(repeated).keyUris.size)
    }

    @Test fun longBaseDoesNotMultiplyRetainedSegmentReferences() {
        val base = "https://media.example/" + "directory/".repeat(400) + "index.m3u8"
        val text = vod(segments = segments(20_000))
        val plan = MediaHlsAes128Policy.inspect(base, text)
        assertEquals(20_000, plan.segmentReferences.size)
        assertTrue(plan.segmentReferences.sumOf(String::length) < text.length)
        assertTrue(plan.segmentReferences.none { it.startsWith("https://") })
        val resolved = plan.resolvedSegmentUris().iterator()
        assertTrue(resolved.hasNext())
        assertTrue(resolved.next().startsWith("https://media.example/directory/"))
    }

    @Test fun malformedKeyTagsAndMissingHeaderCannotEvadeRawInspection() {
        listOf("#EXT-X-KEY", "#EXT-X-KEY=METHOD=AES-128", "#EXT-X-KEY:",
            "#EXT-X-KEY:$KEY,KEYFORMAT=\"iden\t tity\"").forEach { tag ->
            rejected(INVALID, "#EXTM3U\n$tag\n" + segment() + "#EXT-X-ENDLIST\n", tag)
        }
        rejected(INVALID, vod().removePrefix("#EXTM3U\n"))
        rejected(INVALID, "<html>not a playlist</html>")
    }

    private fun inspect(text: String) = MediaHlsAes128Policy.inspect(BASE, text)

    private fun rejected(reason: String, text: String, label: String = reason, url: String = BASE) {
        try {
            MediaHlsAes128Policy.inspect(url, text)
            fail("Expected $reason: $label")
        } catch (failure: MediaTransferException) {
            assertEquals(label, reason, failure.reason)
        }
    }

    private fun vod(key: String = KEY, extra: String = "", segments: String = segment()): String =
        "#EXTM3U\n$extra#EXT-X-KEY:$key\n$segments#EXT-X-ENDLIST\n"

    private fun segment(uri: String = "part.bin", duration: String = "1"): String = "#EXTINF:$duration,\n$uri\n"
    private fun segments(count: Int): String = (0 until count).joinToString("") { segment("part-$it.bin") }

    private companion object {
        const val DIRECTORY = "https://media.example/vod"
        const val BASE = "$DIRECTORY/index.m3u8"
        const val KEY = "METHOD=AES-128,URI=\"keys/first.bin\""
        const val INVALID = "AES128_MANIFEST_INVALID"
        const val LAYOUT = "AES128_LAYOUT_UNSUPPORTED"
        const val UNSUPPORTED = "ENCRYPTION_UNSUPPORTED"
    }
}
