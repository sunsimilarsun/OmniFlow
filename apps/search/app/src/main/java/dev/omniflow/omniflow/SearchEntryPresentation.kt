package dev.omniflow.omniflow

import android.content.Context

/** One display projection over existing authorities. There is deliberately no new entry database. */
internal object SearchEntryPresentation {
    data class Row(val key: String, val name: String, val kind: String, val origin: String,
                   val owner: String, val enabled: Boolean,
                   val rule: NativeRouteStore.Rule? = null,
                   val picked: NativePickedShortcutStore.Entry? = null,
                   val staticRef: StaticShortcutPolicy.Ref? = null,
                   val systemRef: NativeSystemShortcutStore.Ref? = null) {
        val fields get() = listOf(name, owner, rule?.alias.orEmpty(), origin)
        val kindLabel get() = if (rule?.manualSearchPage == true) rule.searchPageLabel
            else SearchProductPolicy.kinds.first { it.first == kind }.second
        val stateLabel get() = when {
            !enabled -> "已停用"
            systemRef != null -> "已添加 · 打开时核验系统访问资格"
            staticRef != null -> "已保存 · 执行前复验"
            picked != null -> "已保存 · 执行前校验"
            kind == SearchProductPolicy.WEB -> "已配置"
            else -> "配置有效 · 实际功能待验证"
        }
    }
    data class Snapshot(val prefs: SearchUiPreferences, val options: SearchDisplayOptions,
                        val rules: List<NativeRouteStore.Rule>, val rows: List<Row>, val warnings: List<String>) {
        val defaultId get() = prefs.defaultRuleId ?: SearchSourcePolicy.defaultId(null, rules.map {
            SearchSourcePolicy.Entry(it.id, it.actionType, it.entryType, it.enabled)
        })
    }
    fun load(context: Context): Snapshot {
        val prefs = OmniUiPreferences.read(context)
        val warnings = mutableListOf<String>()
        val options = runCatching { SearchDisplayOptions.read(context) }.getOrElse {
            warnings += "外观偏好读取失败，暂用高对比样式；原记录未覆盖。"
            SearchDisplayOptions(keyboard = false, material = "highcontrast")
        }
        val rules = runCatching { NativeRouteStore.loadAll(context) }.getOrElse {
            warnings += "搜索规则读取失败，未覆盖原数据；请进入高级管理恢复。"; emptyList()
        }
        val rows = rules.map { r -> Row(SearchProductPolicy.routeKey(r.id), r.name,
            SearchProductPolicy.kind(r.actionType, r.entryType),
            if (r.actionType == "app_search") "应用搜索配置" else if (r.acceptsQuery) "网页规则" else "直达规则",
            r.packageName.orEmpty(), r.enabled, rule = r) }.toMutableList()
        runCatching { NativePickedShortcutStore.load(context) }.onSuccess { entries ->
            rows += entries.map { r -> Row(SearchProductPolicy.pickedKey(r.id), r.label,
                SearchProductPolicy.ACTION, "应用提供", r.owner, true, picked = r) }
        }.onFailure { warnings += "应用提供的入口读取失败；其他来源仍保留，原数据未覆盖。" }
        runCatching { NativeStaticShortcutStore.load(context) }.onSuccess { entries ->
            rows += entries.map { r -> Row(SearchProductPolicy.staticKey(r.key), r.label,
                SearchProductPolicy.ACTION, "应用静态声明", r.owner, true, staticRef = r) }
        }.onFailure { warnings += "静态入口引用读取失败；其他来源仍保留，原数据未覆盖。" }
        runCatching { NativeSystemShortcutStore.load(context) }.onSuccess { entries ->
            rows += entries.map { ref -> Row(ref.key, ref.label, SearchProductPolicy.ACTION,
                "系统快捷方式", ref.owner, true, systemRef = ref) }
        }.onFailure { warnings += "已添加的系统快捷方式读取失败，请重新进入清单查看。" }
        return Snapshot(prefs, options, rules, rows, warnings)
    }
    /** Never save a stale whole list over changes made by the discovery/editor screen. */
    fun replace(context: Context, expected: NativeRouteStore.Rule?, replacement: NativeRouteStore.Rule) {
        NativeRouteStore.update(context) { latest ->
            val updated = if (expected == null) {
                require(latest.none { it.id == replacement.id }) { "该新入口已经保存，请刷新核对" }
                latest + replacement
            } else {
                require(replacement.id == expected.id) { "编辑不能改变入口身份" }
                require(latest.firstOrNull { it.id == expected.id } == expected) { "入口已变化，请刷新后重新编辑" }
                latest.map { if (it.id == expected.id) replacement else it }
            }
            NativeRouteStore.validateAll(updated)
            preserveImplicitDefault(context, latest)
            updated
        }
    }
    /** Preserve the same effective target before mutating rules. A failed rule write
     * can only leave the old target explicitly pinned, never select a new provider.
     * The current explicit preference always wins over a concurrently changed default. */
    private fun preserveImplicitDefault(context: Context, before: List<NativeRouteStore.Rule>) {
        OmniUiPreferences.update(context) { prefs ->
            val effective = SearchSourcePolicy.defaultId(prefs.defaultRuleId, before.map {
                SearchSourcePolicy.Entry(it.id, it.actionType, it.entryType, it.enabled)
            })
            prefs.copy(defaultRuleId = SearchProductPolicy.preservedDefault(prefs.defaultRuleId, effective))
        }
    }
    fun remove(context: Context, row: Row) {
        when {
            row.rule != null -> NativeRouteStore.update(context) { latest ->
                require(latest.firstOrNull { it.id == row.rule.id } == row.rule) { "入口已变化，请刷新后重新确认" }
                val updated = latest.filterNot { it.id == row.rule.id }
                NativeRouteStore.validateAll(updated)
                preserveImplicitDefault(context, latest)
                updated
            }
            row.picked != null -> NativePickedShortcutStore.delete(context, row.picked.id, row.picked)
            row.staticRef != null -> NativeStaticShortcutStore.remove(context, row.staticRef)
            row.systemRef != null -> NativeSystemShortcutStore.remove(context, row.systemRef)
        }
        // Do not silently change a default ID. A removed default remains visibly unavailable.
    }
    fun move(context: Context, expectedOrder: List<NativeRouteStore.Rule>, id: String, delta: Int) {
        NativeRouteStore.update(context) { latest ->
            require(latest == expectedOrder) { "入口列表已变化，请刷新后重新排序" }
            val i = latest.indexOfFirst { it.id == id }; val j = i + delta
            require(i >= 0 && j in latest.indices) { "已到列表边界" }
            preserveImplicitDefault(context, latest)
            latest.toMutableList().apply { val moved = removeAt(i); add(j, moved) }
        }
    }
}
