package dev.omniflow.omniflow

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/** Explicit section-at-a-time restoration. Each icon partition stages validated immutable assets
 * before its one CAS configuration commit. A failed commit may leave unreferenced assets only. */
internal object SearchBackupStore {
    private const val FORMAT = "omniflow.search.backup"
    val titles = linkedMapOf("rules" to "搜索来源与自定义规则", "quickActions" to "快捷动作区与顺序", "apps" to "应用偏好",
        "appearance" to "主题、默认来源、搜索范围与来源图标", "display" to "键盘、字号与动效",
        "buttonIcons" to "按钮与分类图标", "iconOverrides" to "逐应用与快捷入口图标",
        "staticRefs" to "静态快捷方式引用", "pickedRefs" to "创建器快捷方式引用",
        "history" to "搜索历史", "systemRefs" to "系统快捷方式引用")
    private val legacySections = setOf("rules", "apps", "history", "systemRefs")
    data class Bundle(val sections: Map<String, String>, val assets: Map<String, ByteArray> = emptyMap())
    data class Detail(val key: String, val change: SearchImportPolicy.Change, val before: String, val after: String)
    data class Preview(val section: String, val expected: Any, val incoming: Any,
                       val mode: SearchImportPolicy.Mode, val rows: List<Detail>, val note: String,
                       val assets: Map<String, ByteArray> = emptyMap())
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
            "quickActions" -> SearchQuickActionStore.decode(raw)
            "apps" -> apps(raw)
            "history" -> history(raw)
            "systemRefs" -> references(raw)
            "appearance" -> SearchBackupPersonalization.preferences(raw)
            "display" -> SearchBackupPersonalization.display(raw)
            "buttonIcons" -> SearchButtonIconStore.decode(raw)
            "iconOverrides" -> SearchIconOverrides.decode(raw)
            "staticRefs" -> NativeStaticShortcutStore.decode(raw)
            "pickedRefs" -> SearchBackupPickedShortcuts.decode(raw)
            else -> error("不支持的备份分区")
        }
    }
    fun decode(raw: String): Bundle {
        SearchImportPolicy.checkShape(raw, SearchImportPolicy.MAX_BACKUP_BYTES)
        val root = JSONObject(raw)
        // Accept the existing Android rules export; never accept HTML prototype JSON.
        if (keys(root) == setOf("schemaVersion", "rules")) {
            val payload = NativeRouteStore.encode(NativeRouteStore.decode(raw))
            return Bundle(mapOf("rules" to payload))
        }
        val version = root.opt("version")
        require(version is Int && version in 1..3) { "不支持此备份版本" }
        require(keys(root) == if (version == 1) setOf("format", "version", "createdAt", "sections")
            else setOf("format", "version", "createdAt", "sections", "assets")) { "未知备份字段或非Search格式" }
        require(root.get("format") == FORMAT)
        SearchValuePolicy.nonNegativeLong(root.get("createdAt"), "备份时间")
        val sections = root.getJSONObject("sections")
        require(keys(sections).isNotEmpty() && keys(sections).all { it in titles })
        if (version == 1) require(keys(sections).all { it in legacySections }) { "旧版备份不能包含新版分区" }
        val decoded = titles.keys.filter { sections.has(it) }.associateWith { section ->
            val item = sections.getJSONObject(section)
            require(keys(item) == setOf("payload", "sha256"))
            val payload = item.get("payload") as? String ?: error("分区载荷必须是文本")
            SearchImportPolicy.checkShape(payload)
            require(sha(payload) == item.get("sha256")) { "分区校验失败，未写入任何数据" }
            validate(section, payload)
            payload
        }
        val assets = if (version >= 2) SearchBackupPersonalization.decodeAssets(root.getJSONObject("assets")) else emptyMap()
        SearchBackupPersonalization.requireAssets(decoded, assets)
        return Bundle(decoded, assets)
    }
    internal fun encode(bundle: Bundle, createdAt: Long = System.currentTimeMillis()): String {
        require(bundle.sections.isNotEmpty() && bundle.sections.keys.all { it in titles })
        require(createdAt >= 0)
        SearchBackupPersonalization.requireAssets(bundle.sections, bundle.assets)
        val sections = JSONObject()
        titles.keys.filter { it in bundle.sections }.forEach { section ->
            val payload = bundle.sections.getValue(section)
            SearchImportPolicy.checkShape(payload); validate(section, payload)
            sections.put(section, JSONObject().put("payload", payload).put("sha256", sha(payload)))
        }
        val version = if (bundle.sections.containsKey("quickActions") || bundle.sections["rules"]?.let {
            JSONObject(it).optInt("schemaVersion") >= 3 } == true) 3 else 2
        return JSONObject().put("format", FORMAT).put("version", version).put("createdAt", createdAt)
            .put("sections", sections).put("assets", SearchBackupPersonalization.encodeAssets(bundle.assets))
            .toString().also { SearchImportPolicy.checkShape(it, SearchImportPolicy.MAX_BACKUP_BYTES) }
    }
    fun export(context: Context, selected: Set<String>): String {
        require(selected.isNotEmpty() && selected.all { it in titles })
        fun payload(section: String): String = when (section) {
                "rules" -> synchronized(NativeRouteStore) { NativeRouteStore.encode(NativeRouteStore.loadAll(context)) }
                "quickActions" -> SearchQuickActionStore.encode(SearchQuickActionStore.read(context))
                "apps" -> JSONObject().put("version", 2).put("apps", JSONArray().apply {
                    SearchAppChoices.load(context).values.sortedBy { it.packageName }.forEach { put(SearchAppChoices.encode(it)) }
                }).toString()
                "history" -> JSONObject().put("version", 1).put("rows", JSONArray().apply {
                    SearchHistoryStore.load(context).rows.forEach {
                        put(JSONObject().put("id", it.id).put("query", it.query).put("usedAt", it.usedAt))
                    }
                }).toString()
                "appearance" -> SearchBackupPersonalization.encodePreferences(OmniUiPreferences.read(context))
                "display" -> SearchBackupPersonalization.encodeDisplay(SearchDisplayOptions.read(context))
                "buttonIcons" -> SearchButtonIconStore.encode(SearchButtonIconStore.read(context))
                "iconOverrides" -> SearchIconOverrides.encode(SearchIconOverrides.read(context))
                "staticRefs" -> NativeStaticShortcutStore.encode(NativeStaticShortcutStore.load(context))
                "pickedRefs" -> SearchBackupPickedShortcuts.export(context)
                "systemRefs" -> JSONObject().put("version", 1).put("references", JSONArray().apply {
                    NativeSystemShortcutStore.load(context).forEach {
                        put(JSONObject().put("package", it.owner).put("id", it.id).put("label", it.label))
                    }
                }).toString()
                else -> error("不支持的备份分区")
        }
        val iconSections = setOf("appearance", "buttonIcons", "iconOverrides")
        val sections = titles.keys.filter { it in selected && it !in iconSections }.associateWith(::payload).toMutableMap()
        // Same order as asset cleanup. Do not acquire unrelated stores while holding these locks.
        val assets = synchronized(OmniUiPreferences) { synchronized(SearchButtonIconStore) { synchronized(SearchIconOverrides) {
            selected.filter { it in iconSections }.forEach { sections[it] = payload(it) }
            SearchIconAssets.export(context, sections.flatMap { (key, value) ->
                SearchBackupPersonalization.iconValues(key, value)
            })
        } } }
        return encode(Bundle(sections, assets))
    }
    private fun <T> details(plan: SearchImportPolicy.Plan<T>, describe: (T) -> String): List<Detail> = plan.rows.map {
        Detail(it.key, it.change, it.before?.let(describe) ?: "不存在", describe(it.after))
    }
    private fun ruleDetail(rule: NativeRouteStore.Rule) = NativeRouteStore.encode(listOf(rule))
    private fun mapDetails(before: Map<String, String>, incoming: Map<String, String>, mode: SearchImportPolicy.Mode) =
        details(SearchImportPolicy.plan(before.entries.map { it.key to it.value },
            incoming.entries.map { it.key to it.value }, { it.first }, mode, 2048)) { it.second }
    private fun preferenceDetails(value: SearchUiPreferences): Map<String, String> = linkedMapOf(
        "theme" to value.theme.wire, "defaultRuleId" to (value.defaultRuleId ?: "自动选择"),
        "scopes.apps" to value.scopes.apps.toString(), "scopes.contacts" to value.scopes.contacts.toString(),
        "scopes.calendar" to value.scopes.calendar.toString(), "scopes.content" to value.scopes.content.toString(),
        "scopes.memos" to value.scopes.memos.toString(), "scopes.todos" to value.scopes.todos.toString(),
        "showSourceLabels" to value.showSourceLabels.toString()
    ) + value.sourceIcons.mapKeys { "sourceIcon:${it.key}" }
    private fun displayDetails(value: SearchDisplayOptions) = mapOf("keyboard" to value.keyboard.toString(),
        "material" to value.material, "textScale" to value.textScale.toString(), "reduceMotion" to value.reduceMotion.toString())
    private const val ASSET_NOTE = "图片随本分区先校验再保存，文字图标保留内容和样式；失败时保留旧图片，配置写入或回滚未确认会明确提示重新核对。未安装的图标包/应用图标使用默认回退；安装后可重新解析。"
    fun preview(context: Context, bundle: Bundle, section: String, mode: SearchImportPolicy.Mode): Preview {
        val payload = bundle.sections[section] ?: error("备份没有此分区")
        validate(section, payload)
        val ids = SearchBackupPersonalization.assetIds(SearchBackupPersonalization.iconValues(section, payload))
        val assets = bundle.assets.filterKeys { it in ids }
        require(assets.keys == ids) { "此分区缺少图片资产，未写入任何数据" }
        SearchIconAssets.validateBundle(assets)
        return when (section) {
            "quickActions" -> {
                val before = SearchQuickActionStore.read(context); val incoming = SearchQuickActionStore.decode(payload)
                SearchQuickActionStore.merge(before, incoming, mode)
                val plan = SearchImportPolicy.plan(before, incoming, { it.id }, mode, SearchQuickActionStore.LIMIT)
                val rows = plan.rows.mapIndexed { index, row ->
                    val oldIndex = before.indexOfFirst { it.id == row.key }
                    val change = if (row.change == SearchImportPolicy.Change.SAME && oldIndex != index)
                        SearchImportPolicy.Change.CONFLICT else row.change
                    Detail(row.key, change, row.before?.let { "第${oldIndex + 1}项：" + SearchQuickActionStore.encode(listOf(it)) } ?: "不存在",
                        "第${index + 1}项：" + SearchQuickActionStore.encode(listOf(row.after)))
                }
                Preview(section, before, incoming, mode, rows,
                    "仅恢复动作引用和顺序，不执行动作。建议先恢复来源及快捷方式；缺少目标时保留引用并在点击时提示。替换模式按备份顺序排列，再保留其他本机动作；保留模式只追加新动作。图标请另恢复逐项图标分区。")
            }
            "appearance" -> {
                val before = OmniUiPreferences.read(context)
                val incoming = SearchBackupPersonalization.preferences(payload)
                SearchBackupPersonalization.validateSourceDependencies(context,
                    SearchBackupPersonalization.mergePreferences(before, incoming, mode))
                Preview(section, before, incoming, mode, mapDetails(preferenceDetails(before), preferenceDetails(incoming), mode),
                    "先恢复来源规则，再恢复本分区。保留模式仅补充来源图标；替换模式覆盖本分区的主题、默认来源、范围及标签选项，不删除其他来源图标。搜索范围开关不授予联系人、日历或内容读取权限。$ASSET_NOTE", assets)
            }
            "display" -> {
                val before = SearchDisplayOptions.read(context); val incoming = SearchBackupPersonalization.display(payload)
                Preview(section, before, incoming, mode, mapDetails(displayDetails(before), displayDetails(incoming), mode),
                    "替换模式更新键盘、材质、字号和减少动效；保留模式保留本机显示设置。")
            }
            "buttonIcons", "iconOverrides" -> {
                val before = if (section == "buttonIcons") SearchButtonIconStore.read(context) else SearchIconOverrides.read(context)
                val incoming = if (section == "buttonIcons") SearchButtonIconStore.decode(payload) else SearchIconOverrides.decode(payload)
                Preview(section, before, incoming, mode, mapDetails(before, incoming, mode),
                    "按对象身份合并，不删除备份以外的图标。逐对象图标在对应应用/入口尚未恢复时暂不显示，恢复入口后生效，不会创建或启动入口。$ASSET_NOTE", assets)
            }
            "staticRefs" -> {
                val before = NativeStaticShortcutStore.load(context); val incoming = NativeStaticShortcutStore.decode(payload)
                val plan = SearchImportPolicy.plan(before, incoming, { it.key }, mode, StaticShortcutPolicy.MAX_SELECTED)
                Preview(section, before, incoming, mode, details(plan) { NativeStaticShortcutStore.encodeRef(it) },
                    "只保存引用。新增或变化的入口须在本机逐项复验签名、应用版本、声明及目标；跨设备或应用变化后可能需要重新扫描添加。任何一项不能复验，本分区全部不写入；不恢复可信标志、不启动入口。")
            }
            "pickedRefs" -> {
                val before = NativePickedShortcutStore.load(context); val incoming = SearchBackupPickedShortcuts.decode(payload)
                val plan = SearchImportPolicy.plan(before, incoming.map { it.entry }, { it.id }, mode, 64)
                Preview(section, before, incoming, mode, details(plan) { "${it.label} / ${it.owner}\n${it.intentUri}" },
                    "保存应用创建器返回的可恢复Intent，文件可能含个人参数。新增或变化入口必须核对本机应用签名、公开目标及既有权限；缺应用、签名或不可用目标会拒绝整个分区，请在本机重新添加。绝不恢复URI授权、系统权限或固定回执。")
            }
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
            "quickActions" -> synchronized(SearchQuickActionStore) {
                val before = SearchQuickActionStore.read(context)
                SearchImportPolicy.requireUnchanged(preview.expected, before)
                val merged = SearchQuickActionStore.merge(before, preview.incoming as List<SearchQuickActionStore.Entry>, preview.mode)
                SearchBackupTransaction.commit(before, merged, { SearchQuickActionStore.read(context) },
                    { SearchQuickActionStore.replace(context, SearchQuickActionStore.read(context), it) })
            }
            "appearance" -> synchronized(NativeRouteStore) { synchronized(OmniUiPreferences) {
                val before = OmniUiPreferences.read(context)
                SearchImportPolicy.requireUnchanged(preview.expected, before)
                val incoming = preview.incoming as SearchUiPreferences
                val merged = SearchBackupPersonalization.mergePreferences(before, incoming, preview.mode)
                SearchBackupPersonalization.encodePreferences(merged)
                SearchBackupPersonalization.validateSourceDependencies(context, merged)
                stageAssets(context, preview, incoming.sourceIcons.values)
                SearchBackupTransaction.commit(before, merged, { OmniUiPreferences.read(context) },
                    { OmniUiPreferences.write(context, it) })
            } }
            "display" -> synchronized(SearchDisplayOptions) {
                val before = SearchDisplayOptions.read(context)
                SearchImportPolicy.requireUnchanged(preview.expected, before)
                val next = if (preview.mode == SearchImportPolicy.Mode.REPLACE_CONFLICTS) preview.incoming as SearchDisplayOptions else before
                SearchBackupTransaction.commit(before, next, { SearchDisplayOptions.read(context) },
                    { value -> SearchDisplayOptions.update(context) { value } })
            }
            "buttonIcons" -> synchronized(SearchButtonIconStore) {
                val before = SearchButtonIconStore.read(context)
                SearchImportPolicy.requireUnchanged(preview.expected, before)
                val incoming = preview.incoming as Map<String, String>
                val merged = SearchBackupPersonalization.mergeIcons(before, incoming, preview.mode)
                SearchButtonIconStore.encode(merged)
                stageAssets(context, preview, incoming.values)
                SearchButtonIconStore.replace(context, before, merged)
            }
            "iconOverrides" -> synchronized(SearchIconOverrides) {
                val before = SearchIconOverrides.read(context)
                SearchImportPolicy.requireUnchanged(preview.expected, before)
                val incoming = preview.incoming as Map<String, String>
                val merged = SearchBackupPersonalization.mergeIcons(before, incoming, preview.mode)
                SearchIconOverrides.encode(merged)
                stageAssets(context, preview, incoming.values)
                SearchIconOverrides.replace(context, before, merged)
            }
            "staticRefs" -> NativeStaticShortcutStore.importReferences(context,
                preview.expected as List<StaticShortcutPolicy.Ref>, preview.incoming as List<StaticShortcutPolicy.Ref>, preview.mode)
            "pickedRefs" -> SearchBackupPickedShortcuts.apply(context,
                preview.expected as List<NativePickedShortcutStore.Entry>, preview.incoming as List<SearchBackupPickedShortcuts.Ref>, preview.mode)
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
                SearchBackupTransaction.commit(before, merged, { NativeRouteStore.loadAll(context) },
                    { NativeRouteStore.save(context, it) })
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
    private fun stageAssets(context: Context, preview: Preview, values: Collection<String>) {
        require(SearchBackupPersonalization.assetIds(values) == preview.assets.keys) { "图片资产与本次预览不一致，请重新读取备份" }
        // Asset files are immutable/content-addressed. No cleanup in this transaction: a failed
        // config CAS or interrupted staging cannot remove anything referenced by existing state.
        SearchIconAssets.restore(context, preview.assets)
    }
}
