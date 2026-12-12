package dev.omniflow.omniflow

import android.content.ComponentName
import android.content.Intent
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.Locale

/** Pure bounded conversion. No Context, provider access, persistence, or dispatch. */
internal object SearchAdvancedActionImport {
    data class Row(val source: String, val name: String, val rule: NativeRouteStore.Rule?,
                   val reason: String? = null, val notes: List<String> = emptyList(), val duplicate: Boolean = false)
    data class Preview(val rows: List<Row>, val notes: List<String>)

    fun preview(raw: String, current: List<NativeRouteStore.Rule>, isBrowser: (String) -> Boolean = { false }): Preview {
        SearchImportPolicy.checkShape(raw)
        requireStrictEscapes(raw)
        val root = JSONObject(raw)
        val rows: List<Row>
        val notes: List<String>
        if (root.has("schemaVersion")) {
            rows = NativeRouteStore.decode(raw).map { Row("Search规则", it.name, it,
                notes = if (it.shellLaunch?.root == true) listOf("此规则请求Root；导入不执行，启动时仍受设备授权约束") else emptyList()) }
            notes = listOf("原生规则保留字段；只添加勾选的非重复目标，不覆盖现有规则。")
        } else {
            require(root.opt("version") is Int && root.getInt("version") == 3) { "仅支持Search规则或SearchEVO v3配置" }
            require(root.has("search") || root.has("shortcut")) { "配置没有search/shortcut列表" }
            val result = mutableListOf<Row>()
            for (source in listOf("search", "shortcut")) {
                val list = if (root.has(source)) root.getJSONArray(source) else JSONArray()
                require(list.length() <= 2048 && result.size + list.length() <= 2048) { "预览条数超过2048；请拆分文件" }
                for (i in 0 until list.length()) {
                    val row = list.optJSONObject(i)
                    val label = (row?.opt("name") as? String)?.take(60) ?: "第${i + 1}项"
                    result += runCatching { convert(source, requireNotNull(row) { "条目必须是对象" }, isBrowser) }
                        .getOrElse { Row(source, label, null, it.message ?: "无法转换") }
                }
            }
            rows = result
            val unknown = root.keys().asSequence().toSet() - setOf("version", "search", "shortcut", "app", "pin", "sideWindow", "corner")
            notes = listOf("只转换search/shortcut；不迁移app、pin、sideWindow、corner。",
                "state/priority/order/feature不映射为启用、排序或身份；转换项默认停用，请核对后启用。",
                "saveIcon等文件名没有图片内容，使用默认图标；其他应用私有文件不能恢复。",
                "%s/%q统一转为{query}并按Search的URI组件编码；输入含空格或符号时需测试目标兼容性。") +
                if (unknown.isEmpty()) emptyList() else listOf("未迁移未知根字段：" + unknown.sorted().joinToString())
        }
        val targets = current.map(::fingerprint).toMutableSet()
        val ids = current.map { it.id }.toMutableSet()
        val aliases = current.map { it.alias.lowercase(Locale.ROOT) }.filter(String::isNotEmpty).toMutableSet()
        return Preview(rows.map { row ->
            val value = row.rule ?: return@map row
            val key = fingerprint(value)
            if (!targets.add(key)) row.copy(rule = null, reason = "相同规范化目标已存在或已在预览中；合并为一项", duplicate = true)
            else if (!ids.add(value.id)) row.copy(rule = null, reason = "入口ID与现有规则冲突；请编辑原规则或修改导出ID")
            else if (value.alias.isNotEmpty() && !aliases.add(value.alias.lowercase(Locale.ROOT)))
                row.copy(rule = value.copy(alias = ""), notes = row.notes + "别名冲突，导入时留空；名称与动作保留")
            else row
        }, notes)
    }

    fun merge(expected: List<NativeRouteStore.Rule>, selected: List<NativeRouteStore.Rule>): List<NativeRouteStore.Rule> {
        require(selected.isNotEmpty()) { "请勾选要导入的项目" }
        val targets = expected.map(::fingerprint).toMutableSet()
        selected.forEach { require(targets.add(fingerprint(it))) { "勾选项目含重复目标，请重新预览" } }
        return (expected + selected).also(NativeRouteStore::validateAll)
    }

    private fun convert(source: String, row: JSONObject, isBrowser: (String) -> Boolean): Row {
        val known = setOf("name", "url", "pkgName", "externUrl", "tag", "targetClass", "otherArg", "order", "state", "priority", "icon", "feature",
            "appName", "ownerPkgName", "shortcutId", "intentUri", "userId")
        val unknown = row.keys().asSequence().toSet() - known
        require(unknown.isEmpty()) { "含不能无损转换的未知字段：" + unknown.sorted().joinToString() }
        fun text(key: String): String = if (!row.has(key) || row.isNull(key)) "" else row.get(key) as? String ?: error("$key 必须为文本")
        val name = text("name").also { require(it.isNotBlank() && it.length <= 60) { "名称为空或超过60字符" } }
        require(text("otherArg").isBlank()) { "otherArg非空，参数语义不明确；请在高级编辑器手动配置" }
        require(!row.has("userId")) { "userId不能无损迁移到普通Intent；请明确使用Shell --user或工作资料标准入口" }
        val pkg = text("pkgName").takeIf(String::isNotEmpty)
        pkg?.let { require(SourceIconSpec.validPackage(it)) { "pkgName无效" } }
        val cls = text("targetClass").takeIf(String::isNotEmpty)
        val component = cls?.let { require(pkg != null) { "targetClass缺少pkgName" }; ComponentName(pkg, if (it.startsWith('.')) pkg + it else it).flattenToString() }
        val tag = text("tag")
        val alias = tag.takeIf { Regex("[A-Za-z0-9_-]{1,20}").matches(it) }.orEmpty()
        val notes = mutableListOf<String>()
        val url = text("url")
        if (text("externUrl").isNotBlank()) {
            require(source == "search" && url.isBlank() && component != null) {
                "externUrl非空，不能猜测主入口/备用入口关系；请手动配置"
            }
            notes += "导入指定的搜索页面，备用地址 externUrl 未迁移"
        }
        if (tag.isNotEmpty() && alias.isEmpty()) notes += "tag不符合Search别名格式，未迁移"
        if (text("icon").isNotEmpty()) notes += "图标引用无图片数据，使用默认图标"
        val base = NativeRouteStore.Rule("import_pending", name, alias, "", "system", enabled = false, iconKey = "app", showInDock = false)
        val converted = if (source == "search") {
            val template = url.replace("%s", "{query}").replace("%q", "{query}")
            val web = template.startsWith("https://", true) || template.startsWith("http://", true)
            val className = component?.let(ComponentName::unflattenFromString)?.className
            when {
                template.isBlank() -> {
                    require(className != null) { "缺少搜索模板或指定的搜索页面" }
                    notes += if (MessagingSearchTarget.forPage(pkg, className) != null)
                        "开启搜索填词服务后，可自动填入关键词" else "打开指定搜索页后手动输入，也可在来源的更多操作中配置搜索填词"
                    base.copy(actionType = "app_search", entryType = "search_page", mode = "specifiedApp",
                        packageName = pkg, targetClass = className, showInDock = true)
                }
                "{query}" !in template -> intentRule(base, SearchAdvancedIntentSpec(Intent.ACTION_VIEW,
                    template, packageName = pkg, component = component))
                web && (pkg == null || isBrowser(pkg)) ->
                    base.copy(urlTemplate = template, mode = if (pkg == null) "system" else "specifiedApp",
                        packageName = pkg, targetClass = className, iconKey = "globe", showInDock = true)
                else -> {
                    require(pkg != null) { "应用搜索链接缺少目标包名" }
                    base.copy(actionType = "app_search", entryType = "public_deeplink", mode = "specifiedApp",
                        packageName = pkg, targetClass = className, urlTemplate = template, showInDock = true)
                }
            }
        } else {
            val raw = text("intentUri").also { require(it.isNotBlank()) { "shortcut缺少intentUri" } }
            when {
                raw.startsWith("shell ") || raw.startsWith("am ") || raw.startsWith("/system/bin/am ") -> {
                    val shell = SearchShellLaunchPolicy.parse(raw, root = false)
                    val owner = SearchShellLaunchPolicy.owner(shell)
                    notes += "Shell使用普通应用身份；不自动请求Root"
                    base.copy(actionType = "shell", packageName = owner, mode = if (owner == null) "system" else "specifiedApp", shellLaunch = shell)
                }
                "#Intent;" in raw -> intentRule(base, SearchAdvancedIntentPolicy.parseRaw(raw)).also {
                    if (pkg != null && pkg != it.packageName) notes += "使用Intent显式目标；未把pkgName元数据改写进Intent"
                }
                else -> intentRule(base, SearchAdvancedIntentSpec(Intent.ACTION_VIEW, raw, packageName = pkg, component = component))
            }
        }
        if (source == "search" && converted.acceptsQuery) {
            notes += if (converted.actionType == "app_search") "应用内搜索 · 关键词传给 ${converted.packageName}"
                else "网页搜索 · " + (converted.packageName ?: "由系统打开")
        }
        NativeRouteStore.validateAll(listOf(converted))
        return Row(source, name, converted.copy(id = "evo_" + fingerprint(converted)), notes = notes)
    }
    private fun intentRule(base: NativeRouteStore.Rule, spec: SearchAdvancedIntentSpec): NativeRouteStore.Rule {
        SearchAdvancedIntentPolicy.validate(spec)
        val owner = SearchAdvancedIntentPolicy.owner(spec)
        return base.copy(actionType = "intent", packageName = owner, mode = if (owner == null) "system" else "specifiedApp",
            targetClass = spec.component?.let(ComponentName::unflattenFromString)?.className, advancedIntent = spec)
    }
    fun fingerprint(rule: NativeRouteStore.Rule): String {
        val spec = rule.advancedIntent?.let { it.copy(component = it.component?.let(ComponentName::unflattenFromString)?.flattenToString(),
            categories = it.categories.sorted(), extras = it.extras.sortedBy(SearchIntentExtra::key)) }
        val encoded = NativeRouteStore.encode(listOf(rule.copy(id = "target", name = "target", alias = "", enabled = true,
            iconKey = "app", showInDock = false, advancedIntent = spec)))
        // Existing imported page IDs bind icons and quick actions. Dock visibility is not part of their identity.
        val canonical = if (rule.manualSearchPage) JSONObject(encoded).put("schemaVersion", 2).toString() else encoded
        return MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }
    /** Android JSONObject is lenient about escapes; reject malformed JSON before conversion. */
    internal fun requireStrictEscapes(raw: String) {
        var quoted = false; var i = 0
        while (i < raw.length) {
            val c = raw[i++]
            if (c == '"') { quoted = !quoted; continue }
            if (quoted && c == '\\') {
                require(i < raw.length) { "JSON转义不完整" }
                when (raw[i++]) {
                    '"', '\\', '/', 'b', 'f', 'n', 'r', 't' -> Unit
                    'u' -> { require(i + 4 <= raw.length && raw.substring(i, i + 4).all { it in "0123456789abcdefABCDEF" }) { "JSON Unicode转义无效" }; i += 4 }
                    else -> error("JSON包含无效反斜杠转义；Intent/Shell中的反斜杠必须正确JSON编码")
                }
            }
        }
    }
}
