package dev.omniflow.omniflow

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.ProviderInfo
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.net.Uri
import android.os.Looper
import android.os.ParcelFileDescriptor
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowContentResolver
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Real player and a slow local provider; no HTTP or device decoding claim. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class MediaPlaybackTransportRobolectricTest {
    @Test fun actualControllerClientPauseReachesSessionWhileEngineFlagIsAlreadyFalse() {
        withPendingSource { owner, provider ->
            val app: Context = RuntimeEnvironment.getApplication()
            val session = MediaSession.Builder(app, owner.player).build()
            val future = MediaController.Builder(app, session.token).buildAsync()
            var client: PlaybackSessionClient? = null
            try {
                await("controller connected") { future.isDone }
                val controller = future.get()
                val constructor = PlaybackSessionClient::class.java.getDeclaredConstructor(MediaController::class.java)
                constructor.isAccessible = true
                client = constructor.newInstance(controller)
                assertFalse(controller.playWhenReady)
                client.pause()
                await("client pause cancelled pending play intent") { !owner.snapshot().wantsPlay }
                provider.release.countDown()
                await("local source preparation completed") { !owner.snapshot().preparing }
                assertFalse(owner.player.playWhenReady)
                assertFalse(owner.snapshot().wantsPlay)
            } finally {
                client?.close()
                if (client == null) MediaController.releaseFuture(future)
                session.release()
            }
        }
    }

    @Test fun pauseWhileSourcePreparationIsPendingPersistsAfterPreparation() {
        withPendingSource { owner, provider ->
            assertTrue(owner.snapshot().preparing)
            assertTrue(owner.snapshot().wantsPlay)
            // Preparation already made the underlying player's flag false.
            assertFalse(owner.player.playWhenReady)
            owner.player.pause()
            assertFalse("Explicit pause must update intent even with no engine flag change", owner.snapshot().wantsPlay)
            provider.release.countDown()
            await("local source preparation completed") { !owner.snapshot().preparing }
            assertFalse(owner.snapshot().wantsPlay)
            assertFalse(owner.player.playWhenReady)
        }
    }

    @Test fun setPlayWhenReadyFalseWhilePreparingAlsoCancelsPlaybackIntent() {
        withPendingSource { owner, provider ->
            owner.player.playWhenReady = false
            assertFalse(owner.snapshot().wantsPlay)
            provider.release.countDown()
            await("local source preparation completed") { !owner.snapshot().preparing }
            assertFalse(owner.player.playWhenReady)
        }
    }

    @Test fun playDuringPreparationUpdatesIntentWithoutBypassingPreparationGate() {
        withPendingSource { owner, _ ->
            owner.pause()
            assertFalse(owner.snapshot().wantsPlay)
            owner.player.play()
            assertTrue(owner.snapshot().wantsPlay)
            assertFalse("Preparing source must still gate engine playback", owner.player.playWhenReady)
        }
    }

    private fun withPendingSource(check: (PlaybackSessionOwner, SlowProvider) -> Unit) {
        val app: Context = RuntimeEnvironment.getApplication()
        val provider = SlowProvider()
        provider.attachInfo(app, ProviderInfo().apply { authority = AUTHORITY })
        ShadowContentResolver.registerProviderInternal(AUTHORITY, provider)
        val owner = PlaybackSessionOwner(app, wantsPlay = true)
        try {
            val item = checkNotNull(MediaPlaylistStore.item("content://$AUTHORITY/clip.wav", "AUDIO", "Local fixture", emptyMap()))
            owner.select(item, offline = false, cacheOnly = false)
            assertTrue("Preparation reached the provider", provider.entered.await(5, TimeUnit.SECONDS))
            check(owner, provider)
        } finally {
            provider.release.countDown()
            owner.close()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun await(label: String, predicate: () -> Boolean) {
        val deadline = System.nanoTime() + 5_000_000_000L
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (predicate()) return
            Thread.sleep(5)
        }
        assertTrue(label, predicate())
    }

    class SlowProvider : ContentProvider() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        private val firstOpen = AtomicBoolean(true)
        private lateinit var fixture: File
        override fun onCreate(): Boolean {
            val samples = ByteArray(16_000)
            val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
                .put("RIFF".toByteArray()).putInt(36 + samples.size).put("WAVEfmt ".toByteArray())
                .putInt(16).putShort(1).putShort(1).putInt(8_000).putInt(16_000)
                .putShort(2).putShort(16).put("data".toByteArray()).putInt(samples.size).array()
            fixture = File(checkNotNull(context).cacheDir, "transport-fixture.wav").apply { writeBytes(header + samples) }
            return true
        }
        override fun openAssetFile(uri: Uri, mode: String): AssetFileDescriptor {
            if (firstOpen.compareAndSet(true, false)) {
                entered.countDown()
                check(release.await(10, TimeUnit.SECONDS)) { "Test did not release source preparation" }
            }
            return AssetFileDescriptor(ParcelFileDescriptor.open(fixture, ParcelFileDescriptor.MODE_READ_ONLY), 0, fixture.length())
        }
        override fun getType(uri: Uri): String = "audio/wav"
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
    }

    companion object { private const val AUTHORITY = "dev.omniflow.media.test.slow" }
}
