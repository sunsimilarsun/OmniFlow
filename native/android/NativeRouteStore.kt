package dev.omniflow.omniflow

import android.content.Context
import android.net.Uri
import org.json.JSONObject
import java.io.File

/**
 * Read-only compatibility adapter for the existing Flutter SharedPreferencesAsync
 * DataStore Preferences file. It never writes or instantiates a second DataStore
 * for FlutterSharedPreferences (which would conflict with the Flutter plugin).
 *
 * P1 will replace this adapter with a shared, versioned native repository.
 */
internal object NativeRouteStore {
    private const val KEY = "omniflow.router.rules.v1"
    private const val MAX_BYTES = 1024 * 1024
    // Process-local, immutable snapshot. File metadata is checked off the UI thread.
    // The Flutter preferences plugin remains the only writer during P0.5.
    private data class Stamp(val exists: Boolean, val size: Long, val modified: Long)
    private data class Snapshot(val stamp: Stamp, val rules: List<Rule>)
    @Volatile private var snapshot: Snapshot? = null

    private fun storageFile(context: Context): File =
        File(context.filesDir, "datastore/FlutterSharedPreferences.preferences_pb")

    private fun stamp(file: File): Stamp =
        if (file.exists()) Stamp(true, file.length(), file.lastModified())
        else Stamp(false, 0L, 0L)

    /** Safe to call from the Activity main thread: does not touch disk. */
    fun peekCached(): List<Rule>? = snapshot?.rules

    /** Call from a worker only. Re-parse only when the backing file changes. */
    fun loadCached(context: Context): List<Rule> {
        val file = storageFile(context)
        val current = stamp(file)
        snapshot?.let { if (it.stamp == current) return it.rules }
        return synchronized(this) {
            snapshot?.let { if (it.stamp == current) return@synchronized it.rules }
            try {
                val rules = load(context).toList()
                snapshot = Snapshot(stamp(file), rules)
                rules
            } catch (error: Exception) {
                // Never show an old cache as valid when the configuration is corrupt.
                snapshot = null
                throw error
            }
        }
    }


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

    fun load(context: Context): List<Rule> {
        val file = storageFile(context)
        if (!file.exists()) return defaults()
        if (file.length() > MAX_BYTES) throw IllegalArgumentException("规则存储文件过大")
        val raw = file.readBytes()
        val jsonText = PreferenceProtoReader.stringForKey(raw, KEY) ?: return defaults()
        if (jsonText.length > 524288) throw IllegalArgumentException("规则配置超过 512KB")
        val root = JSONObject(jsonText)
        val version = root.getInt("schemaVersion")
        require(version == 1 || version == 2) { "不支持的规则配置版本：" + version }
        val array = root.getJSONArray("rules")
        require(array.length() in 1..200) { "规则数量不符合要求" }
        val ids = mutableSetOf<String>()
        val aliases = mutableSetOf<String>()
        val rules = (0 until array.length()).map { i ->
            val json = array.getJSONObject(i)
            val rule = Rule(
                id = json.getString("id"),
                name = json.getString("name"),
                alias = json.optString("alias", ""),
                urlTemplate = json.optString("urlTemplate", ""),
                mode = json.getString("mode"),
                actionType = json.optString("actionType", "url"),
                packageName = json.optString("packageName").takeIf { it.isNotEmpty() && it != "null" },
                targetClass = json.optString("targetClass").takeIf { it.isNotEmpty() && it != "null" },
                enabled = json.optBoolean("enabled", true),
                iconKey = json.optString("iconKey", "globe").take(32)
            )
            require(rule.id.isNotBlank() && rule.name.isNotBlank()) { "规则 ID 或名称无效" }
            require(ids.add(rule.id)) { "规则 ID 重复" }
            if (rule.alias.isNotEmpty()) require(aliases.add(rule.alias.lowercase())) { "规则别名重复" }
            require(rule.mode in setOf("system", "specifiedApp", "internalBrowser")) { "无效路由模式" }
            require(rule.actionType in setOf("url", "activity")) { "无效动作类型" }
            rule
        }
        return rules.filter { it.enabled }
    }

    fun defaults() = listOf(
        Rule("google", "Google", "g", "https://www.google.com/search?q={query}", "system"),
        Rule("bing", "Bing", "bing", "https://www.bing.com/search?q={query}", "system"),
        Rule("bilibili", "B站", "b", "https://search.bilibili.com/all?keyword={query}", "system"),
        Rule("zhihu", "知乎", "zh", "https://www.zhihu.com/search?type=content&q={query}", "system")
    )

    /**
     * Match Dart Uri.encodeComponent rather than Android Uri.encode, whose
     * larger safe-character set would leak &, +, = and # into URL queries.
     */
    internal fun encodeQueryComponent(text: String): String = buildString {
        val hex = "0123456789ABCDEF"
        for (byte in text.toByteArray(Charsets.UTF_8)) {
            val b = byte.toInt() and 0xFF
            val safe = b in 65..90 || b in 97..122 || b in 48..57 ||
                b.toChar() in "-_.!~*'()"
            if (safe) {
                append(b.toChar())
            } else {
                append('%')
                append(hex[b shr 4])
                append(hex[b and 15])
            }
        }
    }

    data class Resolved(val rule: Rule, val url: String)

    fun resolve(input: String, selected: Rule, rules: List<Rule>, honorAlias: Boolean): Resolved {
        var query = input.trim()
        var rule = selected
        if (honorAlias) {
            val match = Regex("^([a-zA-Z0-9_-]{1,20})\\s+([\\s\\S]+)$").find(query)
            if (match != null) {
                val alias = match.groupValues[1]
                val found = rules.firstOrNull { it.alias.equals(alias, ignoreCase = true) && it.alias.isNotEmpty() }
                if (found != null) {
                    rule = found
                    query = match.groupValues[2].trim()
                }
            }
        }
        if (!honorAlias && rule.alias.isNotEmpty()) {
            val prefix = rule.alias + " "
            if (query.startsWith(prefix, ignoreCase = true)) {
                query = query.substring(prefix.length).trim()
            }
        }
        if (rule.actionType == "activity") return Resolved(rule, "")
        val direct = Uri.parse(query)
        val url = if ((direct.scheme == "http" || direct.scheme == "https") && !direct.host.isNullOrBlank()) {
            query
        } else {
            if (query.isEmpty() && rule.urlTemplate.contains("{query}")) {
                throw IllegalArgumentException("搜索关键词不能为空")
            }
            rule.urlTemplate.replace("{query}", encodeQueryComponent(query))
        }
        val uri = Uri.parse(url)
        val scheme = uri.scheme?.lowercase() ?: throw IllegalArgumentException("规则 URL 缺少协议")
        require(scheme !in setOf("file", "javascript", "data", "content", "intent", "shell")) {
            "此 URL 协议不受支持"
        }
        require(uri.userInfo.isNullOrBlank()) { "URL 不允许包含账户信息" }
        if (scheme == "http" || scheme == "https") {
            require(!uri.host.isNullOrBlank()) { "HTTP URL 缺少域名" }
        }
        if (rule.mode == "internalBrowser") require(scheme in setOf("http", "https")) {
            "内置浏览器仅支持 HTTP(S)"
        }
        if (rule.mode == "specifiedApp") require(!rule.packageName.isNullOrBlank()) {
            "指定 App 模式未设置包名"
        }
        return Resolved(rule, url)
    }
}

/** Minimal protobuf wire reader for AndroidX DataStore's Preferences.proto.
 * Only reads string (field 5); unknown fields are skipped.
 * This is a read-only transition adapter, not a general protobuf implementation.
 */
internal object PreferenceProtoReader {
    fun stringForKey(bytes: ByteArray, key: String): String? {
        val prefs = Wire(bytes)
        while (prefs.remaining()) {
            val tag = prefs.tag()
            if (tag == 0) throw IllegalArgumentException("无效 DataStore 文件")
            if (tag ushr 3 == 1 && tag and 7 == 2) {
                val entry = Wire(prefs.fieldBytes())
                var name: String? = null
                var value: String? = null
                while (entry.remaining()) {
                    val e = entry.tag()
                    when {
                        e ushr 3 == 1 && e and 7 == 2 -> name = entry.fieldBytes().toString(Charsets.UTF_8)
                        e ushr 3 == 2 && e and 7 == 2 -> {
                            val v = Wire(entry.fieldBytes())
                            while (v.remaining()) {
                                val vt = v.tag()
                                if (vt ushr 3 == 5 && vt and 7 == 2) {
                                    value = v.fieldBytes().toString(Charsets.UTF_8)
                                } else v.skip(vt and 7)
                            }
                        }
                        else -> entry.skip(e and 7)
                    }
                }
                if (name == key) return value
            } else prefs.skip(tag and 7)
        }
        return null
    }

    private class Wire(private val data: ByteArray) {
        private var pos = 0
        fun remaining(): Boolean = pos < data.size
        fun tag(): Int = number().toInt()
        private fun number(): Long {
            var value = 0L
            for (shift in 0..63 step 7) {
                require(pos < data.size) { "损坏的 DataStore 编码" }
                val byte = data[pos++].toInt() and 0xff
                value = value or ((byte and 127).toLong() shl shift)
                if (byte and 128 == 0) return value
            }
            throw IllegalArgumentException("DataStore varint 过长")
        }
        fun fieldBytes(): ByteArray {
            val count = number()
            require(count in 0..(data.size - pos).toLong()) { "DataStore 字段长度无效" }
            val result = data.copyOfRange(pos, pos + count.toInt())
            pos += count.toInt()
            return result
        }
        fun skip(wire: Int) {
            when (wire) {
                0 -> number()
                1 -> { require(pos + 8 <= data.size); pos += 8 }
                2 -> fieldBytes()
                5 -> { require(pos + 4 <= data.size); pos += 4 }
                else -> throw IllegalArgumentException("未知的 DataStore wire 类型")
            }
        }
    }
}
