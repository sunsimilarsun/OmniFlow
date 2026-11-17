package dev.omniflow.omniflow

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.AtomicFile
import androidx.media3.exoplayer.offline.Download
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** User-started complete caching. Playback lifetime does not own or cancel these records. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal object MediaAutoCache {
    data class Snapshot(val state: String, val message: String, val percent: Float? = null,
                        val bytes: Long = 0, val canPause: Boolean = false, val paused: Boolean = false)
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "MediaAutoCache").apply { isDaemon = true } }
    private val preparing = mutableSetOf<String>()
    private val failures = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val playbackFailures = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val restarting = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private var recovering = false
    fun retentionDays(context: Context): Int = context.getSharedPreferences("media_auto_cache_settings", Context.MODE_PRIVATE)
        .getInt("retentionDays", 7).takeIf { it in setOf(0, 1, 3, 7, 30) } ?: 7
    fun setRetentionDays(context: Context, days: Int) {
        require(days in setOf(0, 1, 3, 7, 30))
        val editor = context.getSharedPreferences("media_auto_cache_settings", Context.MODE_PRIVATE).edit()
        editor.putInt("retentionDays", days)
        if (!editor.commit()) throw MediaTransferException("PERSISTENCE_FAILED")
        recover(context)
    }
    private fun store(context: Context) = AtomicFile(File(context.noBackupFilesDir, "media_auto_cache.json"))
    @Synchronized private fun records(context: Context): JSONObject = try {
        val file = store(context); if (file.baseFile.exists()) JSONObject(file.readFully().toString(Charsets.UTF_8)) else JSONObject()
    } catch (_: Exception) { throw MediaTransferException("STORAGE_ERROR") }
    @Synchronized private fun update(context: Context, id: String, modify: (JSONObject?) -> JSONObject?) {
        val all = records(context); val changed = modify(all.optJSONObject(id))
        if (changed == null) all.remove(id) else all.put(id, changed)
        val file = store(context); val output = file.startWrite()
        try { output.write(all.toString().toByteArray(Charsets.UTF_8)); file.finishWrite(output) }
        catch (error: Exception) { file.failWrite(output); throw MediaTransferException("PERSISTENCE_FAILED") }
    }
    fun identity(url: String, headers: Map<String, String>) = MediaPrivateRequestContext.id(url, headers)
    fun start(context: Context, url: String, kind: String, headers: Map<String, String>, title: String, retry: Boolean = false): String {
        val app = context.applicationContext; val id = identity(url, headers)
        if (retry && MediaOfflineDownloads.task(app, id) == null || MediaOfflineDownloads.canRestartWithoutReuse(app, id))
            restarting.add(id)
        io.execute {
            val result = runCatching {
                MediaPrivateRequestContext.save(app, url, headers)
                update(app, id) { previous ->
                    (previous ?: JSONObject().put("kind", kind).put("title", title.take(180)).put("state", "QUEUED")
                        .put("createdAt", System.currentTimeMillis()).put("owned", false)).apply {
                        if (retry && optString("state") == "FAILED") { put("state", "QUEUED"); remove("error") }
                    }
                }
            }
            main.post {
                if (result.isFailure) { restarting.remove(id); failures[id] = code(result.exceptionOrNull()); MediaAutoSave.onDownloadChanged(app) }
                else {
                    failures.remove(id)
                    val existing = MediaOfflineDownloads.task(app, id)
                    val resumed = if ((retry || MediaOfflineDownloads.canRestartWithoutReuse(app, id)) &&
                        existing?.state in setOf(Download.STATE_FAILED, Download.STATE_STOPPED))
                        runCatching { resume(app, id) } else Result.success(Unit)
                    if (resumed.isFailure) { restarting.remove(id); failures[id] = code(resumed.exceptionOrNull()); MediaAutoSave.onDownloadChanged(app) }
                    else { schedule(app); recover(app, foreground = true) }
                }
            }
        }
        return id
    }
    fun snapshot(context: Context, id: String): Snapshot = snapshotState(context, id).let {
        if (playbackFailures.containsKey(id) && it.state != "FAILED") it.copy(message = it.message + "\n当前播放使用兼容网络流，完整缓存独立进行") else it
    }
    private fun snapshotState(context: Context, id: String): Snapshot {
        if (retrying(context, id)) {
            val waiting = runCatching { records(context).optJSONObject(id) }.getOrNull()
                ?.takeIf { it.optString("state") == "WAITING" }
            return if (waiting != null) Snapshot("WAITING",
                MediaUiErrors.describe(MediaTransferException(waiting.optString("error", "WAITING_WIFI"))), canPause = true)
                else Snapshot("PREPARING", "正在从头建立完整缓存，完成后继续保存", canPause = true)
        }
        failures[id]?.let { return Snapshot("FAILED", "完整缓存未开始：" + describe(it), canPause = true, paused = true) }
        val record = runCatching { records(context).optJSONObject(id) }.getOrNull()
            ?: return Snapshot("PREPARING", "正在安排完整缓存…")
        if (record.optString("state") == "FAILED") return Snapshot("FAILED",
            "完整缓存暂不可用：" + describe(record.optString("error", "PREPARE_FAILED")), canPause = true, paused = true)
        val download = runCatching { MediaOfflineDownloads.task(context, id) }.getOrNull()
        if (download != null) {
            val percent = download.percentDownloaded.takeIf { it >= 0 }
            val bytes = download.bytesDownloaded
            return when (download.state) {
                Download.STATE_COMPLETED -> Snapshot("COMPLETE", "完整缓存已就绪，可离线播放或保存文件", 100f, bytes)
                Download.STATE_FAILED -> Snapshot("FAILED", "缓存中断：" + describe(MediaOfflineDownloads.lastFailure(context, id) ?: "PREPARE_FAILED"), percent, bytes, true, true)
                Download.STATE_STOPPED -> if (MediaOfflineDownloads.canRestartWithoutReuse(context, id))
                    Snapshot("FAILED", "完整缓存需要从头建立，重试后继续保存", percent, bytes, true, true)
                    else Snapshot("PAUSED", "缓存已暂停：" + MediaStoragePolicy.label(download.stopReason), percent, bytes, true, true)
                else -> Snapshot("CACHING", if (download.state == Download.STATE_QUEUED) "缓存排队中，等待网络或任务名额" else "正在完整缓存（暂停播放后仍继续）", percent, bytes, true)
            }
        }
        val state = record.optString("state", "QUEUED")
        return when(state) {
            "PAUSED" -> Snapshot(state, "完整缓存已暂停", canPause = true, paused = true)
            "FAILED" -> Snapshot(state, "完整缓存暂不可用：" + describe(record.optString("error", "PREPARE_FAILED")), canPause = true, paused = true)
            "WAITING" -> Snapshot(state, MediaUiErrors.describe(MediaTransferException(record.optString("error", "WAITING_WIFI"))), canPause = true)
            else -> Snapshot("PREPARING", "正在后台准备完整缓存，播放不受影响", canPause = true)
        }
    }
    fun pause(context: Context, id: String) {
        restarting.remove(id)
        update(context, id) { it?.put("state", "PAUSED") }
        runCatching { if (MediaOfflineDownloads.task(context, id) != null) MediaOfflineDownloads.pause(context, id) }
    }
    fun resume(context: Context, id: String) {
        val task = MediaOfflineDownloads.task(context, id)
        if (MediaOfflineDownloads.canRestartWithoutReuse(context, id)) {
            update(context, id) { it?.put("state", "QUEUED")?.remove("error"); it }
            failures.remove(id)
            recover(context)
            return
        }
        if (task?.state == Download.STATE_FAILED) {
            val reason = MediaOfflineDownloads.lastFailure(context, id).orEmpty()
            if (reason.startsWith("CONTENT_") || reason.startsWith("VALIDATOR_") || reason in
                setOf("REDIRECT_CHANGED", "UNVERIFIABLE_RESUME", "AUTH_REFRESH_REQUIRED", "RANGE_UNSUPPORTED"))
                throw MediaTransferException("REFRESH_REQUIRED")
            MediaOfflineDownloads.retry(context, task.request)
        } else if (task != null) MediaOfflineDownloads.resume(context, id)
        else { update(context, id) { it?.put("state", "QUEUED")?.remove("error"); it }; recover(context) }
        if (task != null) update(context, id) { it?.apply { put("state", "ADDED"); remove("error") } }
        failures.remove(id)
    }
    fun reportPlaybackFallback(context: Context, id: String, error: Throwable) {
        playbackFailures[id] = code(error)
        android.util.Log.w("OmniFlowMediaNetwork", "cache_stream_fallback reason=" + code(error) + " dns=" +
            (MediaPlaybackAddressPolicy.reason(error)?.code ?: "NONE"))
    }
    fun failureReason(context: Context, id: String): String? {
        if (retrying(context, id)) return null
        failures[id]?.let { return it }
        return try { records(context).optJSONObject(id)?.takeIf { it.optString("state") == "FAILED" }?.optString("error", "PREPARE_FAILED") }
        catch (_: Exception) { "STORAGE_ERROR" }
    }
    internal fun retrying(context: Context, id: String): Boolean {
        if (id in restarting) return true
        if (!MediaOfflineDownloads.canRestartWithoutReuse(context, id)) return false
        val record = runCatching { records(context).optJSONObject(id) }.getOrNull() ?: return false
        val state = record.optString("state")
        return state in setOf("QUEUED", "PREPARING") ||
            state == "WAITING" && record.optString("error") in setOf("WAITING_WIFI", "BUSY") ||
            state == "ADDED" && MediaOfflineDownloads.hasPendingFreshStart(context, id)
    }
    fun forget(context: Context, id: String) { update(context, id) { null }; failures.remove(id); playbackFailures.remove(id); restarting.remove(id) }
    fun onDownloadChanged(context: Context, download: Download) {
        if (download.state != Download.STATE_COMPLETED) return
        io.execute { runCatching {
            val record = records(context).optJSONObject(download.request.id)
            if (record != null && record.optLong("completedAt", 0) == 0L) update(context, download.request.id) { it?.put("completedAt", System.currentTimeMillis()) }
        }.onFailure { failures[download.request.id] = "PERSISTENCE_FAILED" } }
    }
    internal fun cleanupExpired(context: Context, now: Long = System.currentTimeMillis()) {
        val days = retentionDays(context); if (days == 0) return
        val all = runCatching { records(context) }.getOrNull() ?: return
        // At most eight removals in a foreground recovery. No periodic background deletion.
        all.keys().asSequence().filter { id -> val record = all.getJSONObject(id)
            record.optBoolean("owned", false) && record.optLong("completedAt", 0).let {
                it > 0 && now >= it && now - it >= TimeUnit.DAYS.toMillis(days.toLong())
            }
        }.take(8).forEach { id ->
            if (id !in preparing && !MediaAutoSave.protects(context, id) &&
                MediaOfflineDownloads.task(context, id)?.state == Download.STATE_COMPLETED)
                runCatching { MediaOfflineDownloads.remove(context, id) } // Existing lease/deletion guard remains authoritative.
        }
    }
    fun recover(context: Context, foreground: Boolean = context is android.app.Activity, completed: ((Boolean) -> Unit)? = null) {
        val app = context.applicationContext
        if (Looper.myLooper() != Looper.getMainLooper()) { main.post { recover(app, foreground, completed) }; return }
        if (recovering) { completed?.invoke(true); return }
        if (runCatching { records(app).length() == 0 }.getOrDefault(false)) { completed?.invoke(false); return }
        recovering = true
        MediaOfflineDownloads.initialize(app) { initialized ->
            if (initialized.isFailure) {
                restarting.toList().forEach { failures[it] = "STORAGE_ERROR"; restarting.remove(it) }
                recovering = false; completed?.invoke(true); MediaAutoSave.onDownloadChanged(app); return@initialize
            }
            if (foreground) cleanupExpired(app)
            val all = runCatching { records(app) }.getOrElse {
                restarting.toList().forEach { failures[it] = "STORAGE_ERROR"; restarting.remove(it) }
                recovering = false; completed?.invoke(true); MediaAutoSave.onDownloadChanged(app); return@initialize
            }
            val ids = all.keys().asSequence().filter {
                val state = all.getJSONObject(it).optString("state")
                (state in setOf("QUEUED", "WAITING", "PREPARING") || state == "ADDED" &&
                    MediaOfflineDownloads.hasPendingFreshStart(app, it) && MediaOfflineDownloads.canRestartWithoutReuse(app, it)) && it !in preparing
            }.toList()
            if (ids.isEmpty()) { recovering = false; completed?.invoke(false); return@initialize }
            var remaining = ids.size; var retry = false
            fun finished() { if (--remaining == 0) { recovering = false; completed?.invoke(retry); if (retry) schedule(app) } }
            ids.forEach { id ->
                val existing = MediaOfflineDownloads.task(app, id)
                if (existing?.state in setOf(Download.STATE_DOWNLOADING, Download.STATE_QUEUED, Download.STATE_STOPPED) &&
                    !MediaOfflineDownloads.canRestartWithoutReuse(app, id)) {
                    runCatching { update(app, id) { it?.put("state", "ADDED") } }
                        .onFailure { failures[id] = "PERSISTENCE_FAILED" }
                    restarting.remove(id)
                    finished()
                } else {
                    preparing.add(id)
                    io.execute {
                        val contextResult = runCatching { MediaPrivateRequestContext.load(app, id) ?: throw MediaTransferException("AUTH_REFRESH_REQUIRED") }
                        main.post {
                            var accepted = false
                            fun accept(result: Result<MediaOfflineDownloads.AddResult>) {
                                if (accepted) return
                                accepted = true
                                val error = result.exceptionOrNull()?.let(::code) ?: when(result.getOrNull()) {
                                    MediaOfflineDownloads.AddResult.BUSY, MediaOfflineDownloads.AddResult.THROTTLED -> "BUSY"
                                    MediaOfflineDownloads.AddResult.FAILED -> "REFRESH_REQUIRED"
                                    else -> null
                                }
                                val waiting = error in setOf("WAITING_WIFI", "BUSY")
                                if (error != null) android.util.Log.w("OmniFlowMediaNetwork", "cache_prepare_failed reason=$error")
                                retry = retry || waiting
                                try {
                                    var paused = false
                                    update(app, id) { record -> record?.apply {
                                        if (result.getOrNull() == MediaOfflineDownloads.AddResult.STARTED) put("owned", true)
                                        paused = optString("state") == "PAUSED"
                                        if (!paused) put("state", if (error == null) "ADDED" else if (waiting) "WAITING" else "FAILED")
                                        if (error != null) put("error", error)
                                    } }
                                    if (paused && result.isSuccess && MediaOfflineDownloads.task(app, id) != null) MediaOfflineDownloads.pause(app, id)
                                } catch (_: Exception) { failures[id] = "PERSISTENCE_FAILED" }
                                finally { preparing.remove(id); restarting.remove(id); MediaAutoSave.onDownloadChanged(app); finished() }
                            }
                            if (contextResult.isFailure) accept(Result.failure(contextResult.exceptionOrNull()!!))
                            else {
                                val value = contextResult.getOrThrow(); val record = all.getJSONObject(id)
                                runCatching {
                                    MediaOfflineDownloads.rememberTitle(app, id, record.optString("title"))
                                    MediaOfflineDownloads.enqueuePreparedForResource(app, value.url, record.optString("kind"), value.headers,
                                        requireConcurrent = true, resourceId = id, callback = ::accept)
                                }.onFailure { accept(Result.failure(it)) }
                            }
                        }
                    }
                }
            }
        }
    }
    private fun schedule(context: Context) {
        val scheduler = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler
        runCatching { scheduler.schedule(JobInfo.Builder(4109, ComponentName(context, MediaAutoCacheJobService::class.java))
            .setRequiredNetworkType(if (MediaOfflineDownloads.wifiOnly(context)) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY)
            .setPersisted(true).setMinimumLatency(1000).setBackoffCriteria(30_000, JobInfo.BACKOFF_POLICY_EXPONENTIAL).build()) }
    }
    private fun code(error: Throwable?) = MediaPlaybackAddressPolicy.reason(error)?.code
        ?: generateSequence(error) { it.cause }.take(16).filterIsInstance<MediaTransferException>()
            .firstOrNull()?.detail?.takeIf { it.matches(Regex("[A-Z][A-Z0-9_]{1,63}")) } ?: "PREPARE_FAILED"
    private fun describe(code: String) = if (code == "CONTEXT_PERSIST_FAILED") "无法安全保存访问上下文，可继续在线播放，请返回网页重试"
        else MediaUiErrors.describe(MediaTransferException(code))
}
