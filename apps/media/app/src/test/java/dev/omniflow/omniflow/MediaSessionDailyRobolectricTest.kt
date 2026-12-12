package dev.omniflow.omniflow

import android.content.Context
import android.content.pm.ProviderInfo
import android.os.Bundle
import android.os.Looper
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionResult
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.ContentMetadataMutations
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.SQLiteMode
import org.robolectric.shadows.ShadowContentResolver
import java.util.concurrent.TimeUnit
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger

/** Actual service/controller commands; queue edits must not reselect the player. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class MediaSessionDailyRobolectricTest {
    @Test fun editingMixedQueuePreservesPausedSelectionAndPreparation() = withSession { service, client, provider ->
        val app: Context = RuntimeEnvironment.getApplication()
        val current = local("first.wav", "AUDIO")
        val second = local("second.wav", "AUDIO")
        val video = local("movie.mp4", "VIDEO")
        val selected = client.select(current, false, false, speed = 1.5f, wantsPlay = false)
        await("selected") { selected.isDone }
        assertEquals(SessionResult.RESULT_SUCCESS, selected.get().resultCode)
        assertTrue(provider.entered.await(5, TimeUnit.SECONDS))
        val before = checkNotNull(MediaPlaybackRuntime.currentState())
        val token = checkNotNull(MediaPlaylistStore.publishItems(app, second, listOf(video, current)))
        val result = client.updateQueue(token, current.id)
        await("updated") { result.isDone }
        assertEquals(SessionResult.RESULT_SUCCESS, result.get().resultCode)
        val after = checkNotNull(MediaPlaybackRuntime.currentState())
        assertEquals(before.generation, after.generation)
        assertEquals(current.id, after.item?.id)
        assertEquals(2, after.ui.queueCount)
        assertEquals(1, after.ui.queuePosition)
        assertEquals(1.5f, after.ui.speed, .001f)
        assertTrue(after.ui.preparing)
        assertFalse(after.ui.wantsPlay)
        assertEquals(token, after.playlistToken)
        @Suppress("UNCHECKED_CAST")
        val stored = field(service, "playlist") as List<MediaPlaylistStore.Item>
        assertEquals(listOf(second.id, video.id, current.id), stored.map { it.id })
    }

    @Test fun queueEditCannotRemoveCurrentItemOrAcceptAnotherSelection() = withSession { _, client, _ ->
        val app: Context = RuntimeEnvironment.getApplication()
        val current = local("first.wav", "AUDIO")
        val second = local("second.wav", "AUDIO")
        val selected = client.select(current, false, false, wantsPlay = false)
        await("selected") { selected.isDone }
        val token = checkNotNull(MediaPlaylistStore.publishItems(app, second, listOf(second)))
        val missingCurrent = client.updateQueue(token, current.id)
        await("rejected missing current") { missingCurrent.isDone }
        assertNotEquals(SessionResult.RESULT_SUCCESS, missingCurrent.get().resultCode)
        val wrongSelection = client.updateQueue(token, second.id)
        await("rejected stale selection") { wrongSelection.isDone }
        assertNotEquals(SessionResult.RESULT_SUCCESS, wrongSelection.get().resultCode)
        assertEquals(current.id, client.selection?.id)
    }

    @Test fun expiredQueueTokenDoesNotReplaceLiveQueue() = withSession { _, client, _ ->
        val current = local("first.wav", "AUDIO")
        val selected = client.select(current, false, false, wantsPlay = false)
        await("selected") { selected.isDone }
        val result = client.updateQueue("00000000000000000000000000000000", current.id)
        await("invalid token rejected") { result.isDone }
        assertNotEquals(SessionResult.RESULT_SUCCESS, result.get().resultCode)
        assertEquals(current.id, client.selection?.id)
        assertNull(MediaPlaybackRuntime.currentPlaylistToken())
    }

    @Test fun delayedEditBasedOnOldQueueCannotOverwriteNewQueue() = withSession { _, client, _ ->
        val app: Context = RuntimeEnvironment.getApplication()
        val current = local("first.wav", "AUDIO")
        val other = local("second.wav", "AUDIO")
        val selected = client.select(current, false, false, wantsPlay = false)
        await("selected") { selected.isDone }
        val first = checkNotNull(MediaPlaylistStore.publishItems(app, current, listOf(other)))
        val accepted = client.updateQueue(first, current.id, null)
        await("first edit") { accepted.isDone }
        assertEquals(SessionResult.RESULT_SUCCESS, accepted.get().resultCode)
        val late = checkNotNull(MediaPlaylistStore.publishItems(app, current, emptyList()))
        val rejected = client.updateQueue(late, current.id, null)
        await("stale queue edit") { rejected.isDone }
        assertNotEquals(SessionResult.RESULT_SUCCESS, rejected.get().resultCode)
        assertEquals(first, MediaPlaybackRuntime.currentPlaylistToken())
        assertEquals(listOf(current.id, other.id), MediaPlaybackRuntime.currentPlaylist().map { it.id })
    }

    @Test fun onlineRecoveryCannotSilentlyOverrideStrictOfflineOrLocalFile() = withSession { _, client, _ ->
        val remote = checkNotNull(MediaPlaylistStore.item("https://example.org/video.mp4", "VIDEO", "video", emptyMap()))
        val strict = client.select(remote, true, true, freshNetwork = true)
        await("conflicting modes rejected") { strict.isDone }
        assertNotEquals(SessionResult.RESULT_SUCCESS, strict.get().resultCode)
        assertNull(client.selection)
        val local = client.select(local("first.wav", "AUDIO"), false, false, freshNetwork = true)
        await("local bypass rejected") { local.isDone }
        assertNotEquals(SessionResult.RESULT_SUCCESS, local.get().resultCode)
        assertNull(client.selection)
    }

    @Test fun explicitOnlineRecoveryReadsNetworkAndPreservesUntrustedSavedBytes() = withSession { _, client, _ ->
        val app: Context = RuntimeEnvironment.getApplication()
        var initialized = false
        MediaOfflineDownloads.initialize(app) { check(it.isSuccess); initialized = true }
        await("cache initialized") { initialized }
        WaveServer().use { server ->
            val url = "http://127.0.0.1:${server.port}/sample.wav"
            val item = checkNotNull(MediaPlaylistStore.item(url, "AUDIO", "sample", emptyMap()))
            val cache = MediaOfflineDownloads::class.java.getDeclaredMethod("getCache", Context::class.java)
                .apply { isAccessible = true }.invoke(MediaOfflineDownloads, app) as Cache
            val key = MediaResourceIdentity.key(item.id, url)
            val hole = cache.startReadWrite(key, 0, 32)
            val file = cache.startFile(key, 0, 32).apply { writeBytes(ByteArray(32) { 7 }) }
            cache.commitFile(file, 32)
            cache.releaseHoleSpan(hole)
            cache.applyContentMetadataMutations(key, ContentMetadataMutations().set("custom_media_etag", "\"old-version\""))
            val before = cache.cacheSpace
            val receipt = client.select(item, false, false, wantsPlay = false, freshNetwork = true)
            await("fresh online selected") { receipt.isDone }
            assertEquals(SessionResult.RESULT_SUCCESS, receipt.get().resultCode)
            await("actual HTTP read") { server.requests.get() > 0 }
            assertTrue(client.freshNetwork)
            assertFalse(client.strictOffline)
            assertTrue(client.snapshot().cacheLabel.contains("不读取或写入旧缓存"))
            assertEquals(before, cache.cacheSpace)
            assertEquals("\"old-version\"", cache.getContentMetadata(key).get("custom_media_etag", ""))
            assertEquals(32L, cache.getCachedBytes(key, 0, 32))
            client.stopSession().also { done -> await("stopped") { done.isDone } }
        }
    }

    private class WaveServer : AutoCloseable {
        private val socket = ServerSocket(0)
        val port: Int = socket.localPort
        val requests = AtomicInteger()
        private val worker = Thread {
            val samples = ByteArray(16_000)
            val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
                .put("RIFF".toByteArray()).putInt(36 + samples.size).put("WAVEfmt ".toByteArray())
                .putInt(16).putShort(1).putShort(1).putInt(8_000).putInt(16_000)
                .putShort(2).putShort(16).put("data".toByteArray()).putInt(samples.size).array()
            val body = header + samples
            while (!socket.isClosed) runCatching {
                socket.accept().use { peer ->
                    peer.soTimeout = 5000
                    val reader = peer.getInputStream().bufferedReader()
                    while (reader.readLine()?.takeIf { it.isNotEmpty() } != null) { }
                    requests.incrementAndGet()
                    peer.getOutputStream().apply {
                        write("HTTP/1.1 200 OK\r\nContent-Type: audio/wav\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
                        write(body); flush()
                    }
                }
            }
        }.apply { isDaemon = true; start() }
        override fun close() { socket.close(); worker.join(2000) }
    }

    private fun withSession(check: (MediaPlaybackService, PlaybackSessionClient,
                                   MediaPlaybackTransportRobolectricTest.SlowProvider) -> Unit) {
        val app: Context = RuntimeEnvironment.getApplication()
        val provider = MediaPlaybackTransportRobolectricTest.SlowProvider()
        provider.attachInfo(app, ProviderInfo().apply { authority = "daily.test" })
        ShadowContentResolver.registerProviderInternal("daily.test", provider)
        val serviceController = Robolectric.buildService(MediaPlaybackService::class.java).create()
        val service = serviceController.get()
        val session = field(service, "mediaSession") as MediaSession
        val future = MediaController.Builder(app, session.token).buildAsync()
        var client: PlaybackSessionClient? = null
        try {
            await("controller connected") { future.isDone }
            client = PlaybackSessionClient::class.java.getDeclaredConstructor(MediaController::class.java)
                .apply { isAccessible = true }.newInstance(future.get())
            check(service, client, provider)
        } finally {
            provider.release.countDown()
            client?.close()
            if (client == null) MediaController.releaseFuture(future)
            serviceController.destroy()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun local(name: String, kind: String) = checkNotNull(
        MediaPlaylistStore.item("content://daily.test/$name", kind, name, emptyMap()))
    private fun field(service: MediaPlaybackService, name: String): Any? =
        MediaPlaybackService::class.java.getDeclaredField(name).apply { isAccessible = true }.get(service)
    private fun await(label: String, predicate: () -> Boolean) {
        val deadline = System.nanoTime() + 5_000_000_000L
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (predicate()) return
            Thread.sleep(5)
        }
        assertTrue(label, predicate())
    }
}
