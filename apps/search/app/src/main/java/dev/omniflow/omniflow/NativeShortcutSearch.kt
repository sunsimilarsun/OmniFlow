package dev.omniflow.omniflow

import android.app.Activity
import android.content.Context
import android.content.pm.LauncherApps
import android.os.Build
import android.os.CancellationSignal
import android.os.Process
import android.os.SystemClock
import java.util.concurrent.atomic.AtomicLong

/** System shortcuts only; creator activities and configured links are separate sources. */
internal object NativeShortcutSearch {
    data class Entry(val packageName: String, val id: String, val label: String,
                     val dynamic: Boolean, val pinned: Boolean,
                     val cached: Boolean = false, val manifest: Boolean = false)
    data class Snapshot(val entries: List<Entry>, val status: String,
                        val returnedCount: Int = entries.size,
                        val usableCount: Int = entries.size,
                        val truncated: Boolean = false,
                        val queryFlags: Int = 0,
                        val fallbackReason: String? = null)
    internal interface Source {
        val supported: Boolean
        fun permitted(): Boolean
        fun read(): List<Entry>
        val returnedCount: Int get() = -1
        val queryFlags: Int get() = 0
        val fallbackReason: String? get() = null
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
            if (!source.supported) {
                cached = null
                return Snapshot(emptyList(), "unsupported")
            }
            try {
                // Recheck even on cache hits, including a grant revoked in this process.
                if (!source.permitted()) {
                    cached = null
                    return Snapshot(emptyList(), "host_permission_required")
                }
                cached?.takeIf { key == identity && cachedGeneration == currentGeneration &&
                    now - loadedAt in 0 until 20_000L }?.let { return it }
                val rows = source.read()
                cancellation?.throwIfCanceled()
                if (!source.permitted()) {
                    cached = null
                    return Snapshot(emptyList(), "host_permission_required")
                }
                val valid = rows.asSequence().filter {
                    it.packageName.isNotBlank() && it.id.length in 1..1024 && it.label.isNotBlank()
                }.distinctBy { it.packageName to it.id }
                    .sortedWith(compareBy({ it.packageName }, { it.id })).toList()
                val bounded = valid.take(SearchAccessPolicy.MAX_SNAPSHOT)
                return Snapshot(bounded, if (bounded.isEmpty()) "empty" else "available",
                    source.returnedCount.takeIf { it >= 0 } ?: rows.size, valid.size,
                    valid.size > bounded.size, source.queryFlags, source.fallbackReason).also {
                    key = identity; loadedAt = now; cached = it; cachedGeneration = currentGeneration
                }
            } catch (error: android.os.OperationCanceledException) { throw error }
            catch (_: SecurityException) {
                cached = null
                return Snapshot(emptyList(), "host_permission_required")
            } catch (_: IllegalStateException) {
                cached = null
                return Snapshot(emptyList(), "service_unavailable")
            } catch (_: RuntimeException) {
                cached = null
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
        val activeAssistant = SearchAssistantAccess.active(context)
        val source = object : Source {
            override val supported = Build.VERSION.SDK_INT >= 25
            override var returnedCount = 0
            override var queryFlags = 0
            override var fallbackReason: String? = null
            override fun permitted(): Boolean = hostPermitted(launcher)
            override fun read(): List<Entry> {
                if (Build.VERSION.SDK_INT < 25 || launcher == null) return emptyList()
                val base = LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC or
                    LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST or
                    LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED
                var flags = base
                if (Build.VERSION.SDK_INT >= 30 && SearchAccessPolicy.includeCached(Build.VERSION.SDK_INT))
                    flags = flags or LauncherApps.ShortcutQuery.FLAG_MATCH_CACHED
                if (Build.VERSION.SDK_INT >= 28 &&
                    SearchAccessPolicy.includeOtherLauncherPins(Build.VERSION.SDK_INT, activeAssistant))
                    flags = flags or LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED_BY_ANY_LAUNCHER
                queryFlags = flags
                fun query(mask: Int) = launcher.getShortcuts(
                    LauncherApps.ShortcutQuery().setQueryFlags(mask), Process.myUserHandle()).orEmpty()
                val values = try { query(flags) }
                catch (error: SecurityException) {
                    if (flags == base || !launcher.hasShortcutHostPermission()) throw error
                    queryFlags = base
                    fallbackReason = "系统拒绝扩展类型；本次仅查询动态、应用预设和本宿主固定项"
                    query(base)
                } catch (error: IllegalArgumentException) {
                    if (flags == base) throw error
                    queryFlags = base
                    fallbackReason = "系统不接受扩展查询参数；本次仅查询基础类型"
                    query(base)
                }
                returnedCount = values.size
                // Do not silently cut the platform list before the cache records counts.
                return values.asSequence().filter { it.isEnabled }.map {
                    cancellation?.throwIfCanceled()
                    Entry(it.`package`, it.id,
                        (it.shortLabel ?: it.longLabel ?: it.id).toString().take(200),
                        it.isDynamic, it.isPinned,
                        Build.VERSION.SDK_INT >= 30 && it.isCached, it.isDeclaredInManifest)
                }.toList()
            }
        }
        // A changed assistant identity changes query visibility, even without a process restart.
        return cache.read("${Process.myUid()}:${context.packageName}:${context.applicationInfo.dataDir}:$activeAssistant",
            source, SystemClock.elapsedRealtime(), cancellation)
    }

    fun open(activity: Activity, packageName: String, shortcutId: String) {
        if (Build.VERSION.SDK_INT < 25)
            throw IllegalArgumentException("此系统不支持应用快捷方式")
        require(packageName.isNotBlank() && shortcutId.length in 1..1024) { "快捷方式标识无效" }
        val launcher = activity.getSystemService(Context.LAUNCHER_APPS_SERVICE) as? LauncherApps
            ?: throw IllegalArgumentException("快捷方式服务不可用")
        require(launcher.hasShortcutHostPermission()) { "需要系统授予桌面或助手快捷方式访问资格" }
        launcher.startShortcut(packageName, shortcutId, null, null, Process.myUserHandle())
    }
}
