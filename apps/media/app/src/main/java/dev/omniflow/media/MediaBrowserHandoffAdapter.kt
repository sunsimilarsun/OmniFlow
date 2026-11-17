package dev.omniflow.media

import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import dev.omniflow.omniflow.MediaAutoCache
import dev.omniflow.omniflow.MediaBrowserSessions
import dev.omniflow.omniflow.MediaOfflineDownloads
import dev.omniflow.omniflow.MediaPlaylistStore

/** Validated V2 sources enter the same player without serializing their credentials again. */
@OptIn(UnstableApi::class)
internal object MediaBrowserHandoffAdapter {
    fun request(request: MediaTrialPlaybackContract.Request) = MediaBrowserSessions.Request(
        request.candidates.map(::candidate), request.operation == "save", request.requestId,
    )

    fun candidate(candidate: MediaTrialPlaybackContract.Candidate): MediaBrowserSessions.Candidate {
        val headers = candidate.requestContext?.headers.orEmpty().toMap()
        val id = MediaAutoCache.identity(candidate.uri, headers)
        val mime = MediaTrialContentType.mimeType(candidate.uri, candidate.mimeType)
        val kind = when (mime) {
            androidx.media3.common.MimeTypes.APPLICATION_M3U8 -> "HLS"
            androidx.media3.common.MimeTypes.APPLICATION_MPD -> "DASH"
            else -> if (candidate.mimeType?.startsWith("audio/") == true) "AUDIO" else "VIDEO"
        }
        val item = MediaPlaylistStore.Item(id, candidate.uri, kind, candidate.title.orEmpty(), "", "")
        return MediaBrowserSessions.Candidate(item, headers) { app ->
            val transport = MediaTrialHttp(candidate.requestContext?.resourceOrigin
                ?: requireNotNull(MediaTrialHttp.origin(candidate.uri)), headers)
            try {
                val factory = DefaultMediaSourceFactory(DataSource.Factory {
                    MediaTrialCacheDataSource(app, candidate, transport.factory())
                }).setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(0))
                val saved = MediaOfflineDownloads.task(app, id)
                val media = (saved?.request?.toMediaItem() ?: mediaItem(candidate)).buildUpon()
                    .setMediaId(id).apply { mime?.let(::setMimeType) }.build()
                MediaBrowserSessions.Prepared(factory, media, transport::close)
            } catch (error: Exception) {
                transport.close()
                throw error
            }
        }
    }

    fun mediaItem(candidate: MediaTrialPlaybackContract.Candidate): MediaItem =
        MediaItem.Builder().setUri(candidate.uri).apply {
            MediaTrialContentType.mimeType(candidate.uri, candidate.mimeType)?.let(::setMimeType)
        }.build()
}
