package dev.omniflow.omniflow

import android.content.Context
import org.json.JSONObject

/** One native owner; do not read/write Flutter's DataStore. Call only on a worker. */
object OmniUiPreferences {
    private const val FILE = "omniflow_ui_preferences_v1"
    private const val KEY = "search_surface"
    @Volatile private var snapshot: SearchUiPreferences? = null
    fun peek() = snapshot ?: SearchUiPreferences()

    @Synchronized fun read(context: Context): SearchUiPreferences {
        val raw = context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(KEY, null)
        if (raw == null) return SearchUiPreferences().also { snapshot = it }
        require(raw.toByteArray(Charsets.UTF_8).size <= SearchRuleLimits.APPEARANCE_BYTES) { "搜索外观配置过大，未覆盖原数据" }
        val json = JSONObject(raw)
        fun objectMap(obj: JSONObject) = obj.keys().asSequence().associateWith { key ->
            obj.opt(key).takeUnless { it === JSONObject.NULL }
        }
        val map = objectMap(json).toMutableMap()
        map["scopes"] = objectMap(json.getJSONObject("scopes"))
        map["sourceIcons"] = objectMap(json.getJSONObject("sourceIcons"))
        return SearchUiPreferences.parse(map).also { snapshot = it }
    }

    @Synchronized fun write(context: Context, value: SearchUiPreferences) {
        SearchUiPreferences.parse(value.toWire())
        val json = JSONObject().put("schemaVersion", 1).put("theme", value.theme.wire)
            .put("defaultRuleId", value.defaultRuleId ?: JSONObject.NULL)
            .put("scopes", JSONObject(mapOf("apps" to value.scopes.apps,
                "contacts" to value.scopes.contacts, "calendar" to value.scopes.calendar,
                "content" to value.scopes.content, "memos" to value.scopes.memos,
                "todos" to value.scopes.todos)))
            .put("sourceIcons", JSONObject(value.sourceIcons))
            .put("showSourceLabels", value.showSourceLabels)
        require(json.toString().toByteArray(Charsets.UTF_8).size <= SearchRuleLimits.APPEARANCE_BYTES) { "搜索外观配置过大，未覆盖原数据" }
        check(context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putString(KEY, json.toString()).commit()) { "搜索外观未保存" }
        snapshot = value
    }

    /** Native menu mutations merge with the newest saved preferences atomically. */
    @Synchronized fun update(context: Context,
        transform: (SearchUiPreferences) -> SearchUiPreferences): SearchUiPreferences {
        val updated = transform(read(context))
        write(context, updated)
        return updated
    }
}
