package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test

class BrowserMediaManifestEncryptionTest {
    private val url = "https://cdn.example/index.m3u8"
    private fun parse(keys: String) = BrowserMediaManifest.parseHls(url,
        "#EXTM3U\n$keys\n#EXTINF:2,\na.ts\n#EXT-X-ENDLIST", true)

    @Test fun standardIdentityAes128IsTrialPlayableWithoutCallingItDrm() {
        for (format in listOf("", ",KEYFORMAT=\"identity\"")) {
            val manifest = parse("#EXT-X-KEY:METHOD=AES-128,URI=\"key?secret=value\"$format")
            assertTrue(manifest.standardEncryption)
            assertFalse(manifest.protectedContent)
            assertTrue(manifest.note.contains("AES-128"))
            assertFalse(manifest.note.contains("DRM"))
            assertFalse(manifest.note.contains("secret"))
            val sniffer = MediaSniffer()
            sniffer.observeProbeResult(url, MediaProbePolicy.Result("HLS", manifest.note, manifest = manifest))
            val candidate = sniffer.snapshot().single()
            assertEquals(MediaSniffer.Status.ENCRYPTED, candidate.status)
            assertNotNull(sniffer.playbackCandidate(candidate.id))
            assertFalse(candidate.canDownload)
        }
    }

    @Test fun methodNoneDoesNotInventEncryptionOrEraseEarlierEncryptedSegments() {
        val clear = parse("#EXT-X-KEY:METHOD=NONE")
        assertFalse(clear.standardEncryption)
        assertFalse(clear.protectedContent)
        val mixed = parse("#EXT-X-KEY:METHOD=AES-128,URI=\"key\"\n#EXTINF:2,\nfirst.ts\n#EXT-X-KEY:METHOD=NONE")
        assertTrue(mixed.standardEncryption)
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
        val protectedSession = parse("#EXT-X-SESSION-KEY:METHOD=SAMPLE-AES,URI=\"key\"\n#EXT-X-KEY:METHOD=NONE")
        assertTrue(protectedSession.protectedContent)
    }
}
