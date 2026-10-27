package dev.omniflow.omniflow

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download

/**
 * S08M B1: sanitized read-only system task DTO, from existing Media3 Download
 * objects only. DownloadTaskProjection / MediaOfflineDownloads remain the
 * producers (active manager first, persisted DownloadIndex thereafter).
 *
 * Call on explicit media/task-center entry, never from Router/Home cold start.
 * This class owns no cache, listener, database, DownloadService or scheduler.
 */
@OptIn(UnstableApi::class)
internal object MediaTaskProjection {
    const val SCHEMA = "omniflow.media.task.v1"
    private val safeMediaId = Regex("[a-f0-9]{64}")

    enum class State(val wire: String) {
        QUEUED("queued"),
        ACTIVE("active"),
        PAUSED("paused"),
        COMPLETE("complete"),
        FAILED("failed"),
        TRANSITIONING("transitioning")
    }

    data class Task(
        val stableId: String,
        val sourceRef: String,
        val state: State,
        val downloadedBytes: Long,
        val totalBytes: Long?,
        val progressPercent: Double?,
        val stopReasonCode: Int?,
        val failureCode: String?,
        val allowedActions: List<String>
    ) {
        /** No request.uri, signed query, Cookie, UA, Referer or DownloadIndex. */
        fun toWire(): Map<String, Any?> = mapOf(
            "schema" to SCHEMA,
            "type" to "media_download",
            "stableId" to stableId,
            "state" to state.wire,
            "source" to mapOf("module" to "media", "nativeId" to sourceRef),
            "progress" to mapOf(
                "bytesDownloaded" to downloadedBytes,
                "totalBytes" to totalBytes,
                "percent" to progressPercent
            ),
            "stopReasonCode" to stopReasonCode,
            "failureCode" to failureCode,
            "allowedActions" to allowedActions
        )
    }

    /** Pure classifier, also usable in source-level tests without a real service. */
    fun fromState(
        media3RequestId: String,
        state: Int,
        downloadedBytes: Long,
        contentLength: Long,
        percentDownloaded: Float,
        stopReason: Int = 0,
        failureReason: Int = 0
    ): Task {
        require(safeMediaId.matches(media3RequestId)) { "Non-OmniFlow download identity" }
        require(downloadedBytes >= 0L && contentLength >= -1L) { "Corrupt Media3 progress" }
        val normalized = when (state) {
            Download.STATE_QUEUED -> State.QUEUED
            Download.STATE_DOWNLOADING -> State.ACTIVE
            Download.STATE_STOPPED -> State.PAUSED
            Download.STATE_COMPLETED -> State.COMPLETE
            Download.STATE_FAILED -> State.FAILED
            Download.STATE_REMOVING, Download.STATE_RESTARTING -> State.TRANSITIONING
            else -> throw IllegalArgumentException("Unsupported Media3 state")
        }
        val actions = when (normalized) {
            State.QUEUED, State.ACTIVE -> listOf("pause")
            State.PAUSED -> listOf("resume")
            State.FAILED -> listOf("retry")
            State.COMPLETE, State.TRANSITIONING -> emptyList()
        }
        return Task(
            stableId = "media3:$media3RequestId",
            sourceRef = media3RequestId,
            state = normalized,
            downloadedBytes = downloadedBytes,
            totalBytes = contentLength.takeIf { it > 0L },
            // Do not invent 100% from bytes/complete or player buffering.
            progressPercent = percentDownloaded
                .takeIf { it.isFinite() && it in 0f..100f }?.toDouble(),
            stopReasonCode = stopReason.takeIf { normalized == State.PAUSED && it != 0 },
            failureCode = if (normalized == State.FAILED)
                "media3_failure_" + failureReason.coerceAtLeast(0) else null,
            allowedActions = actions
        )
    }

    fun fromDownload(download: Download): Task = fromState(
        media3RequestId = download.request.id,
        state = download.state,
        downloadedBytes = download.bytesDownloaded,
        contentLength = download.contentLength,
        percentDownloaded = download.percentDownloaded,
        stopReason = download.stopReason,
        failureReason = download.failureReason
    )

    /** Preserve the producer's active-first precedence; never persist this projection. */
    fun fromDownloads(downloads: List<Download>): List<Task> =
        downloads.map(::fromDownload)
}
