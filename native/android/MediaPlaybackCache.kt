package dev.omniflow.omniflow

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheKeyFactory
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import java.io.File
import java.security.MessageDigest

/**
 * B4.0a: bounded, best-effort playback cache (NOT a permanent download store).
 *
 * Instantiated only after explicit media playback. Initial cache disk scan must
 * occur off the main thread. The singleton is process-wide: constructing a
 * second SimpleCache for the same directory would violate its single-writer rule.
 * Cache keys use SHA-256; internal Media3 redirect metadata may still contain\n * server response URLs, so cache contents remain private application data.
 */
@OptIn(UnstableApi::class)
object MediaPlaybackCache {
    const val MAX_CACHE_BYTES = 128L * 1024 * 1024
    private const val CACHE_FOLDER = "media_stream_cache_v1"
    @Volatile private var cached: SimpleCache? = null

    @Synchronized
    private fun obtainCache(context: Context): SimpleCache {
        cached?.let { return it }
        val app = context.applicationContext
        val directory = File(app.cacheDir, CACHE_FOLDER).also { it.mkdirs() }
        val instance = SimpleCache(
            directory,
            LeastRecentlyUsedCacheEvictor(MAX_CACHE_BYTES),
            StandaloneDatabaseProvider(app)
        )
        cached = instance
        return instance
    }

    /** Call on a worker thread (SimpleCache may scan disk). */
    fun mediaSourceFactory(context: Context, headers: Map<String, String> = emptyMap()): DefaultMediaSourceFactory {
        val cache = obtainCache(context)
        val upstream = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(false)
            .setDefaultRequestProperties(headers)
        val source = CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory(upstream)
            .setCacheKeyFactory(CacheKeyFactory { spec ->
                // Do not mix contents for the same URL loaded under different
                // safe source origins. Cache keys are still opaque hashes.
                anonymousKey(spec.uri.toString() + "|" + headers["Referer"].orEmpty())
            })
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        return DefaultMediaSourceFactory(context.applicationContext)
            .setDataSourceFactory(source)
    }

    /** Stable across byte-range requests; no original URL/token stored as key. */
    fun anonymousKey(url: String): String {
        val bytes = MessageDigest.getInstance("SHA-256")
            .digest(url.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }
}
