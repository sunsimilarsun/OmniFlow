package dev.omniflow.omniflow

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.OperationCanceledException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ExecutionException
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** One selected application's public shortcuts and existing user selections, never a device-wide scan. */
internal object SearchAppShortcuts {
    data class Row(val key: String, val title: String, val source: String,
                   val item: NativeLocalSearch.Item,
                   val systemRef: NativeSystemShortcutStore.Ref? = null,
                   val staticRef: StaticShortcutPolicy.Ref? = null,
                   val saved: Boolean = false,
                   val pickedEntry: NativePickedShortcutStore.Entry? = null,
                   val importedEntry: SearchImportedShortcutRegistry.Entry? = null)
    data class Data(val rows: List<Row>, val systemStatus: String,
                    val warnings: List<String>, val truncated: Boolean,
                    val standardPending: Boolean = false,
                    val diagnostics: SearchShortcutDiagnostics.Report? = null)

    // Separate, fixed-size lanes: a stuck Binder in one standard source cannot hold the other hostage.
    private fun sourceLane(name: String) = ThreadPoolExecutor(1, 1, 15, TimeUnit.SECONDS,
        ArrayBlockingQueue<Runnable>(1), { task -> Thread(task, name).apply { isDaemon = true } })
        .apply { allowCoreThreadTimeOut(true) }
    private val systemLane = sourceLane("search-app-system-shortcuts")
    private val staticLane = sourceLane("search-app-static-shortcuts")
    private const val DISCOVERY_BUDGET_MS = 1500L

    private fun <T> submit(lane: ThreadPoolExecutor, block: () -> T): Future<T>? =
        try { lane.submit<T> { block() } } catch (_: RejectedExecutionException) { null }
    private fun cancel(lane: ThreadPoolExecutor, future: Future<*>?) {
        future?.cancel(true)
        if (future is Runnable) lane.remove(future) // Remove only this load's queued work.
    }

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
        fun notRead(status: String, message: String) = Data(emptyList(), status, listOf(message), false,
            diagnostics = SearchShortcutDiagnostics.Report(packageName,
                NativeShortcutSearch.Snapshot(emptyList(), status), NativeStaticShortcuts.Scan(
                    diagnostics = NativeStaticShortcuts.Diagnostics(status = status)), emptyList()))
        if (!OmniUiPreferences.read(context).scopes.apps)
            return notRead("disabled", "本机应用搜索已关闭；未读取快捷入口。")
        if (!SearchPersonalPolicy.visible(SearchAppChoices.load(context)[packageName], "shortcut"))
            return notRead("hidden", "此应用的快捷入口已隐藏。")
        val warnings = mutableListOf<String>()
        val failedStores = mutableSetOf<String>()
        fun <T> read(key: String, label: String, fallback: T, block: () -> T): T = try {
            checkpoint(cancellation); block()
        } catch (error: OperationCanceledException) { throw error }
          catch (_: Exception) {
            failedStores += key
            warnings += "$label 读取失败；原数据保留，其他来源仍可使用。"
            fallback
        }
        val configured = read<List<NativeRouteStore.Rule>?>("configured", "已配置快捷入口", null) { NativeRouteStore.loadAll(context) }
        val imported = read<SearchImportedShortcutRegistry.Snapshot?>("imported", "导入候选", null) {
            SearchImportedShortcutRegistry.load(context)
        }
        val systemSaved = read("system_saved", "已保存系统快捷方式", emptyList<NativeSystemShortcutStore.Ref>()) {
            NativeSystemShortcutStore.load(context)
        }
        val staticSaved = read("static_saved", "已保存静态入口", emptyList<StaticShortcutPolicy.Ref>()) {
            NativeStaticShortcutStore.load(context)
        }
        val picked = read("picked", "已选择快捷方式", emptyList<NativePickedShortcutStore.Entry>()) {
            NativePickedShortcutStore.load(context)
        }
        val importedRows = mutableListOf<Row>()
        // Only local stores participate in the first frame. Missing/corrupt rules cannot bypass a disabled target.
        if (configured != null) imported?.entries.orEmpty().filter { it.packageName == packageName }.forEach { entry ->
            checkpoint(cancellation)
            val matching = SearchImportedShortcuts.matching(entry, configured)
            if (matching.isNotEmpty()) {
                if (matching.any { !it.enabled }) warnings += "${entry.name}已有停用入口；请到来源管理恢复。"
                return@forEach
            }
            val rule = SearchImportedShortcutRegistry.toRule(entry)
            importedRows += Row("imported:${entry.id}", entry.name, SearchImportedShortcuts.SOURCE,
                NativeLocalSearch.Item("configured_shortcut", entry.name, SearchImportedShortcuts.SOURCE,
                    packageName = packageName, routeRuleId = rule.id).bindConfiguredRoute(rule), importedEntry = entry)
        }
        fun local(key: String, matched: Int, eligible: Int = matched, blocked: Boolean = false) =
            if (key in failedStores) SearchShortcutDiagnostics.Local(key, "read_failed")
            else SearchShortcutDiagnostics.Local(key, if (blocked) "blocked" else "completed", matched,
                if (blocked) null else eligible)
        val configuredForApp = configured.orEmpty().filter { it.mode == "specifiedApp" &&
            it.packageName == packageName && NativeLocalSearch.isConfiguredShortcut(it) }
        val locals = listOf(
            local("system_saved", systemSaved.count { it.owner == packageName }),
            local("static_saved", staticSaved.count { it.owner == packageName }),
            local("picked", picked.count { it.owner == packageName }),
            local("configured", configuredForApp.size, configuredForApp.count { it.enabled }),
            local("imported", imported?.entries.orEmpty().count { it.packageName == packageName },
                importedRows.size, blocked = configured == null))
        var system = NativeShortcutSearch.Snapshot(emptyList(), "pending")
        var statics = NativeStaticShortcuts.Scan(diagnostics = NativeStaticShortcuts.Diagnostics(status = "pending"))
        val startedAt = System.currentTimeMillis()
        fun snapshot(pending: Boolean): Data {
            checkpoint(cancellation)
            requireVisible(context, packageName) { !cancellation.isCanceled }
            val rows = composeRows(packageName, system.entries, statics.candidates, systemSaved,
                staticSaved, picked, configured.orEmpty()) + importedRows
            val messages = warnings + statics.warnings + listOfNotNull(system.fallbackReason) +
                listOfNotNull(statics.candidates.count { !it.runnable }.takeIf { it > 0 }?.let {
                    "$it 个静态入口受限或目标不明确，未列为新发现的可执行入口。"
                })
            return Data(sorted(rows), system.status, messages.distinct(), system.truncated || statics.truncated, pending,
                SearchShortcutDiagnostics.Report(packageName, system, statics, locals, startedAt))
        }
        onPreview?.invoke(snapshot(true))
        checkpoint(cancellation)
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(DISCOVERY_BUDGET_MS)
        val systemJob = submit(systemLane) { NativeShortcutSearch.snapshotForPackage(context, packageName, cancellation) }
        val staticJob = submit(staticLane) { NativeStaticShortcuts.scan(context, cancellation, packageName) }
        var systemPending = systemJob != null
        var staticPending = staticJob != null
        if (!systemPending) {
            system = NativeShortcutSearch.Snapshot(emptyList(), "busy")
            warnings += "系统快捷方式读取繁忙；已保存入口保留，请稍后重试。"
        }
        if (!staticPending) {
            statics = NativeStaticShortcuts.Scan(diagnostics = NativeStaticShortcuts.Diagnostics(status = "busy"))
            warnings += "静态快捷方式读取繁忙；其他来源仍保留，请稍后重试。"
        }
        fun <T> result(job: Future<T>, label: String, fallback: T): T = try { job.get() }
            catch (error: InterruptedException) { Thread.currentThread().interrupt(); throw OperationCanceledException() }
            catch (error: ExecutionException) {
                val cause = error.cause
                if (cause is Error) throw cause
                if (cause is OperationCanceledException) throw cause
                warnings += "$label 读取失败；其他来源仍保留。"
                fallback
            }
        try {
            while (systemPending || staticPending) {
                checkpoint(cancellation)
                var changed = false
                if (systemPending && systemJob!!.isDone) {
                    system = result(systemJob, "系统快捷方式", NativeShortcutSearch.Snapshot(emptyList(), "query_failed"))
                    systemPending = false; changed = true
                }
                if (staticPending && staticJob!!.isDone) {
                    statics = result(staticJob, "静态快捷方式", NativeStaticShortcuts.Scan(
                        diagnostics = NativeStaticShortcuts.Diagnostics(status = "failed")))
                    staticPending = false; changed = true
                }
                if (changed) onPreview?.invoke(snapshot(systemPending || staticPending))
                if (!systemPending && !staticPending) break
                if (System.nanoTime() >= deadline) {
                    if (systemPending) {
                        system = NativeShortcutSearch.Snapshot(emptyList(), "timeout")
                        warnings += "系统快捷方式读取超时；其他来源和已保存入口仍保留。"
                    }
                    if (staticPending) {
                        statics = NativeStaticShortcuts.Scan(diagnostics = NativeStaticShortcuts.Diagnostics(status = "timeout"))
                        warnings += "静态快捷方式读取超时；其他来源和已保存入口仍保留。"
                    }
                    break
                }
                try { Thread.sleep(12) } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt(); throw OperationCanceledException()
                }
            }
            return snapshot(false)
        } finally {
            cancel(systemLane, systemJob)
            cancel(staticLane, staticJob)
        }
    }

    private fun sorted(rows: List<Row>) = rows.sortedWith(compareBy<Row>({ when (it.item.kind) {
        "shortcut", "static_shortcut" -> 0
        "picked_shortcut" -> 1
        else -> 2
    } }, { SearchAccessPolicy.fold(it.title) }, { it.key }))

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
        staticSaved.filter { it.owner == owner }.forEach { ref ->
            val key = "system:$owner/${ref.shortcutId}"
            if (rows[key] == null) rows[key] = Row(key, ref.label, "已保存静态入口 · 执行前核验",
                NativeStaticShortcutStore.item(ref), staticRef = ref, saved = true)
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
            rows[key] = Row(key, rule.name, "已配置快捷入口",
                NativeLocalSearch.Item("configured_shortcut", rule.name, "", packageName = owner,
                    componentName = rule.targetClass, routeRuleId = rule.id).bindConfiguredRoute(rule), saved = true)
        }
        return sorted(rows.values.toList())
    }

    private fun validateRow(context: Context, row: Row): String {
        val owner = row.item.packageName.orEmpty()
        requireOwner(context, owner)
        require(row.title == row.item.title) { "快捷入口名称已改变，请刷新" }
        row.importedEntry?.let { entry ->
            require(entry.packageName == owner && row.title == entry.name && row.key == "imported:${entry.id}" &&
                row.item.kind == "configured_shortcut" && row.item.configuredRule?.let {
                    it.id == row.item.routeRuleId && it.targetClass == row.item.componentName &&
                        it.mode == row.item.configuredRouteMode && SearchImportedShortcuts.sameTarget(it, entry)
                } == true && row.systemRef == null && row.staticRef == null && row.pickedEntry == null) {
                "导入快捷入口身份不一致，请刷新"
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
        row.importedEntry?.let { SearchImportedShortcuts.save(context, it, beforeCommit); return }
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
                row.importedEntry != null -> prepareAndOpen(activity, row, valid, completed)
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
                        val prepared = SearchImportedShortcuts.prepare(app, requireNotNull(row.importedEntry))
                        val launch: () -> Unit = {
                            NativeRouteDispatch.executeInSession(activity, prepared.route,
                                { current() && prepared.stillCurrent() }) { error("导入功能不是浏览器规则") }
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
