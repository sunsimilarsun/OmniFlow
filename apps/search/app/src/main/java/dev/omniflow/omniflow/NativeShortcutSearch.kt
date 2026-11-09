package dev.omniflow.omniflow

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.pm.LauncherApps
import android.os.Build
import android.os.CancellationSignal
import android.os.Process
import android.os.SystemClock
import android.os.UserManager
import android.service.voice.VoiceInteractionService
import java.util.concurrent.atomic.AtomicLong

/** System shortcuts only; creator activities and configured links are separate sources. */
internal object NativeShortcutSearch {
    data class Entry(val packageName: String, val id: String, val label: String,
                     val dynamic: Boolean, val pinned: Boolean,
                     val cached: Boolean = false, val manifest: Boolean = false)
    data class Diagnostics(val response: String = "not_queried",
                           val hostPermission: String = "unknown",
                           val disabledCount: Int = 0,
                           val otherPackageCount: Int = 0,
                           val invalidCount: Int = 0,
                           val duplicateCount: Int = 0,
                           val cacheHit: Boolean = false,
                           val profileSerial: Long? = null,
                           val activeAssistant: Boolean? = null,
                           val failureStage: String? = null)
    data class Snapshot(val entries: List<Entry>, val status: String,
                        val returnedCount: Int = entries.size,
                        val usableCount: Int = entries.size,
                        val truncated: Boolean = false,
                        val queryFlags: Int = 0,
                        val fallbackReason: String? = null,
                        val diagnostics: Diagnostics = Diagnostics())
    internal interface Source {
        val supported: Boolean
        fun permitted(): Boolean
        fun read(): List<Entry>
        val returnedCount: Int get() = -1
        val queryFlags: Int get() = 0
        val fallbackReason: String? get() = null
        val diagnostics: Diagnostics get() = Diagnostics()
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
                return Snapshot(emptyList(), "unsupported", diagnostics = source.diagnostics)
            }
            var stage = "permission_before_query"
            var queried = false
            var readCompleted = false
            var readCount = 0
            var hostPermission = "unknown"
            fun failed(status: String): Snapshot {
                cached = null
                val details = source.diagnostics
                return Snapshot(emptyList(), status,
                    returnedCount = if (queried) source.returnedCount.takeIf { it >= 0 } ?: readCount else 0,
                    queryFlags = source.queryFlags, fallbackReason = source.fallbackReason,
                    diagnostics = details.copy(
                        response = if (!queried) "not_queried" else if (readCompleted &&
                            details.response == "not_queried") "list" else details.response,
                        hostPermission = if (details.failureStage == "fallback_permission" ||
                            details.hostPermission != "unknown") details.hostPermission else hostPermission,
                        cacheHit = false, failureStage = details.failureStage ?: stage))
            }
            try {
                // Recheck even on cache hits, including a grant revoked in this process.
                if (!source.permitted()) {
                    hostPermission = "denied"
                    return failed("host_permission_required")
                }
                hostPermission = "granted"
                cancellation?.throwIfCanceled()
                cached?.takeIf { key == identity && cachedGeneration == currentGeneration &&
                    now - loadedAt in 0 until 20_000L }?.let {
                    return it.copy(diagnostics = it.diagnostics.copy(cacheHit = true,
                        hostPermission = hostPermission, failureStage = null,
                        profileSerial = source.diagnostics.profileSerial ?: it.diagnostics.profileSerial,
                        activeAssistant = source.diagnostics.activeAssistant ?: it.diagnostics.activeAssistant))
                }
                stage = "query"; queried = true
                val rows = source.read()
                readCount = rows.size; readCompleted = true
                cancellation?.throwIfCanceled()
                stage = "permission_after_query"; hostPermission = "unknown"
                if (!source.permitted()) {
                    hostPermission = "denied"
                    return failed("host_permission_required")
                }
                hostPermission = "granted"
                var invalidCount = 0
                var duplicateCount = 0
                val seen = hashSetOf<Pair<String, String>>()
                val valid = rows.filter {
                    cancellation?.throwIfCanceled()
                    val validEntry = it.packageName.isNotBlank() && it.packageName.length <= 255 && '/' !in it.packageName &&
                        it.id.length in 1..1024 && it.label.isNotBlank() && it.label.length <= 200
                    if (!validEntry) invalidCount++
                    validEntry
                }.filter {
                    seen.add(it.packageName to it.id).also { unique -> if (!unique) duplicateCount++ }
                }.sortedWith(compareBy({ it.packageName }, { it.id }))
                val bounded = valid.take(SearchAccessPolicy.MAX_SNAPSHOT)
                val details = source.diagnostics
                return Snapshot(bounded, if (bounded.isEmpty()) "empty" else "available",
                    source.returnedCount.takeIf { it >= 0 } ?: rows.size, valid.size,
                    valid.size > bounded.size, source.queryFlags, source.fallbackReason,
                    details.copy(response = details.response.takeUnless { it == "not_queried" } ?: "list",
                        hostPermission = hostPermission, invalidCount = invalidCount,
                        duplicateCount = duplicateCount, cacheHit = false, failureStage = null)).also {
                    key = identity; loadedAt = now; cached = it; cachedGeneration = currentGeneration
                }
            } catch (error: android.os.OperationCanceledException) { throw error }
            catch (_: SecurityException) {
                return failed("host_permission_required")
            } catch (_: IllegalStateException) {
                return failed("service_unavailable")
            } catch (_: RuntimeException) {
                return failed("query_failed")
            }
        }
    }
    private val cache = Cache()
    private val packageCache = Cache()
    fun invalidate() { cache.invalidate(); packageCache.invalidate() }

    private fun activeAssistant(context: Context): Boolean? = try {
        VoiceInteractionService.isActiveService(context,
            ComponentName(context, SearchVoiceInteractionService::class.java))
    } catch (_: RuntimeException) { null }

    private fun profileSerial(context: Context): Long? = runCatching {
        (context.getSystemService(Context.USER_SERVICE) as? UserManager)
            ?.getSerialNumberForUser(Process.myUserHandle())?.takeIf { it >= 0 }
    }.getOrNull()

    fun snapshot(context: Context, cancellation: CancellationSignal?): Snapshot {
        val activeAssistant = activeAssistant(context)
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
        val activeAssistant = activeAssistant(context)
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

    private fun source(context: Context, activeAssistant: Boolean?, cancellation: CancellationSignal?,
                       target: NativeSystemShortcutStore.Ref?, packageName: String? = target?.owner): Source {
        return object : Source {
            override val supported = Build.VERSION.SDK_INT >= 25
            override var returnedCount = 0
            override var queryFlags = 0
            override var fallbackReason: String? = null
            override var diagnostics = Diagnostics(profileSerial = profileSerial(context),
                activeAssistant = activeAssistant)
            private val launcher: LauncherApps by lazy {
                diagnostics = diagnostics.copy(failureStage = "service_lookup")
                (context.getSystemService(Context.LAUNCHER_APPS_SERVICE) as? LauncherApps
                    ?: throw IllegalStateException("Shortcut service unavailable"))
                    .also { diagnostics = diagnostics.copy(failureStage = null) }
            }
            override fun permitted(): Boolean {
                if (!supported) return false
                diagnostics = diagnostics.copy(hostPermission = "unknown", failureStage = null)
                val permitted = launcher.hasShortcutHostPermission()
                diagnostics = diagnostics.copy(hostPermission = if (permitted) "granted" else "denied")
                return permitted
            }

            override fun read(): List<Entry> {
                if (Build.VERSION.SDK_INT < 25) return emptyList()
                val base = LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC or
                    LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST or
                    LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED
                var flags = base
                if (Build.VERSION.SDK_INT >= 30 && SearchAccessPolicy.includeCached(Build.VERSION.SDK_INT))
                    flags = flags or LauncherApps.ShortcutQuery.FLAG_MATCH_CACHED
                if (Build.VERSION.SDK_INT >= 28 &&
                    SearchAccessPolicy.includeOtherLauncherPins(Build.VERSION.SDK_INT, activeAssistant == true))
                    flags = flags or LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED_BY_ANY_LAUNCHER
                fun query(mask: Int, stage: String): List<android.content.pm.ShortcutInfo> {
                    cancellation?.throwIfCanceled()
                    queryFlags = mask; returnedCount = 0
                    diagnostics = diagnostics.copy(response = "not_queried", disabledCount = 0,
                        otherPackageCount = 0, failureStage = stage)
                    val query = LauncherApps.ShortcutQuery().setQueryFlags(mask)
                    if (packageName != null) query.setPackage(packageName)
                    if (target != null) query.setShortcutIds(listOf(target.id))
                    val result = launcher.getShortcuts(query, Process.myUserHandle())
                    cancellation?.throwIfCanceled()
                    returnedCount = result?.size ?: 0
                    diagnostics = diagnostics.copy(response = if (result == null) "null" else "list", failureStage = null)
                    return result.orEmpty()
                }
                val values = try { query(flags, "query") }
                catch (error: SecurityException) {
                    if (flags == base) throw error
                    diagnostics = diagnostics.copy(hostPermission = "unknown", failureStage = "fallback_permission")
                    val permitted = launcher.hasShortcutHostPermission()
                    diagnostics = diagnostics.copy(hostPermission = if (permitted) "granted" else "denied")
                    if (!permitted) throw error
                    fallbackReason = "系统拒绝扩展类型；本次仅查询动态、应用预设和本宿主固定项"
                    query(base, "fallback_query")
                } catch (error: IllegalArgumentException) {
                    if (flags == base) throw error
                    fallbackReason = "系统不接受扩展查询参数；本次仅查询基础类型"
                    query(base, "fallback_query")
                }
                // Do not silently cut the platform list before the cache records counts.
                var disabled = 0
                var otherPackage = 0
                val entries = values.asSequence().filter {
                    cancellation?.throwIfCanceled()
                    // Disjoint counts: a foreign row is not a disabled row of this package.
                    when {
                        packageName != null && it.`package` != packageName -> { otherPackage++; false }
                        !it.isEnabled -> { disabled++; false }
                        else -> true
                    }
                }.map {
                    cancellation?.throwIfCanceled()
                    Entry(it.`package`, it.id,
                        (it.shortLabel ?: it.longLabel ?: it.id).toString().take(200),
                        it.isDynamic, it.isPinned,
                        Build.VERSION.SDK_INT >= 30 && it.isCached, it.isDeclaredInManifest)
                }.toList()
                diagnostics = diagnostics.copy(disabledCount = disabled, otherPackageCount = otherPackage)
                return entries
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
