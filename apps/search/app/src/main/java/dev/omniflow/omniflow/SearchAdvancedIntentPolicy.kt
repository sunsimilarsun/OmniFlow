package dev.omniflow.omniflow

import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI

/** Explicit values, never executable scripts. Nullable strings remain distinct from empty strings. */
data class SearchIntentExtra(val key: String, val type: String, val value: String)
data class SearchAdvancedIntentSpec(
    val action: String? = null,
    val data: String? = null,
    val mimeType: String? = null,
    val packageName: String? = null,
    val component: String? = null,
    val categories: List<String> = emptyList(),
    val flags: Int = 0,
    val extras: List<SearchIntentExtra> = emptyList()
)

internal object SearchAdvancedIntentPolicy {
    private val fields = setOf("action", "data", "mimeType", "packageName", "component", "categories", "flags", "extras")
    private val types = setOf("string", "boolean", "byte", "char", "double", "float", "int", "long", "short", "null")
    // Activity flags are preserved exactly. URI grants, receiver/private flags are not silently removed.
    private const val ALLOWED_FLAGS = 0x7FFF0000 or 0x0000F000 or 0x00000800 or 0x00000400 or 0x00000200
    private fun text(value: String, field: String, limit: Int) {
        require(value.length <= limit && value.none { it == '\u0000' || it == '\r' || it == '\n' }) { "$field 过长或含控制字符" }
    }
    fun owner(spec: SearchAdvancedIntentSpec): String? = spec.packageName ?: spec.component?.substringBefore('/')
    fun needsQuery(spec: SearchAdvancedIntentSpec): Boolean = spec.data?.contains("{query}") == true ||
        spec.extras.any { it.type == "string" && "{query}" in it.value }

    fun validate(spec: SearchAdvancedIntentSpec) {
        require(!spec.action.isNullOrBlank() || spec.component != null) { "Intent 需要 Action 或 Component" }
        spec.action?.let { text(it, "Action", 512); require(it.isNotBlank() && "{query}" !in it) { "Action 无效" } }
        spec.packageName?.let { require(SourceIconSpec.validPackage(it)) { "Package 无效" } }
        spec.component?.let {
            val value = ComponentName.unflattenFromString(it) ?: error("Component 必须为 包名/类名")
            require(SourceIconSpec.validPackage(value.packageName) &&
                Regex("[A-Za-z_.$][A-Za-z0-9_.$]*").matches(value.className)) { "Component 无效" }
            require(spec.packageName == null || spec.packageName == value.packageName) { "Package 与 Component 不一致" }
        }
        spec.mimeType?.let { text(it, "MIME", 200); require(Regex("[^\\s/]+/[^\\s/]+").matches(it)) { "MIME 无效" } }
        require(spec.categories.size <= 16 && spec.categories.distinct().size == spec.categories.size) { "Category 重复或过多" }
        spec.categories.forEach { text(it, "Category", 512); require(it.isNotBlank() && "{query}" !in it) { "Category 无效" } }
        require(spec.flags and ALLOWED_FLAGS.inv() == 0) { "不支持 URI 授权、广播或未知 Flags；未静默丢弃" }
        spec.data?.let { value ->
            text(value, "Data", 8192)
            // Reuse the established URL credential/scheme boundary, including fixed tel/custom schemes.
            RouterOpenRule.parse(mapOf("id" to "advanced_check", "name" to "Intent", "mode" to "system",
                "actionType" to "url", "urlTemplate" to value, "iconKey" to "app"))
            val first = URI.create(value.replace("{query}", "probe"))
            val second = URI.create(value.replace("{query}", "second"))
            require(first.scheme == second.scheme && first.rawAuthority == second.rawAuthority) { "关键词不能改变协议或目标主机" }
        }
        require(spec.extras.size <= 32 && spec.extras.map { it.key }.distinct().size == spec.extras.size) { "Extra 重复或超过32个" }
        spec.extras.forEach {
            text(it.key, "Extra 名称", 100); require(it.key.isNotBlank() && "{query}" !in it.key) { "Extra 名称无效" }
            require(it.type in types) { "不支持 Extra 类型：${it.type}" }
            text(it.value, "Extra 值", 4096)
            require(it.type == "string" || "{query}" !in it.value) { "仅字符串 Extra 支持关键词" }
            typed(it)
        }
    }

    private fun typed(extra: SearchIntentExtra): Any? = when (extra.type) {
        "string" -> extra.value
        "null" -> { require(extra.value.isEmpty()) { "null Extra 的值必须为空" }; null }
        "boolean" -> { require(extra.value in setOf("true", "false")) { "布尔值必须为true或false" }; extra.value == "true" }
        "byte" -> extra.value.toByte()
        "short" -> extra.value.toShort()
        "int" -> extra.value.toInt()
        "long" -> extra.value.toLong()
        "float" -> extra.value.toFloat().also { require(it.isFinite()) { "浮点值必须有限" } }
        "double" -> extra.value.toDouble().also { require(it.isFinite()) { "浮点值必须有限" } }
        "char" -> extra.value.single().also { require(!it.isSurrogate()) { "char不能是半个Unicode字符" } }
        else -> error("不支持 Extra 类型")
    }
    fun build(spec: SearchAdvancedIntentSpec, query: String = ""): Intent = buildChecked(spec, query, false)
    private fun buildChecked(spec: SearchAdvancedIntentSpec, query: String, preserveTemplate: Boolean): Intent {
        validate(spec)
        if (needsQuery(spec) && !preserveTemplate) require(query.isNotBlank() && query.length <= 4096) { "此入口需要本次关键词" }
        return Intent().apply {
            action = spec.action
            val dataValue = if (preserveTemplate) spec.data else spec.data?.replace("{query}", NativeRouteStore.encodeQueryComponent(query))
            require(dataValue == null || dataValue.length <= 8192) { "生成的Data超过上限" }
            setDataAndType(dataValue?.let(Uri::parse), spec.mimeType)
            spec.packageName?.let(::setPackage)
            component = spec.component?.let(ComponentName::unflattenFromString)
            spec.categories.forEach(::addCategory)
            flags = spec.flags
            spec.extras.forEach { extra ->
                val value = typed(if (extra.type == "string" && !preserveTemplate) extra.copy(value = extra.value.replace("{query}", query)) else extra)
                require(value !is String || value.length <= 8192) { "生成的Extra超过上限" }
                when (value) {
                    null -> putExtra(extra.key, null as String?)
                    is String -> putExtra(extra.key, value)
                    is Boolean -> putExtra(extra.key, value)
                    is Byte -> putExtra(extra.key, value)
                    is Char -> putExtra(extra.key, value)
                    is Double -> putExtra(extra.key, value)
                    is Float -> putExtra(extra.key, value)
                    is Int -> putExtra(extra.key, value)
                    is Long -> putExtra(extra.key, value)
                    is Short -> putExtra(extra.key, value)
                }
            }
        }
    }
    fun parseRaw(raw: String): SearchAdvancedIntentSpec {
        require(raw.length in 1..16384 && raw.none { it == '\n' || it == '\r' || it == '\u0000' }) { "Intent URI 过长或含控制字符" }
        require(raw.contains("#Intent;") && raw.endsWith(";end")) { "需要完整的 Intent URI（#Intent;…;end）" }
        val directives = raw.substringAfter("#Intent;").removeSuffix(";end").split(';')
        val seen = HashSet<String>()
        val extraNames = HashSet<String>()
        directives.filter(String::isNotEmpty).forEach { token ->
            val key = token.substringBefore('=')
            val supported = key in setOf("scheme", "action", "category", "type", "launchFlags", "package", "component") ||
                Regex("[SBbcdfils]\\..+").matches(key)
            require(supported && token.contains('=')) { "Intent URI 含不能表达的字段：$key" }
            require(key == "category" || seen.add(key)) { "Intent URI 字段重复：$key" }
            if (key.length > 2 && key[1] == '.') require(extraNames.add(Uri.decode(key.substring(2)))) {
                "Intent URI Extra名称重复：${Uri.decode(key.substring(2))}"
            }
            // Android's parser coerces arbitrary booleans to false and truncates char strings.
            // Validate the original values before those irreversible conversions happen.
            if (key.startsWith("B.")) require(Uri.decode(token.substringAfter('=')) in setOf("true", "false")) { "Raw Intent布尔值必须为true/false" }
            if (key.startsWith("c.")) require(Uri.decode(token.substringAfter('=')).let { it.length == 1 && !it[0].isSurrogate() }) { "Raw Intent char必须是一个完整BMP字符" }
        }
        // URI_INTENT_SCHEME would turn a legacy #Intent fragment/custom scheme into a plain VIEW
        // URL instead of parsing its fields. URI_ALLOW_UNSAFE preserves flags for explicit validation.
        val parsed = Intent.parseUri(raw, Intent.URI_ALLOW_UNSAFE)
        require(parsed.selector == null && parsed.clipData == null && parsed.sourceBounds == null) { "不支持 selector/ClipData/sourceBounds" }
        val extras = parsed.extras?.keySet().orEmpty().sorted().map { key ->
            @Suppress("DEPRECATION") val value = parsed.extras?.get(key)
            val type = when (value) {
                null -> "null"; is String -> "string"; is Boolean -> "boolean"; is Byte -> "byte"
                is Char -> "char"; is Double -> "double"; is Float -> "float"; is Int -> "int"
                is Long -> "long"; is Short -> "short"; else -> error("Intent Extra无法表达：$key")
            }
            SearchIntentExtra(key, type, value?.toString().orEmpty())
        }
        return SearchAdvancedIntentSpec(parsed.action, parsed.dataString, parsed.type, parsed.`package`,
            parsed.component?.flattenToString(), parsed.categories.orEmpty().sorted(), parsed.flags, extras).also {
            validate(it)
            val rebuilt = buildChecked(it, "", true)
            require(parsed.filterEquals(rebuilt) && parsed.flags == rebuilt.flags) { "Intent 无法无损表达" }
        }
    }
    fun encode(spec: SearchAdvancedIntentSpec): JSONObject {
        validate(spec)
        return JSONObject().put("action", spec.action ?: JSONObject.NULL).put("data", spec.data ?: JSONObject.NULL)
            .put("mimeType", spec.mimeType ?: JSONObject.NULL).put("packageName", spec.packageName ?: JSONObject.NULL)
            .put("component", spec.component ?: JSONObject.NULL).put("categories", JSONArray(spec.categories)).put("flags", spec.flags)
            .put("extras", JSONArray().apply { spec.extras.forEach { put(JSONObject().put("key", it.key).put("type", it.type).put("value", it.value)) } })
    }
    fun decode(value: JSONObject): SearchAdvancedIntentSpec {
        require(value.keys().asSequence().toSet() == fields) { "高级Intent字段不完整或含未知字段" }
        fun optional(key: String) = if (value.isNull(key)) null else value.get(key).also { require(it is String) { "$key 类型无效" } } as String
        val cats = value.getJSONArray("categories"); val extras = value.getJSONArray("extras")
        require(cats.length() <= 16 && extras.length() <= 32 && value.get("flags") is Int) { "Intent条数或Flags类型无效" }
        return SearchAdvancedIntentSpec(optional("action"), optional("data"), optional("mimeType"), optional("packageName"), optional("component"),
            (0 until cats.length()).map { cats.get(it) as? String ?: error("Category必须为文本") }, value.getInt("flags"),
            (0 until extras.length()).map { i -> val row = extras.getJSONObject(i)
                require(row.keys().asSequence().toSet() == setOf("key", "type", "value")) { "Extra字段无效" }
                SearchIntentExtra(row.get("key") as? String ?: error("Extra key无效"), row.get("type") as? String ?: error("Extra type无效"),
                    row.get("value") as? String ?: error("Extra value必须为文本"))
            }).also(::validate)
    }
}
