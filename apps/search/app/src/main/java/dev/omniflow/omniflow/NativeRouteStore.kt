package dev.omniflow.omniflow

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.util.Locale

/** Search-only authoritative rule store. Never reads Core/Flutter DataStore. */
object NativeRouteStore {
    private const val FILE = "search_rules_v1"
    private const val KEY = "rules"
    private const val MAX_BYTES = 512 * 1024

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
        val iconKey: String = "globe"
    )

    data class Resolved(val rule: Rule, val url: String)

    @Volatile private var snapshot: List<Rule>? = null
    fun peekCached(): List<Rule>? = snapshot

    fun defaults() = listOf(
        Rule("google", "Google", "g", "https://www.google.com/search?q={query}", "system"),
        Rule("bing", "Bing", "bing", "https://www.bing.com/search?q={query}", "system"),
        Rule("bilibili", "B站", "b", "https://search.bilibili.com/all?keyword={query}", "system"),
        Rule("zhihu", "知乎", "zh", "https://www.zhihu.com/search?type=content&q={query}", "system")
    )

    /** Use on a worker when loading the search UI; does not erase invalid saved data. */
    @Synchronized fun loadAll(context: Context): List<Rule> {
        val raw = context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(KEY, null)
        if (raw == null) return defaults().also { snapshot = it }
        require(raw.toByteArray(Charsets.UTF_8).size <= MAX_BYTES) { "规则文件过大" }
        return decode(raw).also { snapshot = it }
    }

    /** Validate user-imported JSON without mutating current saved rules. */
    fun decode(raw: String): List<Rule> {
        require(raw.toByteArray(Charsets.UTF_8).size <= MAX_BYTES) { "规则文件过大" }
        val root = JSONObject(raw)
        require(root.keys().asSequence().toSet() == setOf("schemaVersion", "rules") &&
            root.optInt("schemaVersion", -1) == 1) { "规则文件格式或版本无效" }
        val rows = root.getJSONArray("rules")
        require(rows.length() in 1..200) { "规则数量必须为 1–200" }
        val rules = (0 until rows.length()).map { n ->
            val json = rows.getJSONObject(n)
            val allowed = setOf("id", "name", "alias", "urlTemplate", "mode",
                "actionType", "packageName", "targetClass", "enabled", "iconKey")
            require(json.keys().asSequence().all { it in allowed }) { "含有未知规则字段" }
            fun optional(key: String): String? =
                if (json.isNull(key) || !json.has(key)) null else json.getString(key)
            Rule(
                id = json.getString("id"),
                name = json.getString("name"),
                alias = json.optString("alias", ""),
                urlTemplate = json.optString("urlTemplate", ""),
                mode = json.getString("mode"),
                actionType = json.optString("actionType", "url"),
                packageName = optional("packageName"),
                targetClass = optional("targetClass"),
                enabled = json.optBoolean("enabled", true),
                iconKey = json.optString("iconKey", "globe")
            )
        }
        validateAll(rules)
        return rules.toList()
    }

    fun loadCached(context: Context): List<Rule> = loadAll(context).filter { it.enabled }

    @Synchronized fun save(context: Context, rules: List<Rule>) {
        validateAll(rules)
        val array = JSONArray()
        rules.forEach { r ->
            array.put(JSONObject().put("id", r.id).put("name", r.name)
                .put("alias", r.alias).put("urlTemplate", r.urlTemplate)
                .put("mode", r.mode).put("actionType", r.actionType)
                .put("packageName", r.packageName ?: JSONObject.NULL)
                .put("targetClass", r.targetClass ?: JSONObject.NULL)
                .put("enabled", r.enabled).put("iconKey", r.iconKey))
        }
        val raw = JSONObject().put("schemaVersion", 1).put("rules", array).toString()
        require(raw.toByteArray(Charsets.UTF_8).size <= MAX_BYTES) { "规则配置超过 512 KiB" }
        check(context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putString(KEY, raw).commit()) { "保存规则失败；原配置没有被确认覆盖" }
        snapshot = rules.toList()
    }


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
                .put("enabled", r.enabled).put("iconKey", r.iconKey))
        }
        val raw = JSONObject().put("schemaVersion", 1).put("rules", rows).toString()
        require(raw.toByteArray(Charsets.UTF_8).size <= MAX_BYTES)
        return raw
    }

    /** The UI must ask for user confirmation before replacing all rules. */
    fun importJson(context: Context, raw: String) {
        val decoded = decode(raw)
        save(context, decoded)
    }


    fun validateAll(rules: List<Rule>) {
        require(rules.size in 1..200) { "至少保留 1 条且不超过 200 条规则" }
        val ids = HashSet<String>()
        val aliases = HashSet<String>()
        for (r in rules) {
            val validation = RouterOpenRule.parse(mapOf(
                "id" to r.id, "name" to r.name, "alias" to r.alias,
                "urlTemplate" to r.urlTemplate, "mode" to r.mode,
                "actionType" to r.actionType, "packageName" to r.packageName,
                "targetClass" to r.targetClass, "enabled" to r.enabled, "iconKey" to r.iconKey
            ))
            require(ids.add(validation.id)) { "重复来源 ID：" + validation.id }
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
            if (r.actionType == "deepLink") {
                require(r.mode == "specifiedApp" && !r.packageName.isNullOrBlank() &&
                    r.targetClass == null) { "Deep Link 必须绑定目标 App，且不能指定 Activity" }
                val uri = URI.create(r.urlTemplate.replace("{query}", "probe"))
                require(!uri.scheme.isNullOrBlank() && uri.rawSchemeSpecificPart.isNotBlank()) {
                    "Deep Link 缺少有效 URI"
                }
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
                    it.enabled && it.alias.isNotBlank() && it.alias.equals(prefix, ignoreCase = true)
                }
                if (found != null) {
                    rule = found
                    query = match.groupValues[2].trim()
                }
            }
        }
        require(rule.enabled) { "此搜索来源已停用" }
        if (rule.actionType == "activity") return Resolved(rule, "")
        if (rule.actionType == "deepLink") {
            require(rule.mode == "specifiedApp" && !rule.packageName.isNullOrBlank() &&
                rule.targetClass == null) { "Deep Link 必须指定一个合法的目标 App" }
            if (rule.urlTemplate.contains("{query}"))
                require(query.isNotBlank()) { "该快捷入口需要输入关键词" }
            val url = rule.urlTemplate.replace("{query}", encodeQueryComponent(query))
            val uri = URI.create(url)
            // Revalidate the exact URI at execution, not just at configuration time.
            RouterOpenRule.parse(mapOf("id" to rule.id, "name" to rule.name,
                "alias" to rule.alias, "urlTemplate" to url,
                "mode" to rule.mode, "actionType" to rule.actionType,
                "packageName" to rule.packageName, "targetClass" to rule.targetClass,
                "iconKey" to rule.iconKey, "enabled" to rule.enabled))
            require(uri.userInfo == null && !uri.scheme.isNullOrBlank() &&
                uri.rawSchemeSpecificPart.isNotBlank() && url.length <= 8192) {
                "Deep Link 目标无效"
            }
            return Resolved(rule, url)
        }
        require(query.isNotBlank()) { "搜索关键词不能为空" }
        val direct = if (query.startsWith("www.", ignoreCase = true)) "https://" + query
            else query
        val directUri = runCatching { URI.create(direct) }.getOrNull()
        val url = if (directUri?.scheme?.lowercase(Locale.ROOT) in setOf("https", "http") &&
            !directUri?.host.isNullOrBlank()) direct
            else rule.urlTemplate.replace("{query}", encodeQueryComponent(query))
        val target = URI.create(url)
        require(target.scheme?.lowercase(Locale.ROOT) in setOf("https", "http") &&
            !target.host.isNullOrBlank() && target.userInfo == null) { "URL 目标无效" }
        require(url.length <= 8192) { "生成的 URL 过长" }
        return Resolved(rule, url)
    }
}
