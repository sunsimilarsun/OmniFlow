package dev.omniflow.omniflow

import android.content.Context
import android.util.Base64
import org.json.JSONObject

/** Portable values only. OS permissions, URI grants and pin receipts are never encoded. */
internal object SearchBackupPersonalization {
    private fun keys(value: JSONObject) = value.keys().asSequence().toSet()
    private fun map(value: JSONObject): Map<String, Any?> = value.keys().asSequence().associateWith {
        when (val item = value.get(it)) {
            JSONObject.NULL -> null
            is JSONObject -> map(item)
            else -> item
        }
    }
    fun encodePreferences(value: SearchUiPreferences): String = JSONObject(value.toWire()).toString()
        .also { preferences(it) }
    fun preferences(raw: String): SearchUiPreferences {
        require(raw.toByteArray(Charsets.UTF_8).size <= 65536) { "外观分区过大" }
        val value = JSONObject(raw)
        require(keys(value) == setOf("schemaVersion", "theme", "defaultRuleId", "scopes", "sourceIcons", "showSourceLabels")) {
            "外观分区缺少必要字段或含未知字段"
        }
        return SearchUiPreferences.parse(map(value))
    }
    fun encodeDisplay(value: SearchDisplayOptions): String = JSONObject().put("version", 1)
        .put("keyboard", value.keyboard).put("material", value.material).put("textScale", value.textScale)
        .put("reduceMotion", value.reduceMotion).toString().also { display(it) }
    fun display(raw: String): SearchDisplayOptions {
        val value = JSONObject(raw)
        require(keys(value) == setOf("version", "keyboard", "material", "textScale", "reduceMotion")) { "显示分区字段无效" }
        SearchValuePolicy.versionOne(value.get("version"))
        require(value.get("keyboard") is Boolean && value.get("reduceMotion") is Boolean &&
            value.get("material") is String && value.get("textScale") is Number) { "显示配置类型无效" }
        val material = value.getString("material")
        val scale = value.getDouble("textScale")
        require(scale.isFinite() && scale in setOf(1.0, 1.15, 1.3) &&
            SearchProductPolicy.material(material) == material) { "显示配置值无效" }
        return SearchDisplayOptions(value.getBoolean("keyboard"), material, scale.toFloat(), value.getBoolean("reduceMotion"))
    }
    fun mergePreferences(current: SearchUiPreferences, incoming: SearchUiPreferences,
                         mode: SearchImportPolicy.Mode): SearchUiPreferences {
        val icons = mergeIcons(current.sourceIcons, incoming.sourceIcons, mode)
        return (if (mode == SearchImportPolicy.Mode.REPLACE_CONFLICTS) incoming else current).copy(sourceIcons = icons)
    }
    fun mergeIcons(current: Map<String, String>, incoming: Map<String, String>,
                   mode: SearchImportPolicy.Mode): Map<String, String> =
        SearchImportPolicy.plan(current.entries.map { it.key to it.value }, incoming.entries.map { it.key to it.value },
            { it.first }, mode, 2048).merged.toMap()

    fun validateSourceDependencies(context: Context, value: SearchUiPreferences) {
        val rules = NativeRouteStore.loadAll(context)
        val ids = rules.map { it.id }.toSet()
        require(value.sourceIcons.keys.all { it in ids }) { "来源图标依赖尚未恢复的规则；请先恢复来源规则分区，再重新预览" }
        value.defaultRuleId?.let { id ->
            val selected = SearchSourcePolicy.defaultId(id, rules.map {
                SearchSourcePolicy.Entry(it.id, it.actionType, it.entryType, it.enabled)
            })
            require(selected == id) { "备份默认来源不存在、被停用或不是搜索来源；请先恢复规则或修改来源配置" }
        }
    }
    fun iconValues(section: String, raw: String): Collection<String> = when (section) {
        "appearance" -> preferences(raw).sourceIcons.values
        "buttonIcons" -> SearchButtonIconStore.decode(raw).values
        "iconOverrides" -> SearchIconOverrides.decode(raw).values
        else -> emptyList()
    }
    fun assetIds(values: Collection<String>): Set<String> = values.filter { it.startsWith("asset:") }
        .map { it.removePrefix("asset:") }.toSet()

    fun encodeAssets(assets: Map<String, ByteArray>): JSONObject {
        SearchIconAssets.validateBundle(assets)
        return JSONObject().apply { assets.toSortedMap().forEach { (key, bytes) ->
            put(key, Base64.encodeToString(bytes, Base64.NO_WRAP))
        } }
    }
    fun decodeAssets(value: JSONObject): Map<String, ByteArray> {
        require(value.length() <= 256) { "备份图片超过256张" }
        var bytesSoFar = 0L
        val assets = value.keys().asSequence().associateWith { key ->
            require(Regex("[a-f0-9]{64}").matches(key)) { "图片身份必须是SHA-256摘要，不能是路径或URI" }
            val encoded = value.get(key) as? String ?: error("图片必须是Base64文本")
            require(encoded.length <= ((512 * 1024 + 2) / 3) * 4) { "备份单张图片超过512KiB" }
            val bytes = Base64.decode(encoded, Base64.NO_WRAP)
            require(Base64.encodeToString(bytes, Base64.NO_WRAP) == encoded) { "图片Base64编码不规范" }
            bytesSoFar += bytes.size
            require(bytesSoFar <= 32L * 1024 * 1024) { "备份图片总量超过32MiB" }
            bytes
        }
        SearchIconAssets.validateBundle(assets)
        return assets
    }
    fun requireAssets(sections: Map<String, String>, assets: Map<String, ByteArray>) {
        val required = sections.flatMap { (key, raw) -> assetIds(iconValues(key, raw)) }.toSet()
        require(required == assets.keys) { "备份图片与图标引用不一致：存在缺失或未引用的图片" }
    }
}
