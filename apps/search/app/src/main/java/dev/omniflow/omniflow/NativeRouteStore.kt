package dev.omniflow.omniflow

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder
import java.util.Locale
import java.util.UUID

/** Search-only authoritative rule store. Never reads Core/Flutter DataStore. */
object NativeRouteStore {
    private const val FILE = "search_rules_v1"
    private const val KEY = "rules"
    private const val WRITE_NONCE = "write_nonce"
    private const val CORRUPT_BACKUP = "corrupt_raw_backup_v1"
    private const val MAX_BYTES = SearchRuleLimits.BYTES

    data class Rule(
        val id: String,
        val name: String,
        val alias: String,
        val urlTemplate: String,
        val mode: String,
        val actionType: String = "url",
        val packageName: String? = null,
        val targetClass: String? = null,
        val enabled: Boolean = true,
        val iconKey: String = "globe",
        val entryType: String = "",
        val intentAction: String = "",
        val queryKey: String = "query",
        val showInDock: Boolean = true,
        val advancedIntent: SearchAdvancedIntentSpec? = null,
        val shellLaunch: SearchShellLaunchSpec? = null,
        val searchPageFill: SearchPageFillSpec? = null
    ) {
        val acceptsQuery: Boolean get() = SearchSourcePolicy.acceptsQuery(actionType, entryType)
        val manualSearchPage: Boolean get() = SearchSourcePolicy.isManualSearchPage(actionType, entryType)
        internal val fillTarget: MessagingSearchTarget? get() = MessagingSearchTarget.forRule(this)
        val usesSearchPageFill: Boolean get() = fillTarget != null
        internal val searchPageLabel: String get() =
            if (usesSearchPageFill) "应用内搜索 · 可自动填词" else "应用内搜索 · 手动输入"
        val canShowInDock: Boolean get() = SearchSourcePolicy.canShowInDock(actionType, entryType)
        val needsShortcutInput: Boolean get() = actionType == "deepLink" && "{query}" in urlTemplate ||
            actionType == "intent" && advancedIntent?.let(SearchAdvancedIntentPolicy::needsQuery) == true
        val advancedAction: Boolean get() = actionType in setOf("intent", "shell")
        val browsableShortcut: Boolean get() = actionType == "deepLink" && entryType == "browsable"
        val dockVisible: Boolean get() = SearchSourcePolicy.showInDock(
            actionType, entryType, enabled, showInDock)
    }

    data class Resolved(val rule: Rule, val url: String, val query: String = "")

    private val decoded = SearchDecodedStoreCache<Rule>()
    private data class Published(val source: SearchDecodedStoreCache.Snapshot<Rule>, val enabled: List<Rule>)
    @Volatile private var snapshot: Published? = null
    fun peekCached(): List<Rule>? = snapshot?.takeIf { decoded.isCurrent(it.source) }?.source?.values

    @Synchronized internal fun snapshotForRestore(context: Context) = readSnapshot(context).source

    fun defaults() = listOf(
        Rule("google", "Google", "g", "https://www.google.com/search?q={query}",
            "system", iconKey = "google"),
        Rule("bing", "Bing", "bing", "https://www.bing.com/search?q={query}",
            "system", iconKey = "bing"),
        Rule("bilibili", "B站", "b", "https://search.bilibili.com/all?keyword={query}",
            "system", iconKey = "bilibili"),
        Rule("zhihu", "知乎", "zh", "https://www.zhihu.com/search?type=content&q={query}",
            "system", iconKey = "zhihu")
    )

    /** Use on a worker when loading the search UI; does not erase invalid saved data. */
    @Synchronized fun loadAll(context: Context): List<Rule> {
        return readSnapshot(context).source.values
    }

    private fun readSnapshot(context: Context): Published = try {
        val source = decoded.read(context, FILE, KEY, WRITE_NONCE) { raw ->
            if (raw == null) defaults() else decode(raw)
        }
        snapshot?.takeIf { it.source === source } ?: Published(source,
            java.util.Collections.unmodifiableList(source.values.filter { it.enabled })).also { snapshot = it }
    } catch (error: Exception) {
        snapshot = null
        throw error
    }

    /** Validate user-imported JSON without mutating current saved rules. */
    fun decode(raw: String): List<Rule> {
        require(raw.toByteArray(Charsets.UTF_8).size <= MAX_BYTES) { "规则文件过大" }
        val root = JSONObject(raw)
        val schemaVersion = root.opt("schemaVersion")
        require(root.keys().asSequence().toSet() == setOf("schemaVersion", "rules") &&
            schemaVersion is Int && schemaVersion in 1..5) { "规则文件格式或版本无效" }
        val rows = root.getJSONArray("rules")
        require(rows.length() in 1..SearchRuleLimits.COUNT) { "规则数量必须为 1–${SearchRuleLimits.COUNT}" }
        val rules = (0 until rows.length()).map { n ->
            val json = rows.getJSONObject(n)
            val allowed = setOf("id", "name", "alias", "urlTemplate", "mode",
                "actionType", "packageName", "targetClass", "enabled", "iconKey",
                "entryType", "intentAction", "queryKey", "showInDock", "advancedIntent", "shellLaunch", "searchPageFill")
            require(json.keys().asSequence().all { it in allowed }) { "含有未知规则字段" }
            // Reject incorrect types rather than letting optBoolean/optString
            // silently turn corrupt exported data into different user choices.
            for (key in listOf("id", "name", "mode")) {
                require(json.opt(key) is String) { "规则 $key 必须是文本" }
            }
            for (key in listOf("alias", "urlTemplate", "actionType", "iconKey",
                "entryType", "intentAction", "queryKey", "packageName", "targetClass")) {
                if (json.has(key) && !json.isNull(key))
                    require(json.opt(key) is String) { "规则 $key 类型无效" }
            }
            for (key in listOf("enabled", "showInDock")) {
                if (json.has(key))
                    require(json.opt(key) is Boolean) { "规则 $key 必须为布尔值" }
            }
            fun optional(key: String): String? =
                if (json.isNull(key) || !json.has(key)) null else json.getString(key)
            val actionType = json.optString("actionType", "url")
            val entryType = json.optString("entryType", "")
            // Before v4 manual search pages were always hidden; their dock switch was unavailable.
            val legacySearchPage = schemaVersion < 4 && SearchSourcePolicy.isManualSearchPage(actionType, entryType)
            upgradeLegacyRule(Rule(
                id = json.getString("id"),
                name = json.getString("name"),
                alias = json.optString("alias", ""),
                urlTemplate = json.optString("urlTemplate", ""),
                mode = json.getString("mode"),
                actionType = actionType,
                packageName = optional("packageName"),
                targetClass = optional("targetClass"),
                enabled = json.optBoolean("enabled", true),
                iconKey = json.optString("iconKey", "globe"),
                entryType = entryType,
                intentAction = json.optString("intentAction", ""),
                queryKey = json.optString("queryKey", "query"),
                showInDock = legacySearchPage || json.optBoolean("showInDock", true),
                advancedIntent = if (!json.has("advancedIntent") || json.isNull("advancedIntent")) null else {
                    require(schemaVersion >= 3) { "高级 Intent 需要规则格式 v3 或更高版本" }
                    SearchAdvancedIntentPolicy.decode(json.getJSONObject("advancedIntent"))
                },
                shellLaunch = if (!json.has("shellLaunch") || json.isNull("shellLaunch")) null else {
                    require(schemaVersion >= 3) { "Shell 入口需要规则格式 v3 或更高版本" }
                    SearchShellLaunchPolicy.decode(json.getJSONObject("shellLaunch"))
                },
                searchPageFill = if (!json.has("searchPageFill")) null else {
                    require(schemaVersion >= 5 && json.opt("searchPageFill") is JSONObject) {
                        "自动填词需要规则格式 v5 的配置对象"
                    }
                    SearchPageFillSpec.decode(json.getJSONObject("searchPageFill"))
                }
            ))
        }
        validateAll(rules)
        return rules.toList()
    }

    /** Read old Search rules without changing the saved file or discarding a row. */
    internal fun upgradeLegacyRule(rule: Rule): Rule {
        if (rule.actionType == "deepLink" && rule.needsShortcutInput && rule.entryType.isEmpty()) return rule.copy(entryType = "browsable")
        if (rule.actionType != "appSearch") return rule
        require(rule.entryType.isBlank() && rule.intentAction.isBlank() &&
            rule.queryKey == "query" && rule.urlTemplate.isBlank() &&
            rule.mode == "specifiedApp" && !rule.targetClass.isNullOrBlank()) {
            "旧应用搜索规则格式无效"
        }
        return rule.copy(actionType = "app_search", entryType = "public_activity",
            intentAction = "android.intent.action.SEARCH")
    }

    /** Query view shares decoding, but still reads current raw/nonce on every call. */
    @Synchronized fun loadCached(context: Context): List<Rule> = readSnapshot(context).enabled

    @Synchronized fun save(context: Context, rules: List<Rule>) {
        validateAll(rules)
        val raw = encode(rules)
        require(raw.toByteArray(Charsets.UTF_8).size <= MAX_BYTES) { "规则配置超过 2 MiB" }
        check(context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            // Retrying an equal value must still force a disk write after an
            // earlier ambiguous commit result or app-process interruption.
            .putString(KEY, raw).putString(WRITE_NONCE, UUID.randomUUID().toString())
            .commit()) { "保存规则结果未确认；请重新读取并核对" }
        readSnapshot(context)
    }


    /** Atomic catalog addition against the latest saved v2 rules.
     * Preserve enabled/order/default flags; settings and discovery share one authority. */
    @Synchronized fun update(context: Context, change: (List<Rule>) -> List<Rule>): List<Rule> {
        val latest = loadAll(context)
        val updated = change(latest)
        save(context, updated)
        return updated
    }

    /**
     * Recover only from a malformed stored rule JSON after explicit user
     * confirmation. Preserve the exact raw data in a separate private key in
     * the same synchronous commit, before writing defaults. Never erase a
     * previous corruption backup without another user-visible workflow.
     */
    @Synchronized fun recoverCorruptedWithBackup(context: Context) {
        val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        val damaged = prefs.getString(KEY, null)
            ?: throw IllegalStateException("当前没有已保存的损坏规则")
        require(damaged.toByteArray(Charsets.UTF_8).size <= MAX_BYTES) {
            "损坏规则过大，请先复制原始 JSON 后人工处理"
        }
        require(runCatching { decode(damaged) }.isFailure) {
            "当前规则仍然有效，请使用普通恢复默认功能"
        }
        require(prefs.getString(CORRUPT_BACKUP, null) == null) {
            "已有一份未导出的损坏规则备份，不会覆盖它"
        }
        val fresh = defaults()
        val replacement = encode(fresh)
        check(prefs.edit()
            .putString(CORRUPT_BACKUP, damaged)
            .putString(KEY, replacement)
            .putString(WRITE_NONCE, UUID.randomUUID().toString())
            .commit()) { "恢复结果未确认，原始规则和备份请重新核对" }
        readSnapshot(context)
    }

    /** A user-requested copy, never an automatic clipboard disclosure. */
    @Synchronized fun exportCorruptBackup(context: Context): String? =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getString(CORRUPT_BACKUP, null)

    /** Export stays inside Search-owned data; secrets are not accepted in rules. */
    fun exportJson(context: Context): String {
        val raw = context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(KEY, null)
        return raw ?: encode(defaults())
    }

    fun encode(rules: List<Rule>): String {
        validateAll(rules)
        val rows = JSONArray()
        rules.forEach { r ->
            rows.put(JSONObject().put("id", r.id).put("name", r.name)
                .put("alias", r.alias).put("urlTemplate", r.urlTemplate)
                .put("mode", r.mode).put("actionType", r.actionType)
                .put("packageName", r.packageName ?: JSONObject.NULL)
                .put("targetClass", r.targetClass ?: JSONObject.NULL)
                .put("enabled", r.enabled).put("iconKey", r.iconKey)
                .put("entryType", r.entryType).put("intentAction", r.intentAction)
                .put("queryKey", r.queryKey).put("showInDock", r.showInDock).apply {
                    r.advancedIntent?.let { put("advancedIntent", SearchAdvancedIntentPolicy.encode(it)) }
                    r.shellLaunch?.let { put("shellLaunch", SearchShellLaunchPolicy.encode(it)) }
                    r.searchPageFill?.let { put("searchPageFill", it.encode()) }
                })
        }
        val schemaVersion = when {
            rules.any { it.searchPageFill != null } -> 5
            rules.any { it.manualSearchPage } -> 4
            rules.any { it.advancedAction } -> 3
            else -> 2
        }
        val raw = JSONObject().put("schemaVersion", schemaVersion).put("rules", rows).toString()
        require(raw.toByteArray(Charsets.UTF_8).size <= MAX_BYTES)
        return raw
    }

    /** The UI must ask for user confirmation before replacing all rules. */
    fun importJson(context: Context, raw: String) {
        val decoded = decode(raw)
        save(context, decoded)
    }


    /** Public app-search configuration is a separate, explicit source type.
     * A saved configuration is not proof that the target app implements it. */
    private fun validateAppSearch(rule: Rule) {
        require(rule.id.isNotBlank() && rule.id.length <= 200 &&
            rule.name.isNotBlank() && rule.name.length <= 60)
        val pkg = rule.packageName ?: throw IllegalArgumentException("应用内部搜索缺少目标包名")
        require(SourceIconSpec.validPackage(pkg)) { "应用包名格式无效" }
        // All entry methods share the same ID/name/alias/icon validation.
        RouterOpenRule.validateIdentity(rule.id, rule.name, rule.alias, rule.iconKey)
        require(rule.entryType in setOf("public_intent", "public_deeplink",
            "public_activity", "public_web", "open_only", "search_page")) { "不支持的应用搜索接入方式" }
        val intentBased = rule.entryType in setOf("public_intent", "public_activity")
        if (!intentBased) require(rule.intentAction.isEmpty() && rule.queryKey == "query") {
            "非 Intent 接口不允许附加关键词 Extras"
        }
        val action = rule.intentAction.ifBlank { "android.intent.action.SEARCH" }
        if (intentBased) {
            require(action == "android.intent.action.SEARCH" ||
                (action.startsWith(pkg + ".") && action.endsWith("SEARCH"))) {
                "仅允许已确认的公开搜索 Action"
            }
            require(Regex("[A-Za-z_][A-Za-z0-9_.]{0,100}").matches(rule.queryKey)) {
                "关键词参数名无效"
            }
            require(!Regex("(?i)(token|secret|password|cookie|authorization)").containsMatchIn(rule.queryKey)) {
                "不能将搜索词写入凭据字段"
            }
        }
        if (rule.entryType == "public_activity" || rule.manualSearchPage ||
            (rule.entryType == "public_deeplink" && rule.targetClass != null)) {
            require(!rule.targetClass.isNullOrBlank()) { "公开 Activity 类名不能为空" }
            RouterOpenRule.parse(mapOf("id" to rule.id, "name" to rule.name,
                "alias" to rule.alias, "mode" to "specifiedApp", "actionType" to "activity",
                "packageName" to pkg, "targetClass" to rule.targetClass, "urlTemplate" to "",
                "enabled" to rule.enabled, "iconKey" to rule.iconKey))
        }
        if (rule.entryType in setOf("public_deeplink", "public_web")) {
            require(rule.urlTemplate.contains("{query}")) { "应用搜索地址需要 {query}" }
            val uri = RouterOpenRule.fixedTargetUri(rule.urlTemplate)
            val scheme = uri.scheme?.lowercase(Locale.ROOT)
            if (scheme == "market") {
                val keywordFields = rule.urlTemplate.substringAfter('?', "").split('&').filter { field ->
                    URLDecoder.decode(field.substringBefore('='), "UTF-8") == "q" || "{query}" in field
                }
                require(uri.rawAuthority == "search" && uri.rawPath in setOf("", "/") &&
                    uri.rawFragment == null && keywordFields == listOf("q={query}")) {
                    "商店搜索需要 market://search 和唯一的 q={query} 关键词参数"
                }
            }
            require(scheme !in setOf("tel", "sms", "smsto", "mms", "mmsto",
                "mailto", "callto", "geo")) {
                "电话、短信、邮件与其他非搜索 Scheme 不能作为应用内部搜索"
            }
            RouterOpenRule.parse(mapOf("id" to rule.id, "name" to rule.name,
                "alias" to rule.alias,
                "mode" to if (rule.entryType == "public_web") "system" else "specifiedApp",
                "actionType" to "url", "packageName" to pkg,
                "urlTemplate" to rule.urlTemplate, "enabled" to rule.enabled,
                "iconKey" to rule.iconKey))
            if (rule.entryType == "public_web") {
                require(scheme in setOf("http", "https")) {
                    "公开网页模板仅支持 HTTP/HTTPS"
                }
            }
        } else require(rule.urlTemplate.isBlank()) { "此接入方式不需要网址模板" }
        if (rule.entryType !in setOf("public_activity", "public_deeplink", "search_page")) {
            require(rule.targetClass.isNullOrBlank()) { "此接入方式不需要 Activity 类名" }
        }
        require(rule.mode == if (rule.entryType == "public_web") "system" else "specifiedApp") {
            "应用搜索目标模式不匹配"
        }
    }

    fun validateAll(rules: List<Rule>) {
        require(rules.size in 1..SearchRuleLimits.COUNT) { "至少保留 1 条且不超过 ${SearchRuleLimits.COUNT} 条规则" }
        val ids = HashSet<String>()
        val aliases = HashSet<String>()
        for (r in rules) {
            r.searchPageFill?.let {
                require(r.manualSearchPage) { "只有应用内搜索页可以配置自动填词" }
                require(SearchPageFillSpec.validActivityClass(r.targetClass.orEmpty())) { "搜索页 Activity 类名无效" }
                it.validate(requireNotNull(r.packageName) { "自动填词缺少目标包名" })
            }
            if (r.advancedAction) {
                RouterOpenRule.validateIdentity(r.id, r.name, r.alias, r.iconKey)
                require(r.urlTemplate.isEmpty() && r.entryType.isEmpty() && r.intentAction.isEmpty() && r.queryKey == "query") {
                    "高级动作不能混入旧路由执行字段"
                }
                val owner = when (r.actionType) {
                    "intent" -> {
                        require(r.shellLaunch == null) { "Intent不能含Shell" }
                        val spec = requireNotNull(r.advancedIntent) { "缺少高级Intent配置" }
                        SearchAdvancedIntentPolicy.validate(spec)
                        val cls = spec.component?.let(android.content.ComponentName::unflattenFromString)?.className
                        require(r.targetClass == cls) { "规则与Intent组件不一致" }
                        SearchAdvancedIntentPolicy.owner(spec)
                    }
                    else -> {
                        require(r.advancedIntent == null && r.targetClass == null) { "Shell不能含Intent或外部组件字段" }
                        SearchShellLaunchPolicy.owner(requireNotNull(r.shellLaunch) { "缺少Shell配置" })
                    }
                }
                require(r.packageName == owner && r.mode == if (owner == null) "system" else "specifiedApp") { "高级动作目标与规则身份不一致" }
            } else if (r.actionType == "app_search") {
                require(r.advancedIntent == null && r.shellLaunch == null) { "旧规则不能携带高级动作" }
                validateAppSearch(r)
            }
            else {
                require(r.advancedIntent == null && r.shellLaunch == null) { "旧编辑不能丢弃或混入高级动作" }
                require((r.entryType.isBlank() || r.actionType == "deepLink" && r.entryType == "browsable") &&
                    r.intentAction.isBlank() &&
                    r.queryKey == "query") { "旧规则不能包含应用内搜索参数" }
                require(!r.needsShortcutInput || r.browsableShortcut) { "带参数的快捷链接必须使用显式的浏览入口" }
                if (r.browsableShortcut) {
                    require(r.targetClass == null) { "自定义链接只绑定目标 App" }
                    RouterOpenRule.validateBrowsable(r.urlTemplate)
                }
                RouterOpenRule.parse(mapOf(
                    "id" to r.id, "name" to r.name, "alias" to r.alias,
                    "urlTemplate" to r.urlTemplate, "mode" to r.mode,
                    "actionType" to r.actionType, "packageName" to r.packageName,
                    "targetClass" to r.targetClass, "enabled" to r.enabled,
                    "iconKey" to r.iconKey
                ))
            }
            require(ids.add(r.id)) { "重复来源 ID：" + r.id }
            if (r.alias.isNotBlank()) require(aliases.add(r.alias.lowercase(Locale.ROOT))) {
                "来源快捷别名重复：" + r.alias
            }
            if (r.actionType == "url") {
                require("{query}" in r.urlTemplate) { "网页搜索模板需要 {query}" }
                val uri = URI.create(r.urlTemplate.replace("{query}", "safe"))
                require(uri.scheme?.lowercase(Locale.ROOT) in setOf("https", "http")) {
                    "网页搜索规则只支持 HTTP/HTTPS"
                }
            }
            if (r.actionType == "activity") {
                require(r.mode == "specifiedApp") { "Activity 快捷入口必须指定目标应用" }
            }
        }
    }

    /** Matches Dart Uri.encodeComponent; no unsafe query-parameter concatenation. */
    internal fun encodeQueryComponent(text: String): String = buildString {
        val hex = "0123456789ABCDEF"
        for (byte in text.toByteArray(Charsets.UTF_8)) {
            val value = byte.toInt() and 255
            if (value in 65..90 || value in 97..122 || value in 48..57 ||
                value.toChar() in "-_.!~*'()") append(value.toChar())
            else {
                append('%')
                append(hex[value shr 4])
                append(hex[value and 15])
            }
        }
    }

    fun resolve(input: String, selected: Rule, rules: List<Rule>, honorAlias: Boolean): Resolved {
        var query = input.trim()
        var rule = selected
        require(query.length <= 4096 && !query.contains('\u0000')) { "查询过长或含非法字符" }
        if (honorAlias) {
            val match = Regex("^([A-Za-z0-9_-]{1,20})\\s+([\\s\\S]+)$").find(query)
            if (match != null) {
                val prefix = match.groupValues[1]
                val found = rules.firstOrNull {
                    it.enabled && it.acceptsQuery && it.alias.isNotBlank() &&
                    it.alias.equals(prefix, ignoreCase = true)
                }
                if (found != null) {
                    rule = found
                    query = match.groupValues[2].trim()
                }
            }
        }
        require(rule.enabled) { "此搜索来源已停用" }
        if (rule.actionType == "activity") return Resolved(rule, "")
        if (rule.advancedAction) {
            validateAll(listOf(rule))
            if (rule.needsShortcutInput) require(query.isNotBlank()) { "此高级入口需要本次关键词" }
            return Resolved(rule, "", query)
        }
        if (rule.actionType == "deepLink") {
            validateAll(listOf(rule))
            if (!rule.needsShortcutInput) return Resolved(rule, rule.urlTemplate)
            require(query.isNotBlank()) { "该快捷入口需要输入关键词" }
            val url = rule.urlTemplate.replace("{query}", encodeQueryComponent(query))
            require(url.length <= 8192) { "生成的快捷链接过长" }
            RouterOpenRule.validateBrowsable(url)
            return Resolved(rule, url, query)
        }
        if (rule.actionType == "app_search") {
            if (rule.manualSearchPage) return Resolved(rule, "", if (rule.usesSearchPageFill) query else "")
            if (rule.entryType == "open_only") return Resolved(rule, "")
            require(query.isNotBlank()) { "请输入应用内部搜索关键词" }
            val url = if (rule.entryType in setOf("public_deeplink", "public_web"))
                rule.urlTemplate.replace("{query}", encodeQueryComponent(query)) else ""
            require(url.length <= 8192) { "生成的应用搜索地址过长" }
            if (url.isNotEmpty()) {
                val target = URI.create(url)
                require(target.scheme != null && target.userInfo == null &&
                    target.scheme.lowercase(Locale.ROOT) !in setOf(
                        "intent", "file", "content", "data", "javascript", "shell")) {
                    "应用搜索 URI 不安全"
                }
            }
            return Resolved(rule, url, query)
        }
        require(query.isNotBlank()) { "搜索关键词不能为空" }
        // A paragraph beginning with a URL is still a search query. Only a complete
        // address uses direct navigation; extracted cards dispatch their own exact URL.
        val url = SearchTextUrls.wholeWebAddress(query)
            ?: rule.urlTemplate.replace("{query}", encodeQueryComponent(query))
        val target = URI.create(url)
        require(target.scheme?.lowercase(Locale.ROOT) in setOf("https", "http") &&
            !target.host.isNullOrBlank() && target.userInfo == null) { "URL 目标无效" }
        require(url.length <= 8192) { "生成的 URL 过长" }
        return Resolved(rule, url)
    }
}
