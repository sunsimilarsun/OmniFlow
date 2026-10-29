package dev.omniflow.omniflow

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import org.json.JSONObject
import dev.omniflow.omniflow.MediaCapabilityProtocolV1.Code
import dev.omniflow.omniflow.MediaCapabilityProtocolV1.Outcome
import dev.omniflow.omniflow.MediaCapabilityProtocolV1.Request
import dev.omniflow.omniflow.MediaCapabilityProtocolV1.Receipt
import dev.omniflow.omniflow.MediaCapabilityProtocolV1.Capability
import java.util.PriorityQueue
import java.util.concurrent.Executors

/**
 * Media-owned adapter for the signed Core MediaCapabilityPort ABI.
 * The provider is created only after an explicit capability call. All Media3
 * DownloadManager entry points run on the main looper; index/cache scans and
 * durable idempotency journal commits run on the Media worker.
 */
@OptIn(UnstableApi::class)
class MediaCapabilityPortAdapter : MediaCapabilityPort {
    private companion object {
        val main = Handler(Looper.getMainLooper())
        val io = Executors.newSingleThreadExecutor { task ->
            Thread(task, "omniflow-media-capabilities").apply { isDaemon = true }
        }
    }

    override fun execute(
        context: Context,
        request: Request,
        callback: (Receipt) -> Unit
    ) {
        val invalid = MediaCapabilityProtocolV1.validateRequest(request)
        if (invalid != null) {
            callback(reply(request, invalid, Outcome.REJECTED))
            return
        }
        val app = context.applicationContext
        if (request.idempotencyKey == null) {
            when (request.capabilityId) {
                Capability.DOWNLOAD -> status(app, request, callback)
                Capability.SAVED_CANDIDATES -> savedCandidates(app, request, callback)
                else -> callback(reply(request, Code.INVALID_ARGUMENTS, Outcome.REJECTED))
            }
            return
        }
        io.execute {
            val replay = try {
                MediaCapabilityMutationLedger.begin(app, request)
            } catch (_: Exception) {
                reply(request, Code.STATUS_UNKNOWN, Outcome.UNKNOWN)
            }
            if (replay != null) {
                callback(replay)
            } else {
                when (request.capabilityId) {
                    Capability.PLAY -> play(app, request, callback)
                    Capability.DOWNLOAD -> changeDownload(app, request, callback)
                    Capability.LIBRARY -> library(app, request, callback)
                    else -> complete(app, request,
                        reply(request, Code.UNKNOWN_CAPABILITY, Outcome.REJECTED), callback)
                }
            }
        }
    }

    private fun reply(
        request: Request,
        code: String,
        outcome: Outcome,
        data: Map<String, Any?> = emptyMap()
    ) = Receipt(request.requestId, request.capabilityId,
        request.idempotencyKey, code, outcome, data = data)

    /** Once an effect may have occurred, inability to journal the receipt is UNKNOWN. */
    private fun complete(
        app: Context, request: Request,
        receipt: Receipt,
        callback: (Receipt) -> Unit
    ) {
        io.execute {
            val recorded = try {
                MediaCapabilityProtocolV1.validReceiptData(request.capabilityId, receipt.data) &&
                    MediaCapabilityMutationLedger.complete(app, request, receipt)
            } catch (_: Exception) { false }
            callback(if (recorded) receipt else reply(request, Code.STATUS_UNKNOWN, Outcome.UNKNOWN))
        }
    }

    private fun launchPlayer(
        app: Context, request: Request,
        url: String, kind: String, strictOffline: Boolean,
        callback: (Receipt) -> Unit
    ) {
        main.post {
            val safe = MediaSourcePolicy.safeHttpUrl(url)
            if (safe == null) {
                complete(app, request, reply(request, Code.INVALID_URL, Outcome.REJECTED), callback)
                return@post
            }
            val args = request.arguments
            val headers = MediaSourcePolicy.safeHeaders(safe, mapOf(
                "Referer" to (args["refererOrigin"] as? String).orEmpty(),
                "User-Agent" to (args["userAgent"] as? String).orEmpty()
            ))
            val intent = Intent(app, MediaPlayerActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra(MediaPlayerActivity.EXTRA_URL, safe)
                putExtra(MediaPlayerActivity.EXTRA_KIND, kind)
                putExtra(MediaPlayerActivity.EXTRA_TITLE, (args["title"] as? String).orEmpty())
                putExtra(MediaPlayerActivity.EXTRA_REFERER, headers["Referer"])
                putExtra(MediaPlayerActivity.EXTRA_USER_AGENT, headers["User-Agent"])
                if (strictOffline) {
                    putExtra(MediaPlayerActivity.EXTRA_USE_OFFLINE, true)
                    putExtra(MediaPlayerActivity.EXTRA_CACHE_ONLY, true)
                }
                (args["playlistToken"] as? String)?.let {
                    putExtra(MediaPlayerActivity.EXTRA_PLAYLIST_TOKEN, it)
                }
            }
            val receipt = try {
                app.startActivity(intent)
                reply(request, Code.ACCEPTED, Outcome.ACCEPTED,
                    mapOf("state" to "opening"))
            } catch (_: ActivityNotFoundException) {
                reply(request, Code.ACTIVITY_UNAVAILABLE, Outcome.REJECTED)
            } catch (_: SecurityException) {
                reply(request, Code.PERMISSION_DENIED, Outcome.REJECTED)
            } catch (_: Exception) {
                reply(request, Code.STATUS_UNKNOWN, Outcome.UNKNOWN)
            }
            complete(app, request, receipt, callback)
        }
    }

    private fun play(
        app: Context, request: Request,
        callback: (Receipt) -> Unit
    ) {
        val args = request.arguments
        val url = args["url"] as? String
        if (url != null) {
            val kind = (args["kind"] as? String)?.takeUnless { it == "UNKNOWN" }
                ?: MediaSourcePolicy.detectKind(url) ?: "VIDEO"
            launchPlayer(app, request, url, kind, false, callback)
            return
        }
        val id = args["offlineTaskId"] as String
        source(app, request, callback) { captured ->
            io.execute {
                val found = try { findDownload(captured, id) } catch (_: Exception) {
                    complete(app, request, reply(request, Code.STATUS_UNKNOWN,
                        Outcome.UNKNOWN), callback)
                    return@execute
                }
                val result = when {
                    found == null -> Code.TASK_NOT_FOUND
                    found.state != Download.STATE_COMPLETED -> Code.SESSION_ERROR
                    else -> try {
                        if (MediaOfflineDownloads.completedCacheEvidence(app, found) ==
                            MediaCompletedCachePolicy.Evidence.MISSING) Code.SESSION_ERROR
                        else null
                    } catch (_: Exception) { Code.STATUS_UNKNOWN }
                }
                if (result != null) {
                    complete(app, request, reply(request, result,
                        if (result == Code.STATUS_UNKNOWN) Outcome.UNKNOWN else Outcome.REJECTED), callback)
                } else if (found != null) {
                    val original = found.request.uri.toString()
                    val kind = found.request.data.toString(Charsets.UTF_8).takeIf { it in
                        setOf("HLS", "DASH", "VIDEO", "AUDIO") }
                        ?: MediaSourcePolicy.detectKind(original) ?: "VIDEO"
                    launchPlayer(app, request, original, kind, true, callback)
                }
            }
        }
    }

    private fun library(
        app: Context, request: Request,
        callback: (Receipt) -> Unit
    ) {
        main.post {
            val outcome = try {
                app.startActivity(Intent(app, MediaDownloadsActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                reply(request, Code.OK, Outcome.COMPLETED, mapOf("opened" to true))
            } catch (_: ActivityNotFoundException) {
                reply(request, Code.ACTIVITY_UNAVAILABLE, Outcome.REJECTED)
            } catch (_: SecurityException) {
                reply(request, Code.PERMISSION_DENIED, Outcome.REJECTED)
            } catch (_: Exception) {
                reply(request, Code.STATUS_UNKNOWN, Outcome.UNKNOWN)
            }
            complete(app, request, outcome, callback)
        }
    }

    private fun source(
        app: Context, request: Request,
        callback: (Receipt) -> Unit,
        onReady: (MediaOfflineDownloads.ListSource) -> Unit
    ) {
        main.post {
            try { onReady(MediaOfflineDownloads.listSource(app)) }
            catch (_: Exception) {
                val error = reply(request, Code.STATUS_UNKNOWN, Outcome.UNKNOWN)
                if (request.idempotencyKey == null) callback(error)
                else complete(app, request, error, callback)
            }
        }
    }

    private fun findDownload(source: MediaOfflineDownloads.ListSource, taskId: String): Download? =
        source.activeDownloads.firstOrNull { it.request.id == taskId }
            ?: source.index.getDownload(taskId)

    private fun changeDownload(
        app: Context, request: Request,
        callback: (Receipt) -> Unit
    ) {
        val action = request.arguments["action"] as String
        val taskId = (request.arguments["taskId"] as? String)
        val url = request.arguments["url"] as? String
        val id = taskId ?: MediaOfflineDownloads.stableId(url.orEmpty())
        source(app, request, callback) { captured ->
            io.execute {
                val found = try { findDownload(captured, id) } catch (_: Exception) {
                    complete(app, request, reply(request, Code.STATUS_UNKNOWN, Outcome.UNKNOWN), callback)
                    return@execute
                }
                if (action == "start" && found != null) {
                    val result = when (found.state) {
                        Download.STATE_COMPLETED -> {
                            val details = taskData(app, found)
                            if (details["cacheEvidence"] == "partial")
                                reply(request, Code.SESSION_ERROR, Outcome.REJECTED)
                            else reply(request, Code.ALREADY_COMPLETE, Outcome.COMPLETED, details)
                        }
                        Download.STATE_DOWNLOADING, Download.STATE_QUEUED -> reply(request,
                            Code.ALREADY_IN_PROGRESS, Outcome.ACCEPTED, taskData(app, found))
                        else -> reply(request, Code.BUSY, Outcome.REJECTED)
                    }
                    complete(app, request, result, callback)
                } else if (action != "start" && found == null) {
                    complete(app, request, reply(request, Code.TASK_NOT_FOUND, Outcome.REJECTED), callback)
                } else {
                    main.post {
                        val result = try {
                            if (action == "start") {
                                if (Build.VERSION.SDK_INT >= 33 &&
                                    app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                                    PackageManager.PERMISSION_GRANTED) {
                                    reply(request, Code.PERMISSION_DENIED, Outcome.REJECTED)
                                } else {
                                    val kind = (request.arguments["kind"] as? String)
                                        ?.takeUnless { it == "UNKNOWN" }
                                        ?: MediaSourcePolicy.detectKind(url.orEmpty()) ?: "VIDEO"
                                    val headers = MediaSourcePolicy.safeHeaders(url.orEmpty(), mapOf(
                                        "Referer" to (request.arguments["refererOrigin"] as? String).orEmpty(),
                                        "User-Agent" to (request.arguments["userAgent"] as? String).orEmpty()
                                    ))
                                    when (MediaOfflineDownloads.enqueue(app, url.orEmpty(), kind, headers)) {
                                        MediaOfflineDownloads.AddResult.STARTED -> reply(request,
                                            Code.ACCEPTED, Outcome.ACCEPTED,
                                            mapOf("taskId" to id, "taskState" to "queued"))
                                        MediaOfflineDownloads.AddResult.ALREADY_COMPLETE -> reply(request,
                                            Code.ALREADY_COMPLETE, Outcome.COMPLETED,
                                            mapOf("taskId" to id, "taskState" to "completed",
                                                "cacheEvidence" to "unknown"))
                                        MediaOfflineDownloads.AddResult.ALREADY_DOWNLOADING -> reply(request,
                                            Code.ALREADY_IN_PROGRESS, Outcome.ACCEPTED,
                                            mapOf("taskId" to id, "taskState" to "running"))
                                        MediaOfflineDownloads.AddResult.THROTTLED -> reply(request,
                                            Code.THROTTLED, Outcome.REJECTED)
                                        else -> reply(request, Code.BUSY, Outcome.REJECTED)
                                    }
                                }
                            } else {
                                val existing = found!!
                                when (action) {
                                    "pause" -> if (existing.state == Download.STATE_DOWNLOADING ||
                                        existing.state == Download.STATE_QUEUED) {
                                        MediaOfflineDownloads.pause(app, id)
                                        reply(request, Code.ACCEPTED, Outcome.ACCEPTED,
                                            mapOf("taskId" to id, "taskState" to "paused"))
                                    } else reply(request, Code.BUSY, Outcome.REJECTED)
                                    "resume" -> if (existing.state == Download.STATE_STOPPED) {
                                        MediaOfflineDownloads.resume(app, id)
                                        reply(request, Code.ACCEPTED, Outcome.ACCEPTED,
                                            mapOf("taskId" to id, "taskState" to "queued"))
                                    } else reply(request, Code.BUSY, Outcome.REJECTED)
                                    "retry" -> if (existing.state == Download.STATE_FAILED) {
                                        MediaOfflineDownloads.retry(app, existing.request)
                                        reply(request, Code.ACCEPTED, Outcome.ACCEPTED,
                                            mapOf("taskId" to id, "taskState" to "queued"))
                                    } else reply(request, Code.BUSY, Outcome.REJECTED)
                                    "cancel" -> when (existing.state) {
                                        Download.STATE_COMPLETED -> reply(request,
                                            Code.USER_CONFIRMATION_REQUIRED, Outcome.REJECTED)
                                        Download.STATE_REMOVING -> reply(request,
                                            Code.BUSY, Outcome.REJECTED)
                                        else -> {
                                            MediaOfflineDownloads.remove(app, id)
                                            reply(request, Code.ACCEPTED, Outcome.ACCEPTED,
                                                mapOf("taskId" to id, "taskState" to "unknown"))
                                        }
                                    }
                                    else -> reply(request, Code.INVALID_ARGUMENTS, Outcome.REJECTED)
                                }
                            }
                        } catch (_: Exception) {
                            val code = if (runCatching { MediaOfflineDownloads.storageStopReason(app) != 0 }
                                    .getOrDefault(false))
                                Code.LOW_SPACE else Code.STATUS_UNKNOWN
                            reply(request, code, if (code == Code.STATUS_UNKNOWN)
                                Outcome.UNKNOWN else Outcome.REJECTED)
                        }
                        complete(app, request, result, callback)
                    }
                }
            }
        }
    }

    private fun taskState(download: Download): String = when (download.state) {
        Download.STATE_QUEUED -> "queued"
        Download.STATE_DOWNLOADING -> "running"
        Download.STATE_STOPPED -> "paused"
        Download.STATE_COMPLETED -> "completed"
        Download.STATE_FAILED -> "failed"
        else -> "unknown"
    }

    private fun taskData(app: Context, download: Download): Map<String, Any?> {
        val evidence = if (download.state == Download.STATE_COMPLETED) {
            try {
                when (MediaOfflineDownloads.completedCacheEvidence(app, download)) {
                    MediaCompletedCachePolicy.Evidence.VERIFIED -> "complete"
                    MediaCompletedCachePolicy.Evidence.MISSING -> "partial"
                    MediaCompletedCachePolicy.Evidence.UNKNOWN -> "unknown"
                }
            } catch (_: Exception) { "unknown" }
        } else "unknown"
        val data = linkedMapOf<String, Any?>(
            "taskId" to download.request.id,
            "taskState" to taskState(download),
            "cacheEvidence" to evidence,
            "bytesDownloaded" to download.bytesDownloaded.coerceAtLeast(0L)
        )
        if (download.contentLength >= 0L) data["bytesTotal"] = download.contentLength
        return data
    }

    private fun status(
        app: Context, request: Request,
        callback: (Receipt) -> Unit
    ) {
        source(app, request, callback) { captured ->
            io.execute {
                val found = try { findDownload(captured, request.arguments["taskId"] as String) }
                    catch (_: Exception) {
                        callback(reply(request, Code.STATUS_UNKNOWN, Outcome.UNKNOWN))
                        return@execute
                    }
                callback(if (found == null) reply(request, Code.TASK_NOT_FOUND, Outcome.REJECTED)
                else reply(request, Code.OK, Outcome.COMPLETED, taskData(app, found)))
            }
        }
    }

    private data class Match(val download: Download, val exact: Boolean)
    private data class CandidateCursor(val exact: Int, val updated: Long, val id: String) {
        fun toWire(): String = exact.toString() + ":" + updated + ":" + id
    }
    private val cursorPattern = Regex("([01]):([0-9]{1,19}):([A-Za-z0-9._:-]{1,128})")

    private fun parseCursor(raw: String): CandidateCursor? {
        val match = cursorPattern.matchEntire(raw) ?: return null
        val updated = match.groupValues[2].toLongOrNull() ?: return null
        return CandidateCursor(match.groupValues[1].toInt(), updated, match.groupValues[3])
    }

    private fun candidateKey(item: Match) = CandidateCursor(
        if (item.exact) 1 else 0, item.download.updateTimeMs, item.download.request.id
    )

    private fun compareKeys(first: CandidateCursor, second: CandidateCursor): Int {
        val exact = first.exact.compareTo(second.exact)
        if (exact != 0) return exact
        val updated = first.updated.compareTo(second.updated)
        return if (updated != 0) updated else first.id.compareTo(second.id)
    }

    private fun savedCandidates(
        app: Context, request: Request,
        callback: (Receipt) -> Unit
    ) {
        val rawCursor = request.arguments["cursor"] as? String
        val after = if (rawCursor == null) null else parseCursor(rawCursor)
        if (rawCursor != null && after == null) {
            callback(reply(request, Code.INVALID_ARGUMENTS, Outcome.REJECTED))
            return
        }
        val limit = (request.arguments["limit"] as? Number)?.toInt() ?: 20
        val url = request.arguments["url"] as String
        val kind = (request.arguments["kind"] as? String)
            ?.takeUnless { it == "UNKNOWN" } ?: MediaSourcePolicy.detectKind(url)
        source(app, request, callback) { captured ->
            io.execute {
                val result = try {
                    val comparator = Comparator<Match> { a, b ->
                        compareKeys(candidateKey(a), candidateKey(b))
                    }
                    val best = PriorityQueue(comparator)
                    val target = limit + 1
                    val seen = HashSet<String>()
                    fun add(item: Download) {
                        val id = item.request.id
                        if (!seen.add(id)) return
                        val savedUrl = item.request.uri.toString()
                        val exact = savedUrl == url
                        if (!exact) {
                            if (item.state != Download.STATE_COMPLETED || kind == null ||
                                !MediaSavedCandidateMatch.sameLocationDifferentQuery(url, savedUrl)) return
                            val savedKind = item.request.data.toString(Charsets.UTF_8)
                                .ifBlank { MediaSourcePolicy.detectKind(savedUrl).orEmpty() }
                            if (!kind.equals(savedKind, ignoreCase = true)) return
                        }
                        val match = Match(item, exact)
                        if (after != null && compareKeys(candidateKey(match), after) >= 0) return
                        if (best.size < target) best.add(match)
                        else if (comparator.compare(match, best.peek()) > 0) {
                            best.poll()
                            best.add(match)
                        }
                    }
                    captured.activeDownloads.forEach(::add)
                    captured.index.getDownloads().use { cursor ->
                        while (cursor.moveToNext()) add(cursor.download)
                    }
                    val sorted = best.toList().sortedWith(comparator.reversed())
                    val page = sorted.take(limit)
                    val more = sorted.size > page.size
                    val matches = page.map { item ->
                        mapOf<String, Any?>(
                            "taskId" to item.download.request.id,
                            "matchType" to if (item.exact) "exact" else "possible",
                            "taskState" to taskState(item.download),
                            "cacheEvidence" to taskData(app, item.download)["cacheEvidence"]
                        )
                    }
                    val data = linkedMapOf<String, Any?>("matches" to matches, "hasMore" to more)
                    if (more) data["nextCursor"] = candidateKey(page.last()).toWire()
                    reply(request, Code.OK, Outcome.COMPLETED, data)
                } catch (_: Exception) {
                    reply(request, Code.STATUS_UNKNOWN, Outcome.UNKNOWN)
                }
                callback(result)
            }
        }
    }
}

/**
 * Write-ahead, fail-closed idempotency journal. An UNKNOWN tombstone is durably
 * committed BEFORE dispatch, so a crash never causes a replayed side effect.
 * This is separate from Media3's authoritative DownloadIndex.
 */
internal object MediaCapabilityMutationLedger {
    private const val PREFS = "omniflow_media_capability_idempotency_v1"
    private const val MAX_ENTRIES = 4096

    private fun answer(request: Request, code: String,
        outcome: Outcome, data: Map<String, Any?> = emptyMap()) =
        Receipt(request.requestId, request.capabilityId, request.idempotencyKey,
            code, outcome, data = data)

    private fun encoded(request: Request,
        receipt: Receipt): String = JSONObject()
        .put("fingerprint", MediaCapabilityProtocolV1.fingerprint(request))
        .put("code", receipt.code)
        .put("outcome", receipt.outcome.wire)
        .put("data", JSONObject(receipt.data))
        .toString()

    @Synchronized fun begin(context: Context,
        request: Request): Receipt? {
        val key = requireNotNull(request.idempotencyKey)
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val saved = prefs.getString(key, null)
        if (saved != null) {
            val obj = runCatching { JSONObject(saved) }.getOrNull()
                ?: return answer(request, Code.STATUS_UNKNOWN, Outcome.UNKNOWN)
            if (obj.optString("fingerprint") != MediaCapabilityProtocolV1.fingerprint(request))
                return answer(request, Code.IDEMPOTENCY_CONFLICT, Outcome.REJECTED)
            val outcome = Outcome.values().firstOrNull {
                it.wire == obj.optString("outcome")
            } ?: Outcome.UNKNOWN
            val code = obj.optString("code").ifBlank { Code.STATUS_UNKNOWN }
            val rawData = obj.optJSONObject("data")
            val data = linkedMapOf<String, Any?>()
            if (rawData != null) {
                val keys = rawData.keys()
                while (keys.hasNext()) {
                    val name = keys.next()
                    data[name] = rawData.opt(name)
                }
            }
            if ((outcome == Outcome.ACCEPTED || outcome == Outcome.COMPLETED) &&
                !MediaCapabilityProtocolV1.validReceiptData(request.capabilityId, data)) {
                return answer(request, Code.STATUS_UNKNOWN, Outcome.UNKNOWN)
            }
            return answer(request, code, outcome,
                if (outcome == Outcome.ACCEPTED || outcome == Outcome.COMPLETED) data
                else emptyMap())
        }
        if (prefs.all.size >= MAX_ENTRIES)
            return answer(request, Code.THROTTLED, Outcome.REJECTED)
        val pending = answer(request, Code.STATUS_UNKNOWN, Outcome.UNKNOWN)
        if (!prefs.edit().putString(key, encoded(request, pending)).commit())
            return answer(request, Code.EXECUTION_FAILED, Outcome.REJECTED)
        return null
    }

    @Synchronized fun complete(context: Context,
        request: Request,
        receipt: Receipt): Boolean {
        val key = requireNotNull(request.idempotencyKey)
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val original = prefs.getString(key, null) ?: return false
        val data = runCatching { JSONObject(original) }.getOrNull() ?: return false
        if (data.optString("fingerprint") != MediaCapabilityProtocolV1.fingerprint(request)) return false
        return prefs.edit().putString(key, encoded(request, receipt)).commit()
    }
}
