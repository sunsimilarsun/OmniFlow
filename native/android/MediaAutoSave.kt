package dev.omniflow.omniflow

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.net.toUri
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Saving is a durable intent independent of the player and download Activity lifetimes. */
internal object MediaAutoSave {
    data class Snapshot(val taskId: String, val state: MediaAutoSaveStore.State, val message: String,
                        val percent: Int? = null, val destination: String? = null) {
        val saved get() = state == MediaAutoSaveStore.State.SAVED
        val failed get() = state == MediaAutoSaveStore.State.FAILED
        val pending get() = state in setOf(MediaAutoSaveStore.State.WAITING, MediaAutoSaveStore.State.CHECKING, MediaAutoSaveStore.State.EXPORTING,
            MediaAutoSaveStore.State.PUBLISHING)
    }
    private data class Progress(val stage: String, val percent: Int?)
    private val progress = ConcurrentHashMap<String, Progress>()
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "MediaAutoSave").apply { isDaemon = true } }
    private val checking = AtomicBoolean()
    private val checkingSaved = AtomicBoolean()
    private val executing = AtomicBoolean()
    private val wakeAgain = AtomicBoolean()
    @Volatile private var executionCancellation: AtomicBoolean? = null
    @Volatile private var activeId: String? = null
    @Volatile private var service: MediaAutoSaveService? = null

    fun request(context: Context, taskId: String, title: String): Snapshot {
        val record = MediaAutoSaveStore(context).request(taskId, title,
            if (Build.VERSION.SDK_INT < 29) destinationTree(context)?.toString() else null)
        if (record.state != MediaAutoSaveStore.State.SAVED && hasDestination(context)) {
            // Acquire foreground execution while the user is pressing Save, not later from a background callback.
            service?.let { main.post { it.requestRun() } } ?: startService(context.applicationContext)
        }
        return requireNotNull(snapshot(context, taskId))
    }

    fun retry(context: Context, taskId: String): Snapshot {
        val old = MediaAutoSaveStore(context).get(taskId) ?: throw MediaTransferException("NOT_FOUND")
        return request(context, taskId, old.title)
    }

    fun snapshot(context: Context, taskId: String): Snapshot? {
        val record = try { MediaAutoSaveStore(context).get(taskId) } catch (error: Exception) {
            return Snapshot(taskId, MediaAutoSaveStore.State.FAILED,
                "保存未完成 · ${describe((error as? MediaTransferException)?.detail ?: "STORAGE_ERROR")}")
        } ?: return null
        val live = progress[taskId]
        val message = when (record.state) {
            MediaAutoSaveStore.State.WAITING -> when {
                !hasDestination(context) -> "已安排保存 · 首次使用请选择保存文件夹"
                record.error == "BACKGROUND_START_RESTRICTED" -> "已安排保存 · 打开 Media 后继续"
                record.error == "EXPORT_INTERRUPTED" -> "已安排保存 · 下次打开 Media 时继续"
                else -> "已安排保存 · 缓存完成后自动生成视频文件"
            }
            MediaAutoSaveStore.State.EXPORTING -> live?.stage ?: "正在生成视频文件"
            MediaAutoSaveStore.State.CHECKING -> "正在检查已保存文件"
            MediaAutoSaveStore.State.PUBLISHING -> if (record.error == "SAVE_PUBLICATION_PENDING")
                "保存结果待确认 · 打开 Media 后继续检查" else "正在完成保存"
            MediaAutoSaveStore.State.SAVED -> (if (Build.VERSION.SDK_INT >= 29) "已保存到下载/OmniFlow" else "已保存到所选文件夹") +
                if (record.mime == "application/octet-stream") " · 原始文件，格式未识别" else ""
            MediaAutoSaveStore.State.FAILED -> "保存未完成 · ${describe(record.error)}"
            MediaAutoSaveStore.State.CANCELLED -> "已取消保存，缓存保持不变"
        }
        return Snapshot(record.id, record.state, message,
            if (record.state == MediaAutoSaveStore.State.SAVED) 100 else live?.percent, record.destination)
    }

    fun protects(context: Context, taskId: String): Boolean = runCatching {
        MediaAutoSaveStore(context).get(taskId)?.state in setOf(MediaAutoSaveStore.State.WAITING, MediaAutoSaveStore.State.CHECKING,
            MediaAutoSaveStore.State.EXPORTING, MediaAutoSaveStore.State.PUBLISHING, MediaAutoSaveStore.State.FAILED)
    }.getOrDefault(true)

    fun cancel(context: Context, taskId: String) {
        val record = runCatching { MediaAutoSaveStore(context).update(taskId) {
            // Publication is a short commit phase. Let it finish rather than deleting a visible file.
            if (it.state in setOf(MediaAutoSaveStore.State.SAVED, MediaAutoSaveStore.State.PUBLISHING)) it
            else it.copy(state = MediaAutoSaveStore.State.CANCELLED, error = null)
        } }.getOrElse {
            if (activeId == taskId) executionCancellation?.set(true)
            return
        }
        if (record?.state == MediaAutoSaveStore.State.CANCELLED && activeId == taskId)
            executionCancellation?.set(true)
        progress.remove(taskId)
        service?.let { main.post { it.requestRun() } }
    }

    fun onDownloadChanged(context: Context) = recover(context)

    fun recover(context: Context, foreground: Boolean = context is Activity) {
        val app = context.applicationContext
        if (foreground && checkingSaved.compareAndSet(false, true)) worker.execute {
            try { MediaAutoSaveQueue(MediaAutoSaveStore(app), MediaAutoSaveAndroidBackend(app)).reconcileSaved() }
            catch (_: Exception) { /* Preserve the journal when external storage is unavailable. */ }
            finally { checkingSaved.set(false) }
        }
        // No queue means no initialization, service or timer. This also avoids recursive manager initialization.
        val pending = runCatching { MediaAutoSaveStore(app).all().any { it.state in setOf(
            MediaAutoSaveStore.State.WAITING, MediaAutoSaveStore.State.CHECKING, MediaAutoSaveStore.State.EXPORTING, MediaAutoSaveStore.State.PUBLISHING) &&
                (foreground || it.error !in setOf("EXPORT_INTERRUPTED", "BACKGROUND_START_RESTRICTED")) } }
            .getOrDefault(false)
        if (!pending) return
        service?.let { owner -> main.post { owner.requestRun() }; return }
        if (foreground && hasDestination(app)) { startService(app); return }
        if (executing.get()) { wakeAgain.set(true); return }
        if (!checking.compareAndSet(false, true)) return
        main.post {
            MediaOfflineDownloads.initialize(app) { initialized ->
                if (initialized.isFailure) { checking.set(false); return@initialize }
                worker.execute {
                    val ready = runCatching {
                        MediaAutoSaveQueue(MediaAutoSaveStore(app), MediaAutoSaveAndroidBackend(app)).hasRunnableWork()
                    }.getOrDefault(false)
                    main.post {
                        checking.set(false)
                        if (ready && !executing.get()) startService(app)
                    }
                }
            }
        }
    }

    private fun startService(app: Context) {
        try {
            val intent = Intent(app, MediaAutoSaveService::class.java)
            if (Build.VERSION.SDK_INT >= 26) app.startForegroundService(intent) else app.startService(intent)
        } catch (_: RuntimeException) {
            // The user's intent survives Android foreground-start restrictions; a later foreground recovery retries.
            val store = MediaAutoSaveStore(app)
            runCatching { store.all().filter { it.state == MediaAutoSaveStore.State.WAITING }.forEach { r ->
                store.update(r.id) { it.copy(error = "BACKGROUND_START_RESTRICTED") }
            } }
        }
    }

    internal fun execute(context: Context, finished: () -> Unit) {
        if (!executing.compareAndSet(false, true)) { wakeAgain.set(true); return }
        if (!hasPending(context)) { executing.set(false); finished(); return }
        val app = context.applicationContext
        val cancellation = AtomicBoolean()
        executionCancellation = cancellation
        wakeAgain.set(false)
        MediaOfflineDownloads.initialize(app) { initialized ->
            worker.execute {
                try {
                    if (initialized.isSuccess) MediaAutoSaveQueue(MediaAutoSaveStore(app), MediaAutoSaveAndroidBackend(app)) {
                            id, stage, percent ->
                        activeId = id
                        progress[id] = Progress(stage, percent)
                    }.drain(cancellation)
                    else {
                        val store = MediaAutoSaveStore(app)
                        store.all().filter { it.state in setOf(MediaAutoSaveStore.State.WAITING, MediaAutoSaveStore.State.CHECKING,
                            MediaAutoSaveStore.State.EXPORTING, MediaAutoSaveStore.State.PUBLISHING) }.forEach { record ->
                            store.update(record.id) { it.copy(state = MediaAutoSaveStore.State.FAILED, error = "STORAGE_ERROR") }
                        }
                    }
                } catch (_: Exception) {
                    // Journal/IO failures retain the last durable state for recovery; never invent success.
                } finally {
                    executionCancellation = null
                    activeId = null
                    progress.clear()
                    executing.set(false)
                    main.post {
                        finished()
                        if (wakeAgain.getAndSet(false)) service?.requestRun()
                    }
                }
            }
        }
    }

    internal fun interruptExecution() { executionCancellation?.set(true) }
    internal fun runningSnapshot(context: Context): Snapshot? = activeId?.let { snapshot(context, it) }
        ?: runCatching { MediaAutoSaveStore(context).all().firstOrNull { it.state in setOf(
            MediaAutoSaveStore.State.WAITING, MediaAutoSaveStore.State.CHECKING, MediaAutoSaveStore.State.EXPORTING, MediaAutoSaveStore.State.PUBLISHING) }
            ?.let { snapshot(context, it.id) } }.getOrNull()

    internal fun serviceStarted(owner: MediaAutoSaveService) { service = owner }
    internal fun serviceStopped(owner: MediaAutoSaveService) { if (service === owner) service = null }
    internal fun hasPending(context: Context): Boolean = runCatching { MediaAutoSaveStore(context).all().any {
        it.state in setOf(MediaAutoSaveStore.State.WAITING, MediaAutoSaveStore.State.CHECKING, MediaAutoSaveStore.State.EXPORTING, MediaAutoSaveStore.State.PUBLISHING)
    } }.getOrDefault(false)
    internal fun deferForSystem(context: Context) {
        interruptExecution()
        val store = MediaAutoSaveStore(context)
        runCatching { store.all().filter { it.state in setOf(MediaAutoSaveStore.State.WAITING, MediaAutoSaveStore.State.CHECKING,
            MediaAutoSaveStore.State.EXPORTING, MediaAutoSaveStore.State.PUBLISHING) }.forEach { r ->
            store.update(r.id) { it.copy(error = "EXPORT_INTERRUPTED") }
        } }
    }

    private fun locationPrefs(context: Context) = context.applicationContext
        .getSharedPreferences("omniflow_media_save_location_v1", Context.MODE_PRIVATE)

    internal fun destinationTree(context: Context): Uri? {
        val raw = locationPrefs(context).getString("tree", null) ?: return null
        val uri = raw.toUri()
        if (uri.scheme != "content") return null
        return uri.takeIf { hasTreePermission(context, it) }
    }

    internal fun hasTreePermission(context: Context, uri: Uri): Boolean = uri.scheme == "content" &&
        context.contentResolver.persistedUriPermissions.any { permission ->
            permission.uri == uri && permission.isReadPermission && permission.isWritePermission
        }

    fun hasDestination(context: Context): Boolean = Build.VERSION.SDK_INT >= 29 ||
        runCatching { destinationTree(context) != null }.getOrDefault(false)

    /** API 29+ needs no picker. Older devices select one persistent directory, not one file per save. */
    fun ensureDestination(activity: Activity): Boolean {
        if (hasDestination(activity)) return true
        return try {
            activity.startActivity(Intent(activity, MediaAutoSaveLocationActivity::class.java))
            false
        } catch (_: RuntimeException) { false }
    }

    internal fun rememberDestination(context: Context, uri: Uri) {
        require(uri.scheme == "content" && android.provider.DocumentsContract.isTreeUri(uri))
        context.contentResolver.takePersistableUriPermission(uri,
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        val editor = locationPrefs(context).edit()
        editor.putString("tree", uri.toString())
        if (!editor.commit()) // A failed durable destination must remain visible to the caller.
            throw MediaTransferException("PERSISTENCE_FAILED")
    }

    internal fun describe(code: String?): String = when (code) {
        "SAVE_JOURNAL_INVALID" -> "保存记录无法读取，原缓存与文件均已保留"
        "SAVE_QUEUE_FULL" -> "保存记录已达容量上限"
        "SAVE_PUBLICATION_UNCERTAIN" -> "目标位置已有文件，未覆盖；请检查保存结果"
        "SAVE_PUBLICATION_PENDING" -> "暂时无法确认保存结果，点击重试检查；不会重复生成文件"
        "SAVED_FILE_MISSING" -> "已保存文件已被移走或删除，点击重试可重新生成"
        "SAVED_FILE_CHANGED" -> "已保存文件发生变化，重试将另存一份，现存文件保持不变"
        "CACHE_FAILED" -> "完整缓存未完成，请先恢复缓存，再重试保存"
        "SAVE_DIRECTORY_TOO_LARGE" -> "所选目录文件过多，请选择单独的媒体文件夹"
        "EXPORT_INTERRUPTED" -> "任务已保留，打开 Media 后继续"
        else -> MediaUiErrors.describe(MediaTransferException(code ?: "EXPORT_FAILED"))
    }
}
