package dev.omniflow.omniflow

import android.app.Activity
import android.content.Context
import android.content.pm.LauncherApps
import android.os.Build
import android.os.CancellationSignal
import android.os.Process
import android.os.SystemClock
import java.util.concurrent.atomic.AtomicLong

/** Launcher-owned shortcuts, never scraped Activity names or invented deep links. */
internal object NativeShortcutSearch {
    data class Entry(val packageName: String, val id: String, val label: String,
                     val dynamic: Boolean, val pinned: Boolean)
    data class Snapshot(val entries: List<Entry>, val status: String)
    internal interface Source {
        val supported: Boolean
        fun permitted(): Boolean
        fun read(): List<Entry>
    }
    internal class Cache {
        private var key: String? = null
        private var loadedAt = 0L
        private var cached: Snapshot? = null
        private val generation = AtomicLong()
        private var cachedGeneration = -1L
        fun invalidate() { generation.incrementAndGet() }

        @Synchronized fun read(identity: String, source: Source, now: Long,
                               cancellation: CancellationSignal?): Snapshot {
            cancellation?.throwIfCanceled()
            val currentGeneration = generation.get()
            if (!source.supported) return Snapshot(emptyList(), "unsupported")
            try {
                // The role can change while our process stays alive. Never show a
                // previous launcher's cached shortcuts after permission revocation.
                if (!source.permitted()) {
                    cached = null
                    return Snapshot(emptyList(), "host_permission_required")
                }
                cached?.takeIf { key == identity && cachedGeneration == currentGeneration &&
                    now - loadedAt in 0 until 20_000L }?.let { return it }
                val rows = source.read()
                cancellation?.throwIfCanceled()
                val bounded = rows.asSequence().filter {
                    it.packageName.isNotBlank() && it.id.length in 1..1024 && it.label.isNotBlank()
                }.distinctBy { it.packageName to it.id }.take(512).toList()
                return Snapshot(bounded, if (bounded.isEmpty()) "empty" else "available").also {
                    key = identity; loadedAt = now; cached = it; cachedGeneration = currentGeneration
                }
            } catch (error: android.os.OperationCanceledException) { throw error }
            catch (_: SecurityException) {
                cached = null
                return Snapshot(emptyList(), "host_permission_required")
            } catch (_: RuntimeException) {
                return Snapshot(emptyList(), "query_failed")
            }
        }
    }
    private val cache = Cache()
    fun invalidate() = cache.invalidate()

    private fun hostPermitted(launcher: LauncherApps?) = Build.VERSION.SDK_INT >= 25 &&
        launcher?.hasShortcutHostPermission() == true

    fun hasHostAccess(context: Context): Boolean = runCatching {
        hostPermitted(context.getSystemService(Context.LAUNCHER_APPS_SERVICE) as? LauncherApps)
    }.getOrDefault(false)

    fun snapshot(context: Context, cancellation: CancellationSignal?): Snapshot {
        val launcher = context.getSystemService(Context.LAUNCHER_APPS_SERVICE) as? LauncherApps
        val source = object : Source {
            override val supported = Build.VERSION.SDK_INT >= 25
            override fun permitted(): Boolean = hostPermitted(launcher)
            override fun read(): List<Entry> {
                if (Build.VERSION.SDK_INT < 25 || launcher == null) return emptyList()
                val query = LauncherApps.ShortcutQuery().setQueryFlags(
                    LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC or
                        LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST or
                        LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED)
                // Same profile only. PINNED means this launcher, not every other
                // launcher's pins. Ordinary runtime permissions cannot grant this.
                val values = launcher.getShortcuts(query, Process.myUserHandle()).orEmpty()
                return values.asSequence().filter { it.isEnabled }.take(512).map {
                    cancellation?.throwIfCanceled()
                    Entry(it.`package`, it.id, (it.shortLabel ?: it.longLabel ?: it.id).toString().take(200),
                        it.isDynamic, it.isPinned)
                }.toList()
            }
        }
        return cache.read("${Process.myUid()}:${context.packageName}:${context.applicationInfo.dataDir}",
            source, SystemClock.elapsedRealtime(), cancellation)
    }

    fun open(activity: Activity, packageName: String, shortcutId: String) {
        if (Build.VERSION.SDK_INT < 25)
            throw IllegalArgumentException("此系统不支持应用快捷方式")
        require(packageName.isNotBlank() && shortcutId.length in 1..1024) { "快捷方式标识无效" }
        val launcher = activity.getSystemService(Context.LAUNCHER_APPS_SERVICE) as? LauncherApps
            ?: throw IllegalArgumentException("快捷方式服务不可用")
        require(launcher.hasShortcutHostPermission()) { "需要系统授予桌面快捷方式访问资格" }
        // Android rechecks that the exact shortcut still exists and is enabled.
        launcher.startShortcut(packageName, shortcutId, null, null, Process.myUserHandle())
    }

}
