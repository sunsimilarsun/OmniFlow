package dev.omniflow.omniflow

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.ProviderInfo
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Looper
import android.os.ParcelFileDescriptor
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowContentResolver
import java.io.File
import java.io.FileNotFoundException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Real ExoPlayer owner, held before media-source preparation; this does not test rendering. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(UnstableApi::class)
class MediaPlaybackPreparationRobolectricTest {
    @Test fun supersededPreparationIsCancelledAndPauseDuringPreparationIsRetained() {
        val app: Context = RuntimeEnvironment.getApplication()
        val authority = "media-prepare-" + UUID.randomUUID()
        val provider = BlockingProvider(File(app.cacheDir, "$authority.bin").apply { writeBytes(byteArrayOf(1)) })
        provider.attachInfo(app, ProviderInfo().apply { this.authority = authority })
        ShadowContentResolver.registerProviderInternal(authority, provider)
        fun item(path: String) = checkNotNull(MediaPlaylistStore.item(
            "content://$authority/$path", "VIDEO", path, emptyMap()))
        val owner = PlaybackSessionOwner(app, wantsPlay = false)
        try {
            owner.setWantsPlay(true)
            owner.select(item("first"), false, false)
            await("first document lookup entered") { "/first" in provider.opened }

            owner.setWantsPlay(true)
            owner.select(item("discarded"), false, false)
            owner.setWantsPlay(true)
            owner.select(item("latest"), false, false)
            assertTrue("intended transport is observable even before source preparation", owner.player.playWhenReady)
            owner.player.pause() // Same Player.pause used by system/MediaController transport.
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse("pause during async preparation must win", owner.snapshot().wantsPlay)

            provider.release("/first")
            await("latest document lookup entered") { "/latest" in provider.opened }
            assertEquals(listOf("/first", "/latest"), provider.opened.toList())
            owner.close()
            provider.release("/latest")
            await("closed owner prepare worker exits") {
                Thread.getAllStackTraces().keys.none { it.isAlive && it.name == "omniflow-player-prepare" }
            }
        } finally {
            owner.close()
            provider.releaseAll()
        }
    }

    /** An external provider may ignore thread interruption until its own call returns. */
    private class BlockingProvider(private val file: File) : ContentProvider() {
        val opened = CopyOnWriteArrayList<String>()
        private val releases = ConcurrentHashMap<String, CountDownLatch>()
        override fun onCreate() = true
        override fun getType(uri: Uri) = "video/mp4"
        override fun openAssetFile(uri: Uri, mode: String, cancellationSignal: CancellationSignal?): AssetFileDescriptor =
            open(uri, cancellationSignal)
        override fun openTypedAssetFile(uri: Uri, mimeTypeFilter: String, opts: Bundle?, cancellationSignal: CancellationSignal?): AssetFileDescriptor =
            open(uri, cancellationSignal)
        private fun open(uri: Uri, signal: CancellationSignal?): AssetFileDescriptor {
            val path = checkNotNull(uri.path)
            val release = releases.computeIfAbsent(path) { CountDownLatch(1) }
            opened.add(path)
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while (release.count > 0 && System.nanoTime() < deadline) {
                try { release.await(20, TimeUnit.MILLISECONDS) }
                catch (_: InterruptedException) { /* Simulate a provider that cannot immediately abort. */ }
            }
            signal?.throwIfCanceled()
            if (release.count > 0) throw FileNotFoundException("fixture lookup timed out")
            return AssetFileDescriptor(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY), 0, file.length())
        }
        fun release(path: String) { releases.computeIfAbsent(path) { CountDownLatch(1) }.countDown() }
        fun releaseAll() { releases.values.forEach { it.countDown() } }
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
    }

    private fun await(label: String, predicate: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (predicate()) return
            Thread.sleep(5)
        }
        assertTrue(label, predicate())
    }
}
