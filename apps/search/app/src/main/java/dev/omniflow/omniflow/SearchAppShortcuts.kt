package dev.omniflow.omniflow

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.OperationCanceledException

/** One selected application's public shortcuts and existing user selections, never a device-wide scan. */
internal object SearchAppShortcuts {
    data class Row(val key: String, val title: String, val source: String,
                   val item: NativeLocalSearch.Item,
                   val systemRef: NativeSystemShortcutStore.Ref? = null,
                   val staticRef: StaticShortcutPolicy.Ref? = null,
                   val saved: Boolean = false,
                   val pickedEntry: NativePickedShortcutStore.Entry? = null,
                   val catalogEntry: SearchEntryCatalog.Entry? = null)
    data class Data(val rows: List<Row>, val systemStatus: String,
                    val warnings: List<String>, val truncated: Boolean)

    private fun background() = check(Looper.myLooper() != Looper.getMainLooper()) { "请在后台读取快捷入口" }
    private fun checkpoint(signal: CancellationSignal) {
        signal.throwIfCanceled()
        if (Thread.currentThread().isInterrupted) throw OperationCanceledException()
    }
    private fun requireOwner(context: Context, owner: String) = require(
        StaticShortcutPolicy.validPackage(owner) && owner != context.packageName) { "快捷入口目标应用无效" }

    /** Reads preferences again before each mutation; currentSession must be a thread-safe token. */
    private fun requireVisible(context: Context, owner: String, currentSession: () -> Boolean) {
        requireOwner(context, owner)
        require(OmniUiPreferences.read(context).scopes.apps) { "本机应用搜索已关闭" }
        require(SearchPersonalPolicy.visible(SearchAppChoices.load(context)[owner], "shortcut")) {
            "此应用的快捷入口已从搜索隐藏；可在应用偏好中恢复"
        }
        require(currentSession()) { "页面已改变，请重新选择快捷入口" }
    }

    @JvmOverloads
    fun load(context: Context, packageName: String, cancellation: CancellationSignal,
             onPreview: ((Data) -> Unit)? = null): Data {
        background(); checkpoint(cancellation); requireOwner(context, packageName)
        if (!OmniUiPreferences.read(context).scopes.apps)
            return Data(emptyList(), "disabled", listOf("本机应用搜索已关闭；未读取快捷入口。"), false)
        if (!SearchPersonalPolicy.visible(SearchAppChoices.load(context)[packageName], "shortcut"))
            return Data(emptyList(), "hidden", listOf("此应用的快捷入口已隐藏。"), false)
        val warnings = mutableListOf<String>()
        fun <T> read(label: String, fallback: T, block: () -> T): T = try {
            checkpoint(cancellation); block()
        } catch (error: OperationCanceledException) { throw error }
          catch (_: Exception) {
            warnings += "$label 读取失败；原数据保留，其他来源仍可使用。"
            fallback
        }
        val configured = read<List<NativeRouteStore.Rule>?>("已配置快捷入口", null) { NativeRouteStore.loadAll(context) }
        val builtIns = mutableListOf<Row>()
        // This phase is local-only. A platform query cannot delay the small built-in list.
        // Never bypass an unreadable store: it may contain a deliberately disabled matching rule.
        if (configured != null) SearchAppFunctionShortcuts.entriesFor(packageName).forEach { entry ->
            checkpoint(cancellation)
            val matching = SearchAppFunctionShortcuts.matching(entry, configured)
            if (matching.isNotEmpty()) {
                if (matching.any { !it.enabled }) warnings += "${entry.title}已有停用入口；请到来源管理恢复。"
                return@forEach
            }
            val rule = SearchEntryCatalog.toRule(entry)
            builtIns += Row("catalog:${entry.key}", entry.title, SearchAppFunctionShortcuts.SOURCE,
                NativeLocalSearch.Item("configured_shortcut", entry.title, SearchAppFunctionShortcuts.SOURCE,
                    packageName = packageName, routeRuleId = rule.id).bindConfiguredRoute(rule), catalogEntry = entry)
        }
        val preview = composeRows(packageName, emptyList(), emptyList(), emptyList(), emptyList(),
            emptyList(), configured.orEmpty()) + builtIns
        requireVisible(context, packageName) { !cancellation.isCanceled }
        onPreview?.invoke(Data(sorted(preview), "pending", warnings.toList(), false))
        checkpoint(cancellation)
        val system = read("系统快捷方式", NativeShortcutSearch.Snapshot(emptyList(), "query_failed")) {
            NativeShortcutSearch.snapshotForPackage(context, packageName, cancellation)
        }
        val statics = read("应用静态声明", NativeStaticShortcuts.Scan()) {
            NativeStaticShortcuts.scan(context, cancellation, packageName)
        }
        warnings += statics.warnings
        val restricted = statics.candidates.count { !it.runnable }
        if (restricted > 0) warnings += "$restricted 个静态入口受限或目标不明确，未列为可执行入口。"
        val systemSaved = read("已保存系统快捷方式", emptyList<NativeSystemShortcutStore.Ref>()) {
            NativeSystemShortcutStore.load(context)
        }
        val staticSaved = read("已保存静态入口", emptyList<StaticShortcutPolicy.Ref>()) {
            NativeStaticShortcutStore.load(context)
        }
        val picked = read("已选择快捷方式", emptyList<NativePickedShortcutStore.Entry>()) {
            NativePickedShortcutStore.load(context)
        }
        val rows = composeRows(packageName, system.entries, statics.candidates, systemSaved,
            staticSaved, picked, configured.orEmpty()).toMutableList()
        builtIns.forEach { row ->
            checkpoint(cancellation)
            val entry = requireNotNull(row.catalogEntry)
            val probe = SearchEntryCatalog.probeFunction(context, entry)
            if (!probe.testable) {
                warnings += "${entry.title}：${probe.explanation}"
                return@forEach
            }
            rows += row
        }
        checkpoint(cancellation)
        // A slow metadata read may outlive a preference change. Do not publish a now-hidden snapshot.
        requireVisible(context, packageName) { !cancellation.isCanceled }
        return Data(sorted(rows),
            system.status, warnings.distinct(), system.truncated || statics.truncated)
    }

    private fun sorted(rows: List<Row>) = rows.sortedWith(compareBy({ SearchAccessPolicy.fold(it.title) }, { it.key }))

    /** System and manifest declarations share publisher + shortcut ID; labels never establish identity. */
    internal fun composeRows(owner: String, system: List<NativeShortcutSearch.Entry>,
                             statics: List<NativeStaticShortcuts.Candidate>,
                             systemSaved: List<NativeSystemShortcutStore.Ref>,
                             staticSaved: List<StaticShortcutPolicy.Ref>,
                             picked: List<NativePickedShortcutStore.Entry>,
                             configured: List<NativeRouteStore.Rule>): List<Row> {
        val rows = linkedMapOf<String, Row>()
        system.filter { it.packageName == owner }.forEach { entry ->
            val ref = NativeSystemShortcutStore.Ref(owner, entry.id, entry.label)
            val source = "系统快捷方式"
            rows[ref.key] = Row(ref.key, ref.label, source,
                NativeLocalSearch.Item("shortcut", ref.label, source, packageName = owner, shortcutId = ref.id),
                systemRef = ref, saved = ref in systemSaved)
        }
        statics.filter { it.ref.owner == owner && it.runnable }.forEach { candidate ->
            val ref = candidate.ref
            val key = "system:$owner/${ref.shortcutId}"
            val previous = rows[key]
            val selected = staticSaved.any { StaticShortcutPolicy.sameSelection(it, ref) }
            if (previous != null && (previous.saved || !selected)) {
                rows[key] = previous.copy(staticRef = ref, source = previous.source + " · 应用静态声明")
            } else {
                rows[key] = Row(key, ref.label, "应用静态声明", NativeStaticShortcutStore.item(ref),
                    systemRef = previous?.systemRef, staticRef = ref, saved = selected)
            }
        }
        // Keep existing bookmarks usable through their original pin-receipt path when host access is absent.
        systemSaved.filter { it.owner == owner }.forEach { ref ->
            val previous = rows[ref.key]
            if (previous == null) rows[ref.key] = Row(ref.key, ref.label, "已保存系统快捷方式 · 执行前核验",
                NativeLocalSearch.Item("shortcut", ref.label, "", packageName = owner, shortcutId = ref.id),
                systemRef = ref, saved = true)
        }
        picked.filter { it.owner == owner }.forEach { entry ->
            val key = "picked:$owner/${entry.id}"
            rows[key] = Row(key, entry.label, "已选择快捷方式",
                NativeLocalSearch.Item("picked_shortcut", entry.label, "", packageName = owner, shortcutId = entry.id),
                saved = true, pickedEntry = entry)
        }
        configured.filter { it.enabled && it.mode == "specifiedApp" && it.packageName == owner &&
            NativeLocalSearch.isConfiguredShortcut(it) }.forEach { rule ->
            val key = "configured:${rule.id}"
            val source = if (SearchAppFunctionShortcuts.entriesFor(owner).any { SearchAppFunctionShortcuts.sameTarget(rule, it) })
                SearchAppFunctionShortcuts.SOURCE else "已配置快捷入口"
            rows[key] = Row(key, rule.name, source,
                NativeLocalSearch.Item("configured_shortcut", rule.name, "", packageName = owner,
                    componentName = rule.targetClass, routeRuleId = rule.id).bindConfiguredRoute(rule), saved = true)
        }
        return rows.values.sortedWith(compareBy({ SearchAccessPolicy.fold(it.title) }, { it.key }))
    }

    private fun validateRow(context: Context, row: Row): String {
        val owner = row.item.packageName.orEmpty()
        requireOwner(context, owner)
        require(row.title == row.item.title) { "快捷入口名称已改变，请刷新" }
        row.catalogEntry?.let { entry ->
            SearchAppFunctionShortcuts.requireCurrent(entry)
            require(entry.packageName == owner && row.title == entry.title && row.key == "catalog:${entry.key}" &&
                row.item.kind == "configured_shortcut" && row.item.configuredRule?.let {
                    it.id == row.item.routeRuleId && it.targetClass == row.item.componentName &&
                        it.mode == row.item.configuredRouteMode && SearchAppFunctionShortcuts.sameTarget(it, entry)
                } == true && row.systemRef == null && row.staticRef == null && row.pickedEntry == null) {
                "内置快捷入口身份不一致，请刷新"
            }
            return owner
        }
        when (row.item.kind) {
            "shortcut" -> require(row.systemRef?.let { it.owner == owner && it.id == row.item.shortcutId &&
                it.label == row.title && it.key == row.key } == true) { "系统快捷方式身份不一致" }
            "static_shortcut" -> require(row.staticRef?.let { it.owner == owner && it.label == row.title &&
                it.shortcutId == row.item.shortcutId && it.launcher == row.item.componentName &&
                it.key == row.item.routeRuleId && it.fingerprint == row.item.contentId &&
                row.key == "system:$owner/${it.shortcutId}" } == true) { "静态快捷方式身份不一致" }
            "picked_shortcut" -> require(row.pickedEntry?.let { it.owner == owner && it.id == row.item.shortcutId &&
                it.label == row.title && row.key == "picked:$owner/${it.id}" } == true) { "已选择快捷方式身份不一致" }
            "configured_shortcut" -> require(row.item.configuredRule?.let { it.packageName == owner &&
                it.id == row.item.routeRuleId && row.key == "configured:${it.id}" } == true) { "已配置快捷方式身份不一致" }
            else -> error("不是可执行的应用快捷入口")
        }
        return owner
    }

    /** Long press is explicit selection. Saving is a bookmark, never a system pin or a silent re-enable. */
    fun save(context: Context, row: Row, currentSession: () -> Boolean = { true }) {
        background()
        val owner = validateRow(context, row)
        val beforeCommit = { requireVisible(context, owner, currentSession) }
        beforeCommit()
        row.catalogEntry?.let { SearchAppFunctionShortcuts.save(context, it, beforeCommit); return }
        when (row.item.kind) {
            "shortcut" -> NativeSystemShortcutStore.save(context, requireNotNull(row.systemRef), beforeCommit)
            "static_shortcut" -> NativeStaticShortcutStore.saveSelected(context, requireNotNull(row.staticRef), beforeCommit)
            "picked_shortcut" -> {
                NativePickedShortcutStore.requireSameEntry(NativePickedShortcutStore.load(context), requireNotNull(row.pickedEntry))
                beforeCommit()
            }
            "configured_shortcut" -> {
                val current = NativeRouteStore.loadAll(context).firstOrNull { it.id == row.item.routeRuleId }
                require(current != null && current.enabled && current == row.item.configuredRule) { "快捷入口已改变或停用，请刷新" }
                NativeRouteStore.validateAll(listOf(current))
                beforeCommit()
            }
        }
    }

    fun openAsync(activity: Activity, row: Row, currentSession: () -> Boolean, completed: (Result<Unit>) -> Unit) =
        openAsync(activity, row, currentSession, {}, completed)

    fun openAsync(activity: Activity, row: Row, currentSession: () -> Boolean,
                  onPrompt: (android.app.Dialog) -> Unit, completed: (Result<Unit>) -> Unit) {
        try { validateRow(activity, row) } catch (error: RuntimeException) {
            completed(Result.failure(error)); return
        }
        val current = { currentSession() && OmniUiPreferences.peek().scopes.apps }
        SearchAppChoices.withVisibleShortcut(activity, row.item, current, { valid ->
            when {
                row.catalogEntry != null -> prepareAndOpen(activity, row, valid, completed)
                row.item.kind == "shortcut" && row.saved -> NativeSystemShortcutStore.openAsync(activity,
                    requireNotNull(row.systemRef), valid, completed)
                row.item.kind == "configured_shortcut" -> NativeLocalSearch.openConfiguredInSession(activity, row.item, "",
                    onPrompt = onPrompt, currentSession = valid, completed = completed)
                else -> prepareAndOpen(activity, row, valid, completed)
            }
        }, { completed(Result.failure(it)) })
    }

    private fun prepareAndOpen(activity: Activity, row: Row, current: () -> Boolean, completed: (Result<Unit>) -> Unit) {
        val app = activity.applicationContext
        val ui = Handler(Looper.getMainLooper())
        val job = SearchAsyncWorker.submit {
            val prepared = runCatching<() -> Unit> {
                when (row.item.kind) {
                    "configured_shortcut" -> {
                        val prepared = SearchAppFunctionShortcuts.prepare(app, requireNotNull(row.catalogEntry))
                        val launch: () -> Unit = {
                            NativeRouteDispatch.executeInSession(activity, prepared.route,
                                { current() && prepared.stillCurrent() }) { error("内置功能不是浏览器规则") }
                        }
                        launch
                    }
                    "shortcut" -> {
                        val ref = requireNotNull(row.systemRef)
                        NativeShortcutSearch.requireCurrent(app, ref)
                        val launch: () -> Unit = { NativeShortcutSearch.openInSession(activity, ref.owner, ref.id, current) }
                        launch
                    }
                    "static_shortcut" -> {
                        val value = NativeStaticShortcuts.prepare(app, requireNotNull(row.staticRef))
                        val launch: () -> Unit = { NativeStaticShortcuts.launchInSession(activity, value, current) }
                        launch
                    }
                    "picked_shortcut" -> {
                        val expected = requireNotNull(row.pickedEntry)
                        val target = NativePickedShortcutStore.resolveSelected(app, expected).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        val launch: () -> Unit = {
                            require(current() && SearchShortcutHost.isVisible(activity)) { "页面或应用偏好已改变，未执行入口" }
                            activity.startActivity(target)
                        }
                        launch
                    }
                    else -> error("快捷入口来源不支持")
                }
            }
            ui.post { completed(prepared.mapCatching { launch ->
                require(current() && SearchShortcutHost.isVisible(activity)) { "页面或应用偏好已改变，未执行入口" }
                launch()
            }) }
        }
        if (job == null) completed(Result.failure(IllegalStateException("快捷入口正在处理，请重试")))
    }
}
