package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test

class BrowserAudioDetectionTest {
    @Test fun completeAudioFilesAreCollectedFromNativeRequestsAndResourceHistory() {
        for (extension in listOf("mp3", "m4a", "aac", "ogg", "oga", "wav", "flac", "opus")) {
            val url = "https://media.example/sound.${extension.uppercase()}?signature=synthetic%2Bvalue"
            val request = MediaSniffer()
            assertTrue(extension, request.observeRequest(url, false))
            assertEquals("AUDIO", request.snapshot().single().kind)
            assertEquals(url, request.snapshot().single().url)
            val history = MediaSniffer()
            assertTrue(extension, history.observePerformance(url))
            assertEquals("AUDIO", history.snapshot().single().kind)
            assertFalse(history.snapshot().single().canDownload)
        }
        assertNull(BrowserDynamicMediaSources.resource("https://media.example/api?name=sound.flac"))
        assertNull(BrowserDynamicMediaSources.resource("https://media.example/part.cmfa"))
    }

    @Test fun positiveAudioDomHintSurvivesGenericContainersButNotAdaptiveFormatIdentity() {
        for (path in listOf("resource?id=1", "sound.mp4", "sound.webm", "sound.flac")) {
            val sniffer = MediaSniffer()
            assertTrue(sniffer.observeDom("https://media.example/$path", "audio"))
            assertEquals(path, "AUDIO", sniffer.snapshot().single().kind)
        }
        for ((path, kind) in listOf("master.m3u8" to "HLS", "manifest.mpd" to "DASH")) {
            val sniffer = MediaSniffer()
            assertTrue(sniffer.observeDom("https://media.example/$path", "audio"))
            assertEquals(kind, sniffer.snapshot().single().kind)
        }
    }

    @Test fun exactAudioMimeAliasesWorkForAcceptAndResponseEvidence() {
        for (mime in listOf("audio/mpeg", "audio/mp3", "audio/x-mp3", "audio/mp4", "audio/x-m4a",
            "audio/aac", "audio/aacp", "audio/x-aac", "audio/ogg", "audio/opus", "audio/flac",
            "audio/x-flac", "audio/webm", "audio/wav", "audio/wave", "audio/x-wav", "audio/vnd.wave")) {
            assertEquals(mime, "AUDIO", MediaSniffer.kindFromAccept("$mime; q=0.8, */*;q=0.1"))
            assertEquals(mime, "AUDIO", MediaProbePolicy.classify(" ${mime.uppercase()}; charset=binary", ByteArray(0))?.kind)
        }
        assertEquals("AUDIO", MediaSniffer.kindFromAccept("audio/*, */*;q=0.1"))
        assertNull(MediaProbePolicy.classify("audio/*", ByteArray(0)))
        assertNull(MediaSniffer.kindFromAccept("audio/flac;q=0, */*"))
        assertNull(MediaSniffer.kindFromAccept("application/json; note=audio/mpeg"))
        assertNull(MediaProbePolicy.classify("application/octet-stream", ByteArray(0)))
    }

    @Test fun audioManifestMimeKeepsHlsTransportAndAudioMp4KeepsAudioMetadata() {
        for (mime in listOf("audio/mpegurl", "audio/x-mpegurl", "application/mpegurl")) {
            assertEquals(mime, "HLS", MediaSniffer.kindFromAccept(mime))
            assertEquals(mime, "HLS", MediaProbePolicy.classify(mime, ByteArray(0))?.kind)
        }
        val mp4 = byteArrayOf(0, 0, 0, 24, 102, 116, 121, 112, 105, 115, 111, 109)
        assertEquals("AUDIO", MediaProbePolicy.classify("audio/x-m4a", mp4)?.kind)
        assertEquals("VIDEO", MediaProbePolicy.classify("video/mp4", mp4)?.kind)
    }

    @Test fun audioApiPathsBecomeBoundedPotentialsWithoutClaimingTheyArePlayable() {
        for (path in listOf("api/audio?id=1", "sound?id=1", "music/listen?id=1")) {
            val url = "https://media.example/$path"
            val sniffer = MediaSniffer()
            assertTrue(path, sniffer.observePotentialRequest(url, false, "GET"))
            assertTrue(sniffer.snapshot().isEmpty())
            assertEquals(url, sniffer.probeTargets().single().url)
            assertFalse(MediaProbePolicy.couldContainMedia(url, "POST", false))
            assertFalse(MediaProbePolicy.couldContainMedia(url, "GET", true))
        }
        for (path in listOf("audio.png", "music.json", "sound.js", "audio/part.m4s", "api?id=1")) {
            assertFalse(path, MediaProbePolicy.couldContainMedia("https://media.example/$path", "GET", false))
        }
    }

    @Test fun sameDocumentAudioElementDescribesTheNativeRequestWithoutReplacingItsContext() {
        for (extension in listOf("webm", "mp4")) {
            val page = "https://page.example/watch"
            val url = "https://media.example/sound.$extension"
            val sniffer = MediaSniffer()
            val generation = sniffer.beginPage(page)
            val headers = mapOf("User-Agent" to "native-request")
            sniffer.observeRequest(url, false, headers, contextIdentity = "native")
            sniffer.observeSource(url, "native", generation, page)
            val original = sniffer.snapshot().single()
            sniffer.observeDom(url, "audio", mapOf("User-Agent" to "dom"), "element", generation)
            sniffer.observeSource(url, "element", generation, page, "audio-player")
            val displayed = sniffer.groupedSnapshot().single()
            assertEquals("AUDIO", displayed.kind)
            assertEquals(original.id, displayed.id)
            assertEquals(MediaSniffer.Source.REQUEST, displayed.source)
            assertEquals(headers, displayed.safeHeaders)
            assertFalse(displayed.canDownload)
            assertEquals("VIDEO", sniffer.snapshot().single { it.id == original.id }.kind)
        }
    }

    @Test fun sameContextElementEvidenceSurvivesNativeAndProbeUpdatesButVideoConflictBlocksAudioRelabeling() {
        val page = "https://page.example/watch"
        val url = "https://media.example/sound.webm"
        val sniffer = MediaSniffer()
        val generation = sniffer.beginPage(page)
        val headers = mapOf("User-Agent" to "native-request")
        sniffer.observeRequest(url, false, headers, contextIdentity = "same")
        sniffer.observeSource(url, "same", generation, page)
        sniffer.observeDom(url, "audio", mapOf("User-Agent" to "dom"), "same", generation)
        val stored = sniffer.snapshot().single()
        assertEquals("VIDEO", stored.kind)
        assertEquals(MediaSniffer.Source.REQUEST, stored.source)
        assertEquals(headers, stored.safeHeaders)
        assertTrue(stored.audioElementObserved)
        assertFalse(stored.videoElementObserved)
        assertEquals("AUDIO", sniffer.groupedSnapshot().single().kind)
        sniffer.observeProbeResult(url, MediaProbePolicy.Result("VIDEO", "Container MIME", mimeType = "video/webm"), "same", generation)
        val verified = sniffer.snapshot().single()
        assertTrue(verified.audioElementObserved)
        assertEquals("video/webm", verified.mimeType)
        assertEquals("AUDIO", sniffer.groupedSnapshot().single().kind)
        sniffer.observeDom(url, "video", contextIdentity = "same", expectedGeneration = generation)
        assertTrue(sniffer.snapshot().single().videoElementObserved)
        assertEquals("VIDEO", sniffer.groupedSnapshot().single().kind)
    }

    @Test fun audioDescriptionCannotCrossDocumentOrUnknownOwnershipAndCannotOverrideAVideoElement() {
        val page = "https://page.example/watch"
        val url = "https://media.example/sound.webm"
        for (nativeDocument in listOf("", page)) {
            val sniffer = MediaSniffer()
            val generation = sniffer.beginPage(page)
            sniffer.observeRequest(url, false, contextIdentity = "native")
            if (nativeDocument.isNotEmpty()) sniffer.observeSource(url, "native", generation, nativeDocument)
            sniffer.observeDom(url, "audio", contextIdentity = "foreign")
            sniffer.observeSource(url, "foreign", generation, "https://frame.example/player", "audio-player")
            assertEquals("VIDEO", sniffer.groupedSnapshot().single().kind)
        }
        val conflicting = MediaSniffer()
        val generation = conflicting.beginPage(page)
        conflicting.observeRequest(url, false, contextIdentity = "native")
        conflicting.observeSource(url, "native", generation, page)
        for (kind in listOf("audio", "video")) {
            conflicting.observeDom(url, kind, contextIdentity = kind)
            conflicting.observeSource(url, kind, generation, page, "$kind-player")
        }
        assertEquals("VIDEO", conflicting.groupedSnapshot().single().kind)
    }
}
