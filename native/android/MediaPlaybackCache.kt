package dev.omniflow.omniflow

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory

/** Playback facade over Media's one shared cache; never constructs a second SimpleCache. */
@OptIn(UnstableApi::class)
object MediaPlaybackCache {
    const val MAX_CACHE_BYTES = 128L * 1024 * 1024

    /** Call on the player worker. The root URL also scopes adaptive child cache keys. */
    fun mediaSourceFactory(context: Context, headers: Map<String, String> = emptyMap(),
                           url: String = "", kind: String = ""): DefaultMediaSourceFactory =
        MediaOfflineDownloads.mediaSourceFactory(context, false, url, headers, kind)

    fun anonymousKey(url: String): String = MediaResourceIdentity.sha256(url)
}
