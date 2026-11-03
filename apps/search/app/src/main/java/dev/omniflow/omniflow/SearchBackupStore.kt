package dev.omniflow.omniflow

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/** Explicit section-at-a-time restoration. No cross-store transaction, grants or automatic execution. */
internal object SearchBackupStore {
    private const val FORMAT = "omniflow.search.backup"
    val titles = linkedMapOf("rules" to "搜索来源与自定义规则", "apps" to "应用偏好",
        "history" to "搜索历史", "systemRefs" to "系统快捷方式引用")
    data class Bundle(val sections: Map<String, String>)
    data class Detail(val key: String, val change: SearchImportPolicy.Change, val before: String, val after: String)
    data class Preview(val section: String, val expected: Any, val incoming: Any,
                       val mode: SearchImportPolicy.Mode, val rows: List<Detail>, val note: String)
    private fun keys(json: JSONObject) = json.keys().asSequence().toSet()
    private fun sha(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it.toInt() and 255) }
    private fun array(raw: String, field: String, appSchema: Boolean = false): JSONArray {
        SearchImportPolicy.checkShape(raw)
        val root = JSONObject(raw)
        require(keys(root) == setOf("version", field)) { "分区含未知字段" }
        if (appSchema) SearchPersonalPolicy.appSchema(root.get("version"))
        else SearchValuePolicy.versionOne(root.get("version"))
        return root.getJSONArray(field)
    }
    private fun apps(raw: String): List<SearchPersonalPolicy.AppChoice> {
        val values = array(raw, "apps", appSchema = true)
        require(values.length() <= SearchPersonalPolicy.MAX_APP_CHOICES)
        return (0 until values.length()).map { i ->
            val value = values.getJSONObject(i)
            require(keys(value) in setOf(setOf("package", "label", "alias", "pinned", "hidden"),
                setOf("package", "label", "alias", "pinned", "hidden", "hideShortcuts"))) { "应用偏好字段无效" }
            SearchAppChoices.decode(value)
        }.also { require(it.distinctBy { value -> value.packageName }.size == it.size) { "应用偏好含重复身份" } }
    }
    private fun history(raw: String): List<SearchPersonalPolicy.HistoryEntry> {
        val values = array(raw, "rows")
        require(values.length() <= SearchPersonalPolicy.MAX_HISTORY)
        return (0 until values.length()).map { i ->
            val row = values.getJSONObject(i)
            require(keys(row) == setOf("id", "query", "usedAt")) { "历史字段无效" }
            SearchPersonalPolicy.HistoryEntry(SearchValuePolicy.uuid(row.get("id")),
                SearchValuePolicy.text(row.get("query"), "历史查询", 160),
                SearchValuePolicy.nonNegativeLong(row.get("usedAt"), "历史时间"))
        }.also { require(it.distinctBy { value -> value.id }.size == it.size) { "历史含重复身份" } }
    }
    private fun references(raw: String): List<NativeSystemShortcutStore.Ref> {
        val values = array(raw, "references")
        require(values.length() <= 128)
        return (0 until values.length()).map { i ->
            val row = values.getJSONObject(i)
            require(keys(row) == setOf("package", "id", "label")) { "不能从备份恢复系统固定回执、签名或权限" }
            NativeSystemShortcutStore.Ref(SearchValuePolicy.text(row.get("package"), "包名", 255),
                SearchValuePolicy.text(row.get("id"), "入口ID", 1024),
                SearchValuePolicy.text(row.get("label"), "入口名称", 200)).also {
                require(Regex("[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+").matches(it.owner)) { "引用包名无效" }
            }
        }.also { require(it.distinctBy { value -> value.key }.size == it.size) { "系统引用含重复身份" } }
    }
    private fun validate(section: String, raw: String) {
        when (section) {
            "rules" -> { SearchImportPolicy.checkShape(raw); NativeRouteStore.decode(raw) }
            "apps" -> apps(raw)
            "history" -> history(raw)
            "systemRefs" -> references(raw)
            else -> error("不支持的备份分区")
        }
    }
    fun decode(raw: String): Bundle {
        SearchImportPolicy.checkShape(raw)
        val root = JSONObject(raw)
        // Accept the existing Android rules export; never accept HTML prototype JSON.
        if (keys(root) == setOf("schemaVersion", "rules")) {
            val payload = NativeRouteStore.encode(NativeRouteStore.decode(raw))
            return Bundle(mapOf("rules" to payload))
        }
        require(keys(root) == setOf("format", "version", "createdAt", "sections")) { "未知备份字段或非Search格式" }
        require(root.get("format") == FORMAT)
        SearchValuePolicy.versionOne(root.get("version"))
        SearchValuePolicy.nonNegativeLong(root.get("createdAt"), "备份时间")
        val sections = root.getJSONObject("sections")
        require(keys(sections).isNotEmpty() && keys(sections).all { it in titles })
        val decoded = titles.keys.filter { sections.has(it) }.associateWith { section ->
            val item = sections.getJSONObject(section)
            require(keys(item) == setOf("payload", "sha256"))
            val payload = item.get("payload") as? String ?: error("分区载荷必须是文本")
            require(sha(payload) == item.get("sha256")) { "分区校验失败，未写入任何数据" }
            validate(section, payload)
            payload
        }
        return Bundle(decoded)
    }
    fun export(context: Context, selected: Set<String>): String {
        require(selected.isNotEmpty() && selected.all { it in titles })
        val sections = JSONObject()
        titles.keys.filter { it in selected }.forEach { section ->
            val payload = when (section) {
                "rules" -> synchronized(NativeRouteStore) { NativeRouteStore.encode(NativeRouteStore.loadAll(context)) }
                "apps" -> JSONObject().put("version", 2).put("apps", JSONArray().apply {
                    SearchAppChoices.load(context).values.sortedBy { it.packageName }.forEach { put(SearchAppChoices.encode(it)) }
                }).toString()
                "history" -> JSONObject().put("version", 1).put("rows", JSONArray().apply {
                    SearchHistoryStore.load(context).rows.forEach {
                        put(JSONObject().put("id", it.id).put("query", it.query).put("usedAt", it.usedAt))
                    }
                }).toString()
                else -> JSONObject().put("version", 1).put("references", JSONArray().apply {
                    NativeSystemShortcutStore.load(context).forEach {
                        put(JSONObject().put("package", it.owner).put("id", it.id).put("label", it.label))
                    }
                }).toString()
            }
            validate(section, payload)
            sections.put(section, JSONObject().put("payload", payload).put("sha256", sha(payload)))
        }
        return JSONObject().put("format", FORMAT).put("version", 1).put("createdAt", System.currentTimeMillis())
            .put("sections", sections).toString().also { SearchImportPolicy.checkShape(it) }
    }
    private fun <T> details(plan: SearchImportPolicy.Plan<T>, describe: (T) -> String): List<Detail> = plan.rows.map {
        Detail(it.key, it.change, it.before?.let(describe) ?: "不存在", describe(it.after))
    }
    private fun ruleDetail(rule: NativeRouteStore.Rule) = NativeRouteStore.encode(listOf(rule))
    fun preview(context: Context, bundle: Bundle, section: String, mode: SearchImportPolicy.Mode): Preview {
        val payload = bundle.sections[section] ?: error("备份没有此分区")
        return when (section) {
            "rules" -> {
                val before = NativeRouteStore.loadAll(context); val incoming = NativeRouteStore.decode(payload)
                val plan = SearchImportPolicy.plan(before, incoming, { it.id }, mode, 200)
                NativeRouteStore.validateAll(plan.merged)
                Preview(section, before, incoming, mode, details(plan, ::ruleDetail),
                    "合并保留现有顺序，不删除其他规则。别名冲突会拒绝；当前默认来源的完整配置不能被本次导入改变。")
            }
            "apps" -> {
                val before = SearchAppChoices.load(context); val incoming = apps(payload)
                val plan = SearchImportPolicy.plan(before.values.toList(), incoming, { it.packageName }, mode, 256)
                Preview(section, before, incoming, mode, details(plan) { SearchAppChoices.encode(it).toString() },
                    "导入会影响别名、置顶及隐藏范围，请检查冲突详情。可同时隐藏首页/结果中的快捷入口；发现和管理页仍保留。旧备份没有扩展隐藏选项，替换冲突前请核对。")
            }
            "systemRefs" -> {
                val before = NativeSystemShortcutStore.load(context); val incoming = references(payload)
                val plan = SearchImportPolicy.plan(before, incoming, { it.key }, mode, 128)
                Preview(section, before, incoming, mode, details(plan) { "${it.owner} / ${it.id} / ${it.label}" },
                    "只恢复引用，不导入固定回执、不申请权限、不启动目标。新增/变化入口必须在此设备逐项通过系统复验，否则本分区不写入。")
            }
            else -> {
                require(section == "history")
                val before = SearchHistoryStore.load(context); val incoming = history(payload)
                val retained = SearchPersonalPolicy.trimHistory(incoming, System.currentTimeMillis())
                val additions = SearchPersonalPolicy.historyImportAdditions(before.rows, retained, System.currentTimeMillis())
                val accepted = retained.filter { row -> before.rows.any {
                    SearchPersonalPolicy.fold(it.query) == SearchPersonalPolicy.fold(row.query)
                } } + additions
                val plan = SearchImportPolicy.plan(before.rows, accepted, { SearchPersonalPolicy.fold(it.query) },
                    SearchImportPolicy.Mode.KEEP_CURRENT, 100)
                Preview(section, before, retained, SearchImportPolicy.Mode.KEEP_CURRENT,
                    details(plan) { "${it.query} · ${it.usedAt}" },
                    "仅合并历史，重复词保留本机记录，不挤掉现有历史；最多100条/30天。无效/过期过滤${incoming.size - retained.size}条，容量限制跳过${retained.size - accepted.size}条。" +
                        if (before.enabled) "导入不提交查询。" else "历史目前关闭，确认导入会被拒绝；请先主动启用后重做预览。")
            }
        }
    }
    @Suppress("UNCHECKED_CAST")
    fun apply(context: Context, preview: Preview) {
        when (preview.section) {
            "rules" -> synchronized(NativeRouteStore) { synchronized(OmniUiPreferences) {
                val before = NativeRouteStore.loadAll(context)
                SearchImportPolicy.requireUnchanged(preview.expected, before)
                val merged = SearchImportPolicy.plan(before, preview.incoming as List<NativeRouteStore.Rule>,
                    { it.id }, preview.mode, 200).merged
                val prefs = OmniUiPreferences.read(context)
                fun defaultId(rules: List<NativeRouteStore.Rule>) = SearchSourcePolicy.defaultId(prefs.defaultRuleId,
                    rules.map { SearchSourcePolicy.Entry(it.id, it.actionType, it.entryType, it.enabled) })
                val oldId = defaultId(before); val newId = defaultId(merged)
                val oldDefault = before.firstOrNull { it.id == oldId }
                val newDefault = merged.firstOrNull { it.id == newId }
                require(oldId == newId && oldDefault == newDefault) {
                    "导入将改变当前默认来源；请先在来源管理中明确选择其他默认，再重新预览"
                }
                NativeRouteStore.save(context, merged)
                check(NativeRouteStore.loadAll(context) == merged) { "规则写入回读未确认，请重新核对" }
            } }
            "apps" -> SearchAppChoices.importChoices(context,
                preview.expected as Map<String, SearchPersonalPolicy.AppChoice>,
                preview.incoming as List<SearchPersonalPolicy.AppChoice>, preview.mode)
            "history" -> SearchHistoryStore.importRows(context, preview.expected as SearchHistoryStore.Snapshot,
                preview.incoming as List<SearchPersonalPolicy.HistoryEntry>)
            "systemRefs" -> NativeSystemShortcutStore.importReferences(context,
                preview.expected as List<NativeSystemShortcutStore.Ref>,
                preview.incoming as List<NativeSystemShortcutStore.Ref>, preview.mode)
            else -> error("不支持的恢复分区")
        }
    }
}
