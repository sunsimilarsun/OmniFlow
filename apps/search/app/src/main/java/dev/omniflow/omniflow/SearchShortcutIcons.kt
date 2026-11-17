package dev.omniflow.omniflow

import android.content.Context
import android.content.pm.LauncherApps
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.LruCache
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Future
import java.util.concurrent.FutureTask
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/** Permission-gated system shortcut icons; bounded memory, no icon files or network. */
internal object SearchShortcutIcons {
    private val ui = Handler(Looper.getMainLooper())
    private val cache = object : LruCache<String, Bitmap>(2 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val epoch = AtomicLong()
    private val worker = ThreadPoolExecutor(1, 1, 15, TimeUnit.SECONDS,
        ArrayBlockingQueue<Runnable>(16), { task -> Thread(task, "search-shortcut-icons").apply { isDaemon = true } })
        .apply { allowCoreThreadTimeOut(true) }
    fun clear() {
        epoch.incrementAndGet(); cache.evictAll()
        worker.queue.toList().forEach { (it as? Future<*>)?.cancel(false) }
    }
    fun load(context: Context, owner: String, id: String, pixels: Int, complete: (Bitmap?) -> Unit): Future<*>? {
        if (Build.VERSION.SDK_INT < 25) { complete(null); return null }
        val size = pixels.coerceIn(16, 192)
        val app = context.applicationContext
        val generation = epoch.get()
        lateinit var task: FutureTask<Unit>
        task = object : FutureTask<Unit>({
            val bitmap = runCatching {
                if (generation != epoch.get()) return@runCatching null
                val launcher = app.getSystemService(Context.LAUNCHER_APPS_SERVICE) as? LauncherApps ?: return@runCatching null
                if (!launcher.hasShortcutHostPermission()) return@runCatching null
                val stamp = app.packageManager.getPackageInfo(owner, 0).lastUpdateTime
                val key = "$generation/$owner/$id/$stamp/$size/${app.resources.displayMetrics.densityDpi}"
                cache.get(key)?.let { return@runCatching it }
                val query = LauncherApps.ShortcutQuery().setPackage(owner).setShortcutIds(listOf(id))
                    .setQueryFlags(LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC or
                        LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST or LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED)
                val info = launcher.getShortcuts(query, Process.myUserHandle()).orEmpty()
                    .firstOrNull { it.id == id && it.`package` == owner && it.isEnabled } ?: return@runCatching null
                val drawable = launcher.getShortcutIconDrawable(info, app.resources.displayMetrics.densityDpi)
                    ?: return@runCatching null
                if (!launcher.hasShortcutHostPermission()) return@runCatching null
                Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).also {
                    drawable.setBounds(0, 0, size, size); drawable.draw(Canvas(it))
                    // An old worker can finish after clear(); generation-keying prevents stale reuse.
                    if (generation == epoch.get()) cache.put(key, it)
                }
            }.getOrNull()
            if (!task.isCancelled) ui.post { if (!task.isCancelled) complete(if (generation == epoch.get()) bitmap else null) }
            Unit
        }) { override fun done() { if (isCancelled) worker.remove(this) } }
        return try { worker.execute(task); task }
            catch (_: RejectedExecutionException) { task.cancel(false); complete(null); null }
    }
}
