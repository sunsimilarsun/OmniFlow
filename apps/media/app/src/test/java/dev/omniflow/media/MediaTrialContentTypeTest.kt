package dev.omniflow.media

import androidx.media3.common.MimeTypes
import org.junit.Assert.*
import org.junit.Test

class MediaTrialContentTypeTest {
    private fun type(mime: String? = null, uri: String = "https://media.example/play?token=a%2Bb&quality=1080") =
        MediaTrialContentType.mimeType(uri, mime)

    @Test fun commonHlsAliasesBecomeTheExactMedia3Constant() {
        for (mime in listOf("application/vnd.apple.mpegurl", "application/x-mpegurl", "application/x-mpegURL",
            "audio/mpegurl", "audio/x-mpegurl", "application/mpegurl")) {
            assertEquals(mime, MimeTypes.APPLICATION_M3U8, type(mime))
        }
        assertEquals("application/x-mpegURL", MimeTypes.APPLICATION_M3U8)
        assertEquals(MimeTypes.APPLICATION_M3U8, type("audio/mpegurl", "https://media.example/video.mp4"))
    }

    @Test fun caseWhitespaceAndParametersAreNormalizedForAdaptiveTypes() {
        assertEquals(MimeTypes.APPLICATION_M3U8, type(" Application/Vnd.Apple.MpegURL ; charset=utf-8"))
        assertEquals(MimeTypes.APPLICATION_MPD, type(" APPLICATION/DASH+XML; charset=UTF-8 "))
    }

    @Test fun genericMimeDoesNotHideTheUriPathExtension() {
        for (mime in listOf(null, "application/octet-stream", "text/plain", "video/mp4")) {
            assertEquals(MimeTypes.APPLICATION_M3U8, type(mime, "https://media.example/Master.M3U8?name=video.mp4"))
            assertEquals(MimeTypes.APPLICATION_MPD, type(mime, "https://media.example/Manifest.MPD?name=x.m3u8"))
        }
    }

    @Test fun unknownExtensionlessResourcesRemainAvailableToProgressiveExtractors() {
        for (mime in listOf(null, "application/octet-stream", "text/plain", "video/mp4", "video/webm")) {
            assertNull(type(mime))
        }
        assertNull(type(null, "not a URI"))
    }

    @Test fun queryStringsCannotMasqueradeAsAPathExtension() {
        assertNull(type(null, "https://media.example/play?name=master.m3u8"))
        assertNull(type("text/plain", "https://media.example/play?name=manifest.mpd"))
        assertEquals(MimeTypes.APPLICATION_M3U8, type(null, "https://media.example/master.m3u8?signature=abc%2Bdef&name=manifest.mpd"))
    }

    @Test fun browserAudioHintsAndLegacyAudioSuffixesKeepAudioPresentation() {
        for (mime in listOf("audio/*", "audio/flac", " AUDIO/OGG; codecs=opus ")) {
            assertEquals("AUDIO", MediaTrialContentType.kind("https://media.example/get?id=1", mime))
            assertNull("Descriptive audio metadata must leave progressive extractor detection available", type(mime))
        }
        for (extension in listOf("mp3", "m4a", "aac", "ogg", "oga", "wav", "flac", "opus")) {
            assertEquals(extension, "AUDIO", MediaTrialContentType.kind(
                "https://media.example/sound.${extension.uppercase()}?name=video.mp4", null))
        }
        assertEquals("VIDEO", MediaTrialContentType.kind("https://media.example/get?name=sound.mp3", null))
        assertEquals("VIDEO", MediaTrialContentType.kind("https://media.example/clip.webm", null))
        assertEquals("VIDEO", MediaTrialContentType.kind("not a URI", null))
    }

    @Test fun audioOnlyAdaptiveHintsStillUseTheirManifestTransportKind() {
        assertEquals("HLS", MediaTrialContentType.kind("https://media.example/get?id=1", "audio/mpegurl"))
        assertEquals("HLS", MediaTrialContentType.kind("https://media.example/index.m3u8", "audio/*"))
        assertEquals("DASH", MediaTrialContentType.kind("https://media.example/index.mpd", "audio/*"))
    }
}
