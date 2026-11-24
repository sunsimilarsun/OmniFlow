package dev.omniflow.omniflow

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject
import java.security.MessageDigest
import java.util.Collections
import java.util.UUID

/** Imported fixed links are candidates only. This store never queries apps or saves executable routes. */
internal object SearchImportedShortcutRegistry {
    private const val PREF = "search_app_shortcut_candidates_v1"
    private const val KEY = "candidates"
    private const val NONCE = "write_nonce"
    private const val EMPTY = "{\"schemaVersion\":1,\"shortcuts\":[]}"
    private const val MAX_BYTES = 128 * 1024
    internal const val MAX_ENTRIES = 64
    private val ID = Regex("[a-z][a-z0-9_-]{2,63}")
    private val PACKAGE = Regex("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)+")
    private val ENCODED_BRACE = Regex("%7[bd]", RegexOption.IGNORE_CASE)

    data class Entry(val id: String, val name: String, val packageName: String, val uri: String)
    data class Snapshot(val entries: List<Entry>, val revision: String, val identity: String)
    private data class Stored(val raw: String?, val nonce: String?)
    @Volatile private var published: Snapshot? = null

    private fun keys(value: JSONObject) = value.keys().asSequence().toSet()

    fun parse(raw: String): List<Entry> {
        require(raw.toByteArray(Charsets.UTF_8).size <= MAX_BYTES) { "快捷入口候选 JSON 超过 128 KiB" }
        SearchImportPolicy.checkShape(raw)
        val root = JSONObject(raw)
        require(keys(root) == setOf("schemaVersion", "shortcuts") &&
            root.opt("schemaVersion") is Int && root.getInt("schemaVersion") == 1) {
            "快捷入口候选版本或字段无效"
        }
        val rows = root.getJSONArray("shortcuts")
        require(rows.length() <= MAX_ENTRIES) { "快捷入口候选不能超过 64 条" }
        val ids = hashSetOf<String>()
        val targets = hashSetOf<Pair<String, String>>()
        return (0 until rows.length()).map { index ->
            val value = rows.getJSONObject(index)
            val fields = setOf("id", "name", "packageName", "uri")
            require(keys(value) == fields && fields.all { value.opt(it) is String }) {
                "快捷入口候选只能包含 id、name、packageName、uri 四个文本字段"
            }
            Entry(value.getString("id"), value.getString("name"), value.getString("packageName"),
                value.getString("uri")).also { entry ->
                validate(entry)
                require(ids.add(entry.id)) { "快捷入口候选 ID 重复" }
                require(targets.add(entry.packageName to entry.uri)) { "快捷入口候选目标重复" }
            }
        }
    }

    private fun rule(entry: Entry, id: String) = NativeRouteStore.Rule(id, entry.name, "", entry.uri,
        "specifiedApp", "deepLink", packageName = entry.packageName, iconKey = "app", showInDock = false)

    private fun validate(entry: Entry) {
        require(ID.matches(entry.id)) { "快捷入口候选 ID 无效" }
        require(entry.name.isNotBlank() && entry.name.length <= 60 &&
            entry.name.none { Character.isISOControl(it) }) { "快捷入口候选名称无效" }
        require(entry.packageName.length <= 200 && PACKAGE.matches(entry.packageName)) {
            "快捷入口候选包名无效"
        }
        require(entry.uri.isNotBlank() && entry.uri.length <= 4096 &&
            entry.uri.none { Character.isISOControl(it) || it == '{' || it == '}' } &&
            !ENCODED_BRACE.containsMatchIn(entry.uri)) { "快捷入口必须使用已填好的固定 URI，不能包含占位符" }
        NativeRouteStore.validateAll(listOf(rule(entry, entry.id)))
    }

    fun toRule(entry: Entry): NativeRouteStore.Rule {
        validate(entry)
        return rule(entry, UUID.randomUUID().toString())
    }

    private fun identity(context: Context) = context.packageName + "\n" + context.applicationInfo.dataDir
    private fun prefs(context: Context) = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    /** Read both fields from one SharedPreferences snapshot, not two independently changing reads. */
    private fun stored(prefs: SharedPreferences): Stored {
        val values = prefs.all
        require(!values.containsKey(KEY) || values[KEY] is String) { "快捷入口候选存储类型无效" }
        require(!values.containsKey(NONCE) || values[NONCE] is String) { "快捷入口候选写入回执无效" }
        val raw = values[KEY] as? String
        val nonce = values[NONCE] as? String
        require(raw != null || nonce == null) { "快捷入口候选清单缺失，原写入回执已保留" }
        return Stored(raw, nonce)
    }

    private fun revision(value: Stored): String {
        fun field(text: String?) = if (text == null) "absent;" else "${text.length}:$text;"
        return MessageDigest.getInstance("SHA-256").digest(
            (field(value.raw) + field(value.nonce)).toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    fun validateCustom(context: Context, raw: String): List<Entry> {
        val entries = parse(raw)
        require(entries.none { it.packageName == context.packageName }) { "快捷入口候选不能指向 Search 自身" }
        return entries
    }

    private fun checked(context: Context, value: Stored): Snapshot {
        val entries = validateCustom(context, value.raw ?: EMPTY)
        return Snapshot(Collections.unmodifiableList(entries.toList()), revision(value), identity(context))
    }

    /** Corrupt input invalidates in-flight selections, but the original bytes remain exportable. */
    @Synchronized fun load(context: Context): Snapshot = try {
        checked(context, stored(prefs(context))).also { published = it }
    } catch (error: Exception) {
        published = null
        throw error
    }

    @Synchronized fun exportCustom(context: Context): String =
        prefs(context).getString(KEY, null) ?: EMPTY

    /** Replace only candidates. An equal JSON import still has a fresh revision. */
    @JvmOverloads
    @Synchronized fun replaceCustom(context: Context, raw: String, expected: Snapshot? = null): Int {
        val entries = validateCustom(context, raw)
        val current = load(context) // Never turn an unreadable library into an empty one before replacement.
        if (expected != null) SearchImportPolicy.requireUnchanged(expected, current)
        val preferences = prefs(context)
        val next = Stored(raw, UUID.randomUUID().toString())
        published = null // A failed or unconfirmed commit must not leave old selections executable.
        check(preferences.edit().putString(KEY, next.raw).putString(NONCE, next.nonce).commit()) {
            "快捷入口候选保存结果未确认，请重新读取并核对"
        }
        val actual = stored(preferences)
        check(actual == next) { "快捷入口候选保存回读不一致，请重新读取并核对" }
        val confirmed = checked(context, actual)
        check(confirmed.entries == entries) { "快捷入口候选保存内容不一致，请重新读取并核对" }
        published = confirmed
        return entries.size
    }

    @Synchronized fun requireCurrent(context: Context, entry: Entry): Snapshot = load(context).also { snapshot ->
        require(snapshot.entries.singleOrNull { it.id == entry.id } == entry) {
            "导入的快捷入口候选已改变或移除，请重新打开列表"
        }
    }

    /** Final dispatch gate: no disk I/O or PackageManager calls on the main thread. */
    fun isCurrent(snapshot: Snapshot): Boolean = published == snapshot
}
