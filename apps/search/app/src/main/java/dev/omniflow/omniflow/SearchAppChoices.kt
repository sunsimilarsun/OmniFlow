package dev.omniflow.omniflow

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.content.Context
import android.os.CancellationSignal
import android.os.OperationCanceledException
import org.json.JSONArray
import org.json.JSONObject

/** User overrides, not a second installed-app index or a second route database. */
internal object SearchAppChoices {
    private const val FILE = "search_app_choices_v1.json"
    @Volatile private var revision = 0L
    fun encode(choice: SearchPersonalPolicy.AppChoice): JSONObject = JSONObject()
        .put("package", choice.packageName).put("label", choice.label).put("alias", choice.alias)
        .put("pinned", choice.pinned).put("hidden", choice.hidden).put("hideShortcuts", choice.hideShortcuts)
    fun decode(value: JSONObject): SearchPersonalPolicy.AppChoice = SearchPersonalPolicy.AppChoice(
        SearchValuePolicy.text(value.get("package"), "应用包名", 255),
        SearchValuePolicy.text(value.get("label"), "应用名称", 200),
        SearchValuePolicy.text(value.get("alias"), "应用别名", 80, allowBlank = true),
        value.get("pinned") as? Boolean ?: error("置顶状态格式无效"),
        value.get("hidden") as? Boolean ?: error("隐藏状态格式无效"),
        if (!value.has("hideShortcuts")) false else value.get("hideShortcuts") as? Boolean
            ?: error("快捷入口隐藏状态格式无效")
    ).also { choice ->
        require(value.keys().asSequence().toSet() in setOf(
            setOf("package", "label", "alias", "pinned", "hidden"),
            setOf("package", "label", "alias", "pinned", "hidden", "hideShortcuts"))) { "应用偏好字段无效" }
        SearchPersonalPolicy.validate(choice)
    }

    @Synchronized fun load(context: Context): Map<String, SearchPersonalPolicy.AppChoice> {
        val raw = SearchAtomicFile.read(context, FILE) ?: return emptyMap()
        val json = JSONObject(raw)
        SearchPersonalPolicy.appSchema(json.get("version"))
        require(json.keys().asSequence().toSet() == setOf("version", "apps")) { "应用偏好含未知字段" }
        val rows = json.getJSONArray("apps")
        require(rows.length() <= SearchPersonalPolicy.MAX_APP_CHOICES) { "应用偏好条数异常" }
        val values = (0 until rows.length()).map { decode(rows.getJSONObject(it)) }
        require(values.distinctBy { it.packageName }.size == values.size) { "应用偏好含重复包名" }
        return values.associateBy { it.packageName }
    }
    private fun write(context: Context, entries: Map<String, SearchPersonalPolicy.AppChoice>) {
        val rows = JSONArray()
        entries.toSortedMap().values.forEach { rows.put(encode(it)) }
        SearchAtomicFile.write(context, FILE, JSONObject().put("version", 2).put("apps", rows).toString())
    }
    @Synchronized fun update(context: Context, expected: SearchPersonalPolicy.AppChoice?,
                             choice: SearchPersonalPolicy.AppChoice): Map<String, SearchPersonalPolicy.AppChoice> {
        val current = load(context)
        val updated = SearchPersonalPolicy.applyChoice(current, expected, choice)
        write(context, updated)
        revision++
        return updated
    }
    @Synchronized fun importChoices(context: Context, expected: Map<String, SearchPersonalPolicy.AppChoice>,
                                     incoming: List<SearchPersonalPolicy.AppChoice>, mode: SearchImportPolicy.Mode) {
        val current = load(context)
        SearchImportPolicy.requireUnchanged(expected, current)
        incoming.forEach(SearchPersonalPolicy::validate)
        val plan = SearchImportPolicy.plan(current.values.toList(), incoming, { it.packageName }, mode,
            SearchPersonalPolicy.MAX_APP_CHOICES)
        // Preserve explicitly imported defaults as rows, not as deletion of unrelated preferences.
        write(context, plan.merged.associateBy { it.packageName })
        revision++
    }

    /** A hidden override must also protect already-rendered cards and queued launches. */
    fun openAsync(activity: Activity, item: NativeLocalSearch.Item,
                  currentSession: () -> Boolean, completed: (Result<Unit>) -> Unit) {
        val app = activity.applicationContext
        val ui = Handler(Looper.getMainLooper())
        val job = SearchAsyncWorker.submit {
            val result = runCatching {
                synchronized(this) {
                    require(item.kind == "app" && item.packageName != null) { "应用目标无效" }
                    require(load(app)[item.packageName]?.hidden != true) { "此应用已隐藏，请从应用偏好恢复显示" }
                    revision
                }
            }
            ui.post {
                if (!currentSession() || !SearchShortcutHost.isVisible(activity)) return@post
                result.onSuccess { expectedRevision ->
                    NativeStaticShortcutStore.openAsync(activity, item,
                        { currentSession() && revision == expectedRevision }, completed)
                }.onFailure { completed(Result.failure(it)) }
            }
        }
        if (job == null) completed(Result.failure(IllegalStateException("应用入口正在处理，请重试")))
    }

    /** Only the Search surface uses this gate; management remains available for recovery.
     * The downstream launch must evaluate the supplied guard immediately before dispatch.
     */
    fun withVisibleShortcut(activity: Activity, item: NativeLocalSearch.Item, currentSession: () -> Boolean,
                            action: (() -> Boolean) -> Unit, failed: (Throwable) -> Unit) {
        val app = activity.applicationContext
        val ui = Handler(Looper.getMainLooper())
        val job = SearchAsyncWorker.submit {
            val check = runCatching {
                synchronized(this) {
                    require(SearchPersonalPolicy.shortcutKind(item.kind)) { "不是快捷入口" }
                    require(SearchPersonalPolicy.visible(load(app)[item.packageName], item.kind)) {
                        "此应用的快捷入口已从搜索隐藏；可在应用偏好中恢复"
                    }
                    revision
                }
            }
            ui.post {
                if (!currentSession() || !SearchShortcutHost.isVisible(activity)) return@post
                check.onSuccess { expected ->
                    val valid = { currentSession() && revision == expected && SearchShortcutHost.isVisible(activity) }
                    if (valid()) action(valid) else failed(IllegalStateException("应用偏好已改变，请重新选择"))
                }.onFailure(failed)
            }
        }
        if (job == null) failed(IllegalStateException("入口正在处理，请重试"))
    }

    /** Recheck a selected standard destination off the UI thread, including current privacy policy. */
    fun withVisibleAppSearch(activity: Activity, endpoint: NativeLocalSearch.AppSearchEndpoint,
                             currentSession: () -> Boolean, action: (() -> Boolean) -> Unit,
                             failed: (Throwable) -> Unit) {
        val app = activity.applicationContext
        val ui = Handler(Looper.getMainLooper())
        val job = SearchAsyncWorker.submit {
            val check = runCatching {
                val expected = synchronized(this) {
                    require(OmniUiPreferences.read(app).scopes.apps) { "应用搜索已关闭" }
                    require(SearchPersonalPolicy.visible(load(app)[endpoint.packageName], "app")) {
                        "此应用已隐藏，未发送搜索内容"
                    }
                    revision
                }
                require(NativeAppSearchDiscovery.isAvailable(app, endpoint.packageName, endpoint.className)) {
                    "此应用的公开搜索入口已失效或当前无权访问"
                }
                expected
            }
            ui.post {
                if (!currentSession() || !SearchShortcutHost.isVisible(activity)) return@post
                check.onSuccess { expected ->
                    val valid = { currentSession() && revision == expected && OmniUiPreferences.peek().scopes.apps &&
                        SearchShortcutHost.isVisible(activity) }
                    if (valid()) action(valid) else failed(IllegalStateException("应用偏好已改变，请重新选择"))
                }.onFailure(failed)
            }
        }
        if (job == null) failed(IllegalStateException("搜索入口正在处理，请重试"))
    }

    /** Only explicitly customized targets are resolved; never enumerate all apps on each input. */
    fun candidates(context: Context, choices: Collection<SearchPersonalPolicy.AppChoice>, query: String?,
                   cancellation: CancellationSignal? = null): List<NativeLocalSearch.Item> = choices.asSequence()
        .filter { !it.hidden && (if (query == null) it.pinned else SearchPersonalPolicy.aliasMatches(it, query)) }
        .sortedWith(compareBy<SearchPersonalPolicy.AppChoice>({ SearchPersonalPolicy.fold(it.label) }, { it.packageName }))
        .mapNotNull { choice ->
            cancellation?.throwIfCanceled()
            if (Thread.currentThread().isInterrupted) throw OperationCanceledException()
            val launch = runCatching { context.packageManager.getLaunchIntentForPackage(choice.packageName) }
                .getOrNull() ?: return@mapNotNull null
            val component = launch.component ?: return@mapNotNull null
            if (component.packageName != choice.packageName) return@mapNotNull null
            val info = runCatching { context.packageManager.getApplicationInfo(choice.packageName, 0) }.getOrNull()
                ?: return@mapNotNull null
            if (!info.enabled) return@mapNotNull null
            val title = runCatching { info.loadLabel(context.packageManager).toString().take(200) }
                .getOrDefault(choice.label).ifBlank { choice.label }
            NativeLocalSearch.Item("app", title,
                if (choice.alias.isBlank()) choice.packageName else "别名：${choice.alias} · ${choice.packageName}",
                packageName = choice.packageName, componentName = component.className, rank = 5)
        }.take(if (query == null) 8 else 56).toList()
}
