package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test

class BrowserMediaManifestEncryptionTest {
    private val url = "https://cdn.example/index.m3u8"
    private fun parse(keys: String) = BrowserMediaManifest.parseHls(url,
        "#EXTM3U\n$keys\n#EXTINF:2,\na.ts\n#EXT-X-ENDLIST", true)

    @Test fun completeIdentityAes128CanRequestSavingWithoutCallingItDrm() {
        for (format in listOf("", ",KEYFORMAT=\"identity\"")) {
            val manifest = parse("#EXT-X-KEY:METHOD=AES-128,URI=\"key?secret=value\"$format")
            assertTrue(manifest.standardEncryption)
            assertTrue(manifest.aes128SaveEligible)
            assertFalse(manifest.protectedContent)
            assertTrue(manifest.note.contains("AES-128"))
            assertFalse(manifest.note.contains("DRM"))
            assertFalse(manifest.note.contains("secret"))
            val sniffer = MediaSniffer()
            sniffer.observeProbeResult(url, MediaProbePolicy.Result("HLS", manifest.note, manifest = manifest))
            val candidate = sniffer.snapshot().single()
            assertEquals(MediaSniffer.Status.ENCRYPTED, candidate.status)
            assertNotNull(sniffer.playbackCandidate(candidate.id))
            assertTrue(candidate.canDownload)
        }
    }

    @Test fun methodNoneDoesNotInventEncryptionOrEraseEarlierEncryptedSegments() {
        val clear = parse("#EXT-X-KEY:METHOD=NONE")
        assertFalse(clear.standardEncryption)
        assertFalse(clear.protectedContent)
        val mixed = parse("#EXT-X-KEY:METHOD=AES-128,URI=\"key\"\n#EXTINF:2,\nfirst.ts\n#EXT-X-KEY:METHOD=NONE")
        assertTrue(mixed.standardEncryption)
        assertTrue(mixed.aes128SaveEligible)
        assertFalse(mixed.protectedContent)
    }

    @Test fun sampleAesAndUnknownKeyFormatsKeepSpecificEvidenceAndBlockTrial() {
        for (declaration in listOf("METHOD=SAMPLE-AES,URI=\"skd://key\"",
            "METHOD=AES-128,KEYFORMAT=\"vendor.unknown\",URI=\"key\"",
            "METHOD=NONE,KEYFORMAT=\"vendor.unknown\"")) {
            val manifest = parse("#EXT-X-KEY:$declaration")
            assertTrue(manifest.protectedContent)
            assertFalse(manifest.note.contains("Widevine"))
            assertFalse(manifest.note.contains("skd://key"))
            assertTrue(manifest.note.contains("METHOD="))
            val sniffer = MediaSniffer()
            sniffer.observeProbeResult(url, MediaProbePolicy.Result("HLS", manifest.note, manifest = manifest))
            val candidate = sniffer.snapshot().single()
            assertEquals(MediaSniffer.Status.PROTECTED, candidate.status)
            assertNull(sniffer.playbackCandidate(candidate.id))
            assertFalse(candidate.canDownload)
        }
    }

    @Test fun mixedKeyFormatsAndSessionKeysCannotBeDowngradedByLaterIdentityKey() {
        val mixed = parse("#EXT-X-KEY:METHOD=AES-128,KEYFORMAT=\"vendor.unknown\",URI=\"one\"\n" +
            "#EXT-X-KEY:METHOD=AES-128,KEYFORMAT=\"identity\",URI=\"two\"")
        assertTrue(mixed.protectedContent)
        assertTrue(mixed.standardEncryption)
        val standardSession = parse("#EXT-X-SESSION-KEY:METHOD=AES-128,URI=\"key\"")
        assertTrue(standardSession.standardEncryption)
        assertFalse(standardSession.protectedContent)
        assertFalse(standardSession.aes128SaveEligible)
        val protectedSession = parse("#EXT-X-SESSION-KEY:METHOD=SAMPLE-AES,URI=\"key\"\n#EXT-X-KEY:METHOD=NONE")
        assertTrue(protectedSession.protectedContent)
    }

    @Test fun rotationDefaultSequenceAndExplicitIvNeedNoSegmentFilenameExtension() {
        val manifest = BrowserMediaManifest.parseHls(url, """
            #EXTM3U
            #EXT-X-MEDIA-SEQUENCE:41
            #EXT-X-KEY:METHOD=AES-128,URI="key-a?token=secret",KEYFORMAT="identity",KEYFORMATVERSIONS="1"
            #EXTINF:2,
            media?id=first
            #EXT-X-KEY:METHOD=AES-128,URI="key-b",IV=0x0000000000000000000000000000002a
            #EXTINF:2,
            image.jpg?segment=second
            #EXT-X-KEY:METHOD=NONE
            #EXTINF:2,
            third
            #EXT-X-ENDLIST
        """.trimIndent(), true)
        assertTrue(manifest.aes128SaveEligible)
        assertEquals(3, manifest.segmentCount)
        assertFalse(manifest.note.contains("secret"))
        assertFalse(manifest.segmentUrls.any { "key-" in it })
    }

    @Test fun invalidKeyDeclarationsNeverBecomeSaveProof() {
        for (declaration in listOf(
            "METHOD=AES-128", "METHOD=AES-128,URI=\"\"", "METHOD=AES-128,URI=unquoted",
            "METHOD=AES-128,URI=\"https://user:pass@cdn.example/key\"",
            "METHOD=AES-128,URI=\"http://cdn.example/key\"", "METHOD=AES-128,URI=\"key#fragment\"",
            "METHOD=AES-128,URI=\"key\",IV=0x1FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFF",
            "METHOD=AES-128,URI=\"key\",IV=wrong", "METHOD=AES-128,URI=\"key\",IV=\"0x1\"",
            "METHOD=AES-128,URI=\"key\",KEYFORMATVERSIONS=\"2\"",
            "METHOD=AES-128,URI=\"key\",KEYFORMAT=identity",
            "METHOD=AES-128,URI=\"key\",UNKNOWN=1", "METHOD=AES-128,URI=\"one\",URI=\"two\"",
            "METHOD=AES-128,METHOD=NONE,URI=\"key\"", "METHOD=AES-128,URI=\"key\",")) {
            val manifest = parse("#EXT-X-KEY:$declaration")
            assertFalse(declaration, manifest.aes128SaveEligible)
        }
    }

    @Test fun incompleteLiveMasterAndUnimplementedLayoutsNeverBecomeSaveProof() {
        val key = "#EXT-X-KEY:METHOD=AES-128,URI=\"key\""
        val media = "#EXTM3U\n$key\n#EXTINF:2,\na.ts\n#EXT-X-ENDLIST"
        assertFalse(BrowserMediaManifest.parseHls(url, media, false).aes128SaveEligible)
        assertFalse(BrowserMediaManifest.parseHls(url, media.substringBefore("#EXT-X-ENDLIST"), true).aes128SaveEligible)
        for (tag in listOf("#EXT-X-MAP:URI=\"init.mp4\"", "#EXT-X-BYTERANGE:16@0", "#EXT-X-PART:DURATION=1,URI=\"p.ts\"",
            "#EXT-X-DISCONTINUITY", "#EXT-X-GAP", "#EXT-X-I-FRAMES-ONLY", "#EXT-X-MEDIA-SEQUENCE:-1",
            "#EXT-X-MEDIA-SEQUENCE:0\n#EXT-X-MEDIA-SEQUENCE:1")) {
            assertFalse(tag, parse("$key\n$tag").aes128SaveEligible)
        }
        assertFalse(BrowserMediaManifest.parseHls(url, "#EXTM3U\n#EXT-X-SESSION-KEY:METHOD=AES-128,URI=\"key\"\n" +
            "#EXT-X-STREAM-INF:BANDWIDTH=1000\nchild.m3u8", true).aes128SaveEligible)
        assertFalse(parse("$key\n#EXT-X-MEDIA-SEQUENCE:9223372036854775807\n#EXTINF:2,\nfirst.ts").aes128SaveEligible)
        assertFalse(BrowserMediaManifest.parseHls(url, media + "\n#EXTINF:2,\nafter-end.ts", true).aes128SaveEligible)
    }

    @Test fun saveProofDoesNotSpreadAcrossContextsAndIsClearedByNewFailureOrProtection() {
        val sniffer = MediaSniffer()
        val generation = sniffer.beginPage("https://page.example/watch")
        val manifest = parse("#EXT-X-KEY:METHOD=AES-128,URI=\"key\"")
        sniffer.observeProbeResult(url, MediaProbePolicy.Result("HLS", manifest.note, manifest = manifest), "first", generation)
        val first = sniffer.snapshot().single()
        assertTrue(first.canDownload)
        sniffer.observeRequest(url, false, contextIdentity = "second", expectedGeneration = generation)
        val second = sniffer.snapshot().single { it.contextIdentity == "second" }
        assertEquals(MediaSniffer.Status.ENCRYPTED, second.status)
        assertFalse(second.aes128SaveEligible)
        assertFalse(second.canDownload)
        assertTrue(sniffer.canProbe(second.url, second.contextIdentity, generation))
        assertTrue(sniffer.probeTargets().isEmpty()) // No automatic retry of an encrypted classification.
        sniffer.observeProbeResult(url, MediaProbePolicy.Result(null, "HTTP 403", state = MediaSniffer.Status.NEEDS_CONTEXT), "first", generation)
        assertFalse(sniffer.handoffCandidate(first.id)!!.aes128SaveEligible)
        assertFalse(sniffer.handoffCandidate(first.id)!!.canDownload)
        sniffer.observeProbeResult(url, MediaProbePolicy.Result("HLS", manifest.note, manifest = manifest), "first", generation)
        sniffer.observeDom(url, "protected", contextIdentity = "first", expectedGeneration = generation)
        assertFalse(sniffer.handoffCandidate(first.id)!!.aes128SaveEligible)
        assertFalse(sniffer.handoffCandidate(first.id)!!.canDownload)
        sniffer.beginPage("https://page.example/next")
        assertFalse(sniffer.observeProbeResult(url, MediaProbePolicy.Result("HLS", manifest.note, manifest = manifest), "first", generation))
        assertTrue(sniffer.snapshot().isEmpty())
    }

    @Test fun currentEncryptedCandidateKeepsItsExactUnsupportedLayoutEvidence() {
        val cases = listOf(
            "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"key\"\n#EXT-X-MAP:URI=\"init.mp4\"\n" +
                "#EXTINF:2,\na.ts\n#EXT-X-ENDLIST" to "加密初始化分片尚不支持保存",
            "#EXTM3U\n#EXT-X-SESSION-KEY:METHOD=AES-128,URI=\"key\"\n" +
                "#EXT-X-STREAM-INF:BANDWIDTH=1000\nchild.m3u8" to "主清单尚未完成全部子清单检查")
        for ((text, reason) in cases) {
            val sniffer = MediaSniffer()
            val manifest = BrowserMediaManifest.parseHls(url, text, true)
            assertFalse(manifest.aes128SaveEligible)
            sniffer.observeProbeResult(url, MediaProbePolicy.Result("HLS", manifest.note, manifest = manifest))
            val current = sniffer.snapshot().single { it.url == url }
            assertEquals(MediaSniffer.Status.ENCRYPTED, current.status)
            assertFalse(current.canDownload)
            assertEquals(manifest.note, current.evidence)
            assertTrue(current.evidence.contains(reason))
            assertTrue(sniffer.snapshot().filter { it.id != current.id }.all { !it.aes128SaveEligible })
        }
    }
}
