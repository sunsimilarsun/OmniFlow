package dev.omniflow.omniflow

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Strict bounded JSON edge for Config/home-layout.json.
 * No Context, SAF, AppWidgetHost, SharedPreferences or database access.
 */
internal object HomePortableLayoutJson {
    private fun jsonValue(value: Any?): Any = when (value) {
        null -> JSONObject.NULL
        is Map<*, *> -> JSONObject().also { out ->
            value.forEach { (key, nested) ->
                require(key is String) { "BAD_JSON_KEY" }
                out.put(key, jsonValue(nested))
            }
        }
        is List<*> -> JSONArray().also { out ->
            value.forEach { out.put(jsonValue(it)) }
        }
        is Int, is Long, is Boolean, is String -> value
        else -> throw HomePortableError("UNSUPPORTED_JSON_VALUE")
    }

    private fun parsed(value: Any?, depth: Int): Any? {
        if (depth > 8) throw HomePortableError("JSON_DEPTH_EXCEEDED")
        return when (value) {
            null, JSONObject.NULL -> null
            is JSONObject -> value.keys().asSequence().associateWith { key ->
                parsed(value.get(key), depth + 1)
            }
            is JSONArray -> {
                if (value.length() > 256) throw HomePortableError("JSON_ARRAY_TOO_LARGE")
                (0 until value.length()).map { parsed(value.get(it), depth + 1) }
            }
            is Int, is Long, is Boolean, is String -> value
            else -> throw HomePortableError("UNSUPPORTED_JSON_VALUE")
        }
    }

    fun encode(layout: HomePortableLayout): String {
        val raw = HomePortableLayoutCodec.encode(layout)
        val json = (jsonValue(raw) as JSONObject).toString()
        if (json.toByteArray(Charsets.UTF_8).size > HomePortableLayoutCodec.MAX_BYTES)
            throw HomePortableError("LAYOUT_TOO_LARGE")
        return json
    }

    fun decode(json: String): HomePortableLayout {
        if (json.toByteArray(Charsets.UTF_8).size > HomePortableLayoutCodec.MAX_BYTES)
            throw HomePortableError("LAYOUT_TOO_LARGE")
        val raw = try { parsed(JSONObject(json), 0) as Map<*, *> }
        catch (error: JSONException) { throw HomePortableError("BAD_JSON") }
        return HomePortableLayoutCodec.decode(raw)
    }
}
