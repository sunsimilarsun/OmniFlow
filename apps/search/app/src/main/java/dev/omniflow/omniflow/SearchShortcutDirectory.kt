package dev.omniflow.omniflow

import android.content.Context
import android.content.Intent
import android.os.CancellationSignal

/** Full bounded directory, separate from the main screen's eight-result preview. */
internal object SearchShortcutDirectory {
    data class Row(val key: String, val title: String, val appName: String,
                   val source: String, val item: NativeLocalSearch.Item,
                   val staticRef: StaticShortcutPolicy.Ref? = null,
                   val systemRef: NativeSystemShortcutStore.Ref? = null) {
        val fields get() = listOf(title, appName, source, item.packageName.orEmpty())
    }
    data class Data(val access: SearchAssistantAccess.State,
                    val system: NativeShortcutSearch.Snapshot,
                    val rows: List<Row>, val creatorCount: Int?,
                    val pickedCount: Int, val configuredCount: Int,
                    val warnings: List<String>, val staticCount: Int = 0,
                    val systemBookmarks: List<NativeSystemShortcutStore.Ref>? = emptyList())

    @Suppress("DEPRECATION")
    fun load(context: Context, cancellation: CancellationSignal): Data {
        val access = SearchAssistantAccess.inspect(context)
        val prefs = OmniUiPreferences.read(context)
        if (!prefs.scopes.apps) return Data(access,
            NativeShortcutSearch.Snapshot(emptyList(), "disabled"), emptyList(), null, 0, 0,
            listOf("已关闭本机应用搜索；未读取系统快捷方式和保存入口。请在 Search 设置中开启。"))
        val system = NativeShortcutSearch.snapshot(context, cancellation)
        val warnings = mutableListOf<String>()
        val labels = mutableMapOf<String, String>()
        fun appName(pkg: String): String = labels.getOrPut(pkg) {
            cancellation.throwIfCanceled()
            runCatching {
                context.packageManager.getApplicationLabel(
                    context.packageManager.getApplicationInfo(pkg, 0)).toString().take(100)
            }.getOrDefault(pkg)
        }
        val rows = system.entries.map { entry ->
            cancellation.throwIfCanceled()
            val types = mutableListOf<String>()
            if (entry.manifest) types += "应用预设"
            if (entry.dynamic) types += "动态"
            if (entry.pinned) types += "固定"
            if (entry.cached) types += "缓存"
            val source = "系统快捷方式 · " + types.joinToString(" / ").ifBlank { "其他" }
            val ref = NativeSystemShortcutStore.Ref(entry.packageName, entry.id, entry.label)
            Row(ref.key, entry.label, appName(entry.packageName), source,
                NativeLocalSearch.Item("shortcut", entry.label, source,
                    packageName = entry.packageName, shortcutId = entry.id), systemRef = ref)
        }.toMutableList()
        cancellation.throwIfCanceled()
        var pickedCount = 0
        try {
            val picked = NativePickedShortcutStore.load(context)
            pickedCount = picked.size
            if (picked.size > SearchAccessPolicy.MAX_SNAPSHOT)
                warnings += "已选择快捷方式超过单次目录上限，仅载入前 ${SearchAccessPolicy.MAX_SNAPSHOT} 条。"
            picked.take(SearchAccessPolicy.MAX_SNAPSHOT).forEach { entry ->
                cancellation.throwIfCanceled()
                val source = "应用选择器保存"
                rows += Row("picked:${entry.owner}/${entry.id}", entry.label, appName(entry.owner), source,
                    NativeLocalSearch.Item("picked_shortcut", entry.label, source,
                        packageName = entry.owner, shortcutId = entry.id))
            }
        } catch (error: android.os.OperationCanceledException) { throw error }
          catch (_: RuntimeException) { warnings += "已选择快捷方式读取失败；其他来源仍保留，原数据未覆盖。" }
        var configuredCount = 0
        try {
            val configured = NativeRouteStore.loadAll(context).filter { rule -> rule.enabled &&
                (rule.actionType in setOf("activity", "deepLink") ||
                    rule.actionType == "app_search" && rule.entryType == "open_only") }
            configuredCount = configured.size
            configured.forEach { rule ->
                cancellation.throwIfCanceled()
                val source = "手动或目录保存入口"
                rows += Row("configured:${rule.id}", rule.name, appName(rule.packageName.orEmpty()), source,
                    NativeLocalSearch.Item("configured_shortcut", rule.name, source,
                        packageName = rule.packageName, componentName = rule.targetClass,
                        routeRuleId = rule.id).bindConfiguredRoute(rule))
            }
        } catch (error: android.os.OperationCanceledException) { throw error }
          catch (_: RuntimeException) { warnings += "配置入口读取失败；其他来源仍保留，原数据未覆盖。" }
        var staticCount = 0
        try {
            val statics = NativeStaticShortcutStore.load(context)
            staticCount = statics.size
            statics.forEach { ref ->
                cancellation.throwIfCanceled()
                val systemIndex = rows.indexOfFirst { it.key == "system:${ref.owner}/${ref.shortcutId}" }
                if (systemIndex >= 0) rows[systemIndex] = rows[systemIndex].copy(
                    source = rows[systemIndex].source + " · 静态引用已保存", staticRef = ref)
                else rows += Row("static:${ref.key}", ref.label, appName(ref.owner),
                    "应用静态声明 · 已保存，执行前复核", NativeStaticShortcutStore.item(ref), ref)
            }
        } catch (error: android.os.OperationCanceledException) { throw error }
          catch (_: RuntimeException) { warnings += "已保存静态入口读取失败；原数据未覆盖，其他来源仍保留。" }
        val bookmarks = runCatching { NativeSystemShortcutStore.load(context) }.onFailure {
            warnings += "已保存系统快捷方式清单读取失败，原数据保留。"
        }.getOrNull()
        // A bookmark stays removable when the role is lost or the publisher withdraws its ID.
        val liveKeys = rows.mapTo(mutableSetOf()) { it.key }
        bookmarks.orEmpty().filterNot { it.key in liveKeys }.forEach { ref ->
            val staticIndex = rows.indexOfFirst { it.staticRef?.owner == ref.owner && it.staticRef.shortcutId == ref.id }
            if (staticIndex >= 0) rows[staticIndex] = rows[staticIndex].copy(systemRef = ref)
            else rows += Row(ref.key, ref.label, appName(ref.owner), "清单中的系统快捷方式 · 当前快照未返回",
                NativeLocalSearch.Item("shortcut", ref.label, "", packageName = ref.owner, shortcutId = ref.id), systemRef = ref)
        }
        val creators = try {
            context.packageManager.queryIntentActivities(Intent(Intent.ACTION_CREATE_SHORTCUT), 0)
                .count { info -> info.activityInfo?.let { it.exported && it.enabled &&
                    it.applicationInfo.enabled && (it.permission.isNullOrBlank() ||
                    context.checkSelfPermission(it.permission) == android.content.pm.PackageManager.PERMISSION_GRANTED)
                } == true }
        } catch (_: RuntimeException) { warnings += "快捷方式创建器数量查询失败。"; null }
        cancellation.throwIfCanceled()
        return Data(access, system, rows.distinctBy { it.key }.sortedWith(
            compareBy({ SearchAccessPolicy.fold(it.title) }, { it.key })),
            creators, pickedCount, configuredCount, warnings, staticCount, bookmarks)
    }
}
