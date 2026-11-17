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
    fun request(request: MediaTrialPlaybackContract.Request): MediaBrowserSessions.Request {
        val resources = request.pageResources.map { MediaBrowserSessions.PageResource(it.id, it.candidates.map(::candidate)) }
        val selected = resources.singleOrNull { it.id == request.selectedResourceId }?.candidates
            ?: request.candidates.map(::candidate)
        return MediaBrowserSessions.Request(selected, request.operation == "save", request.requestId,
            resources, request.selectedResourceId)
    }

    fun candidate(candidate: MediaTrialPlaybackContract.Candidate): MediaBrowserSessions.Candidate {
        val headers = candidate.requestContext?.headers.orEmpty().toMap()
        val id = MediaAutoCache.identity(candidate.uri, headers)
        val mime = MediaTrialContentType.mimeType(candidate.uri, candidate.mimeType)
        val kind = MediaTrialContentType.kind(candidate.uri, candidate.mimeType)
        val item = MediaPlaylistStore.Item(id, candidate.uri, kind, candidate.title.orEmpty(), "", "")
        return MediaBrowserSessions.Candidate(item, headers) { app ->
            val transport = MediaTrialHttp(candidate.requestContext?.resourceOrigin
                ?: requireNotNull(MediaTrialHttp.origin(candidate.uri)), headers)
            var reference: java.io.Closeable? = null
            try {
                // Every loader belonging to this prepared player keeps one cache generation,
                // including sources created after a fresh complete-download generation starts.
                // Preparation finishes before the owner acquires its own playback reference.
                // Hold these bytes even while the prepared source waits for the main thread.
                val preparedReference = MediaOfflineDownloads.acquirePlaybackReference(id)
                reference = preparedReference
                val namespace = MediaOfflineDownloads.playbackCacheNamespace(app, id)
                val factory = DefaultMediaSourceFactory(DataSource.Factory {
                    MediaTrialCacheDataSource(app, candidate, transport.factory(), namespace)
                }).setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(0))
                val saved = MediaOfflineDownloads.task(app, id)
                val media = (saved?.request?.toMediaItem() ?: mediaItem(candidate)).buildUpon()
                    .setMediaId(id).apply { mime?.let(::setMimeType) }.build()
                MediaBrowserSessions.Prepared(factory, media) {
                    try { transport.close() } finally { preparedReference.close() }
                }
            } catch (error: Exception) {
                try { transport.close() } finally { reference?.close() }
                throw error
            }
        }
    }

    fun mediaItem(candidate: MediaTrialPlaybackContract.Candidate): MediaItem =
        MediaItem.Builder().setUri(candidate.uri).apply {
            MediaTrialContentType.mimeType(candidate.uri, candidate.mimeType)?.let(::setMimeType)
        }.build()
}
