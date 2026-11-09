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
                    it.packageName.isNotBlank() && it.packageName.length <= 255 && '/' !in it.packageName &&
                        it.id.length in 1..1024 && it.label.isNotBlank() && it.label.length <= 200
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
    private val packageCache = Cache()
    fun invalidate() { cache.invalidate(); packageCache.invalidate() }

    fun snapshot(context: Context, cancellation: CancellationSignal?): Snapshot {
        val activeAssistant = SearchAssistantAccess.active(context)
        val source = source(context, activeAssistant, cancellation, null)
        // A changed assistant identity changes query visibility, even without a process restart.
        return cache.read("${Process.myUid()}:${context.packageName}:${context.applicationInfo.dataDir}:$activeAssistant",
            source, SystemClock.elapsedRealtime(), cancellation)
    }

    /** An app's menu must query that package before the platform result is capped. */
    fun snapshotForPackage(context: Context, packageName: String,
                           cancellation: CancellationSignal? = null): Snapshot {
        require(StaticShortcutPolicy.validPackage(packageName) && packageName != context.packageName) {
            "快捷入口目标应用无效"
        }
        val activeAssistant = SearchAssistantAccess.active(context)
        val source = source(context, activeAssistant, cancellation, null, packageName)
        return packageCache.read(
            "${Process.myUid()}:${context.packageName}:${context.applicationInfo.dataDir}:$activeAssistant:$packageName",
            source, SystemClock.elapsedRealtime(), cancellation)
    }

    /** A saved reference is valid only while this profile's LauncherApps grants access to the exact ID. */
    fun requireCurrent(context: Context, ref: NativeSystemShortcutStore.Ref) {
        val source = source(context, SearchAssistantAccess.active(context), null, ref)
        require(source.supported && source.permitted()) { "需要系统授予桌面或助手快捷方式访问资格" }
        val entry = source.read().firstOrNull { it.packageName == ref.owner && it.id == ref.id }
            ?: throw IllegalArgumentException("系统不再提供此快捷方式，请重新发现")
        require(source.permitted()) { "系统快捷方式访问资格已被撤销" }
        require(entry.label == ref.label) { "系统快捷方式已更名，请重新添加当前入口" }
    }

    private fun source(context: Context, activeAssistant: Boolean, cancellation: CancellationSignal?,
                       target: NativeSystemShortcutStore.Ref?, packageName: String? = target?.owner): Source {
        val launcher = context.getSystemService(Context.LAUNCHER_APPS_SERVICE) as? LauncherApps
        return object : Source {
            override val supported = Build.VERSION.SDK_INT >= 25
            override var returnedCount = 0
            override var queryFlags = 0
            override var fallbackReason: String? = null
            override fun permitted(): Boolean = Build.VERSION.SDK_INT >= 25 &&
                launcher?.hasShortcutHostPermission() == true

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
                fun query(mask: Int): List<android.content.pm.ShortcutInfo> {
                    val query = LauncherApps.ShortcutQuery().setQueryFlags(mask)
                    if (packageName != null) query.setPackage(packageName)
                    if (target != null) query.setShortcutIds(listOf(target.id))
                    return launcher.getShortcuts(query, Process.myUserHandle()).orEmpty()
                }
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
                return values.asSequence().filter { it.isEnabled && (packageName == null || it.`package` == packageName) }.map {
                    cancellation?.throwIfCanceled()
                    Entry(it.`package`, it.id,
                        (it.shortLabel ?: it.longLabel ?: it.id).toString().take(200),
                        it.isDynamic, it.isPinned,
                        Build.VERSION.SDK_INT >= 30 && it.isCached, it.isDeclaredInManifest)
                }.toList()
            }
        }
    }

    fun open(activity: Activity, packageName: String, shortcutId: String) =
        openInSession(activity, packageName, shortcutId) { true }

    fun openInSession(activity: Activity, packageName: String, shortcutId: String,
                      currentSession: () -> Boolean) {
        if (Build.VERSION.SDK_INT < 25)
            throw IllegalArgumentException("此系统不支持应用快捷方式")
        require(packageName.isNotBlank() && shortcutId.length in 1..1024) { "快捷方式标识无效" }
        val launcher = activity.getSystemService(Context.LAUNCHER_APPS_SERVICE) as? LauncherApps
            ?: throw IllegalArgumentException("快捷方式服务不可用")
        require(launcher.hasShortcutHostPermission()) { "需要系统授予桌面或助手快捷方式访问资格" }
        require(currentSession()) { "页面或应用偏好已改变，未执行入口" }
        launcher.startShortcut(packageName, shortcutId, null, null, Process.myUserHandle())
    }
}
