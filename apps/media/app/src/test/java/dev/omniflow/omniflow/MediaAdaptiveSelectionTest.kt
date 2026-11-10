package dev.omniflow.omniflow

import android.content.Context
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.StreamKey
import androidx.media3.exoplayer.BaseRenderer
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.offline.DownloadHelper
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Real DownloadHelper/HTTP manifests and selection. Synthetic capabilities do not test device codecs. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class MediaAdaptiveSelectionTest {
    @Test fun actualHelperFreezesChosenHlsVideoAndChineseAudioAndKeepsEarlierRequestImmutable() {
        withHelper("HLS") { app, helper ->
            val catalog = MediaOfflineDownloads.adaptiveCatalog(helper)
            val low = catalog.options.first { it.type == C.TRACK_TYPE_VIDEO && it.label.contains("180p") }
            val high = catalog.options.first { it.type == C.TRACK_TYPE_VIDEO && it.label.contains("360p") }
            val chinese = catalog.options.first { it.type == C.TRACK_TYPE_AUDIO && it.label.contains("zh") }
            val english = catalog.options.first { it.type == C.TRACK_TYPE_AUDIO && it.label.contains("en") }
            MediaOfflineDownloads.applyAdaptiveSelection(app, helper, catalog, setOf(low.id, chinese.id))
            val first = helper.getDownloadRequest("hls-selection", "HLS".toByteArray())
            assertEquals(listOf(StreamKey(0, 0, 0), StreamKey(0, 1, 1)), first.streamKeys)
            MediaOfflineDownloads.applyAdaptiveSelection(app, helper, catalog, setOf(high.id, english.id))
            val second = helper.getDownloadRequest("other-selection", "HLS".toByteArray())
            assertNotEquals(first.streamKeys, second.streamKeys)
            assertEquals(listOf(StreamKey(0, 0, 0), StreamKey(0, 1, 1)), first.streamKeys)
        }
    }

    @Test fun actualHelperFreezesDashAudioAndVideoWithoutBroadeningToAllTracks() {
        withHelper("DASH") { app, helper ->
            val catalog = MediaOfflineDownloads.adaptiveCatalog(helper)
            val selected = catalog.options.groupBy { it.period to it.type }.values.map { options -> options.first().id }.toSet()
            MediaOfflineDownloads.applyAdaptiveSelection(app, helper, catalog, selected)
            val request = helper.getDownloadRequest("dash-selection", "DASH".toByteArray())
            assertEquals(listOf(StreamKey(0, 0, 0), StreamKey(0, 1, 0)), request.streamKeys)
            assertTrue(runCatching { MediaOfflineDownloads.applyAdaptiveSelection(app, helper, catalog, emptySet()) }.isFailure)
            // Rejected empty choices must not clear the previous valid frozen selection.
            assertEquals(request.streamKeys, helper.getDownloadRequest("dash-selection", "DASH".toByteArray()).streamKeys)
        }
    }

    private fun withHelper(kind: String, block: (Context, DownloadHelper) -> Unit) {
        val base = System.getProperty("omniflow.media.fixtureUrl")
        assumeTrue("Provide mediaFixtureBaseUrl for real DownloadHelper/HTTP selection", !base.isNullOrBlank())
        val url = base!!.trimEnd('/') + if (kind == "HLS") "/hls/master.m3u8" else "/dash/manifest.mpd"
        val app: Context = RuntimeEnvironment.getApplication()
        val renderers = RenderersFactory { _, _, _, _, _ -> arrayOf(
            CapabilitiesRenderer(C.TRACK_TYPE_VIDEO), CapabilitiesRenderer(C.TRACK_TYPE_AUDIO), CapabilitiesRenderer(C.TRACK_TYPE_TEXT)) }
        val helper = DownloadHelper.Factory().setRenderersFactory(renderers)
            .setDataSourceFactory(MediaHttpDataSources.factory(url))
            .create(MediaItem.Builder().setUri(url).setMimeType(if (kind == "HLS") MimeTypes.APPLICATION_M3U8 else MimeTypes.APPLICATION_MPD).build())
        var prepared = false; var error: IOException? = null
        try {
            helper.prepare(object : DownloadHelper.Callback {
                override fun onPrepared(helper: DownloadHelper, tracksInfoAvailable: Boolean) { prepared = tracksInfoAvailable }
                override fun onPrepareError(helper: DownloadHelper, e: IOException) { error = e }
            })
            val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
            while (!prepared && error == null && System.nanoTime() < until) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(5) }
            assertNull("helper preparation error", error); assertTrue("helper prepared real tracks", prepared)
            block(app, helper)
        } finally { helper.release() }
    }
    private class CapabilitiesRenderer(private val type: Int) : BaseRenderer(type) {
        override fun getName() = "FixtureCapabilities$type"
        override fun supportsFormat(format: Format): Int = RendererCapabilities.create(
            if (MimeTypes.getTrackType(format.sampleMimeType) == type) C.FORMAT_HANDLED else C.FORMAT_UNSUPPORTED_TYPE)
        override fun render(positionUs: Long, elapsedRealtimeUs: Long) = Unit
        override fun isReady() = true
        override fun isEnded() = false
    }
}
