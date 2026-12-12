package dev.omniflow.media

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MediaTrialSourceSelectionTest {
    private val factory get() = DefaultMediaSourceFactory(RuntimeEnvironment.getApplication())

    @Test fun browserHlsMimeAliasesSelectActualHlsSourceIncludingExtensionlessUrls() {
        for (mime in listOf("application/vnd.apple.mpegurl", "application/x-mpegurl", "audio/mpegurl", "application/x-mpegURL")) {
            val item = MediaBrowserHandoffAdapter.mediaItem(MediaTrialPlaybackContract.Candidate("https://media.example/play?id=1", mimeType = mime))
            assertTrue("Expected HLS for $mime", factory.createMediaSource(item) is HlsMediaSource)
        }
    }

    @Test fun genericMimeDoesNotOverrideManifestPathAndOrdinaryMp4RemainsProgressive() {
        val hls = MediaBrowserHandoffAdapter.mediaItem(MediaTrialPlaybackContract.Candidate("https://media.example/one.m3u8?token=1", mimeType = "application/octet-stream"))
        val dash = MediaBrowserHandoffAdapter.mediaItem(MediaTrialPlaybackContract.Candidate("https://media.example/one.mpd", mimeType = "text/plain"))
        val mp4 = MediaBrowserHandoffAdapter.mediaItem(MediaTrialPlaybackContract.Candidate("https://media.example/one.mp4", mimeType = "video/mp4"))
        assertTrue(factory.createMediaSource(hls) is HlsMediaSource)
        assertTrue(factory.createMediaSource(dash) is DashMediaSource)
        assertTrue(factory.createMediaSource(mp4) is ProgressiveMediaSource)
    }
}
