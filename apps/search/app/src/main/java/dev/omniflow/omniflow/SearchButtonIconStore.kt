package dev.omniflow.omniflow

import android.content.Context
import org.json.JSONObject

/** Source icons stay in OmniUiPreferences; this file owns ONLY fixed search controls/categories. */
internal object SearchButtonIconStore {
    private const val FILE = "search_button_icons_v1.json"
    private const val MAX_BYTES = 16 * 1024
    fun decode(raw: String): Map<String, String> {
        require(raw.toByteArray(Charsets.UTF_8).size <= MAX_BYTES) { "按钮图标配置过大" }
        val root = JSONObject(raw)
        require(root.keys().asSequence().toSet() == setOf("schemaVersion", "icons")) { "按钮图标字段无效" }
        SearchValuePolicy.versionOne(root.opt("schemaVersion"))
        val obj = root.getJSONObject("icons")
        val values = obj.keys().asSequence().associateWith {
            SearchValuePolicy.text(obj.opt(it), "图标引用", 335)
        }
        return SearchButtonIconPolicy.validate(values)
    }
    @Synchronized fun read(context: Context): Map<String, String> =
        SearchAtomicFile.read(context, FILE)?.let(::decode) ?: emptyMap()

    @Synchronized fun update(context: Context, key: String, expected: String?, value: String?) {
        val next = SearchButtonIconPolicy.changed(read(context), key, expected, value)
        val raw = JSONObject().put("schemaVersion", 1).put("icons", JSONObject(next)).toString()
        decode(raw)
        SearchAtomicFile.write(context, FILE, raw)
    }
}
