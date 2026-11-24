package dev.omniflow.omniflow

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Ordered references only. Reading, editing and restoring this list never executes a target. */
internal object SearchQuickActionStore {
    const val LIMIT = 24
    private const val FILE = "search_quick_actions_v1.json"
    private var writeVersion = 0L
    data class Snapshot(val directory: String, val writeVersion: Long, val entries: List<Entry>)
    val tools = linkedMapOf("qr" to "扫一扫", "words" to "剪贴板分词", "search" to "回到搜索",
        "settings" to "设置", "advanced" to "高级 Intent 与 Shell")
    data class Entry(val id: String, val name: String, val kind: String, val target: String = "",
                     val owner: String = "", val enabled: Boolean = true) {
        val iconKey get() = "quick:$id"
        val glyph get() = when (kind) { "qr" -> "grid"; "words" -> "layers"; "settings" -> "settings"
            "search" -> "search"; "app" -> "app"; else -> "zap" }
        val fallback get() = if (kind == "app") "app:$target" else if (owner.isNotEmpty()) "app:$owner" else glyph
    }
    val defaults = listOf(
        Entry("946c6f82-c63f-4f1a-964f-7aa3c45c7bd2", "扫一扫", "qr"),
        Entry("380c12cc-352a-43e3-a566-78fcc98c8be3", "分词选词", "words"))
    fun validId(id: String) = runCatching { UUID.fromString(id).toString() == id }.getOrDefault(false)
    fun validate(rows: List<Entry>) {
        require(rows.size <= LIMIT && rows.map { it.id }.distinct().size == rows.size) { "动作区超过24项或身份重复" }
        rows.forEach { row ->
            require(validId(row.id)) { "动作身份无效" }
            require(row.name.isNotBlank() && row.name.length <= 80 && !row.name.any(Char::isISOControl)) { "动作名称为空或过长" }
            require(row.target.length <= 1600 && row.owner.length <= 255 &&
                !row.target.any(Char::isISOControl) && !row.owner.any(Char::isISOControl)) { "动作目标无效" }
            when (row.kind) {
                in tools -> require(row.target.isEmpty() && row.owner.isEmpty()) { "工具动作不能携带执行参数" }
                "app" -> require(SourceIconSpec.validPackage(row.target) && row.owner.isEmpty()) { "应用包名无效" }
                "rule" -> require(Regex("[A-Za-z0-9_-]{1,100}").matches(row.target) && row.owner.isEmpty()) { "规则引用无效" }
                "picked" -> require(row.target.isNotBlank() && row.target.length <= 200 && SourceIconSpec.validPackage(row.owner)) { "创建器引用无效" }
                "static" -> require(row.target.length == 64 && row.target.all { it in '0'..'9' || it in 'a'..'f' } &&
                    SourceIconSpec.validPackage(row.owner)) { "静态入口引用无效" }
                "system" -> require(row.target.isNotBlank() && row.target.length <= 1024 && SourceIconSpec.validPackage(row.owner)) { "系统入口引用无效" }
                else -> error("未知动作类型")
            }
        }
    }
    fun encode(rows: List<Entry>): String {
        validate(rows)
        return JSONObject().put("version", 1).put("actions", JSONArray().apply {
            rows.forEach { put(JSONObject().put("id", it.id).put("name", it.name).put("kind", it.kind)
                .put("target", it.target).put("owner", it.owner).put("enabled", it.enabled)) }
        }).toString()
    }
    fun decode(raw: String): List<Entry> {
        SearchImportPolicy.checkShape(raw)
        val root = JSONObject(raw)
        require(root.keys().asSequence().toSet() == setOf("version", "actions") && root.get("version") == 1) { "动作区格式或版本无效" }
        val rows = root.getJSONArray("actions")
        require(rows.length() <= LIMIT) { "动作区最多24项" }
        return (0 until rows.length()).map { index ->
            val row = rows.getJSONObject(index)
            require(row.keys().asSequence().toSet() == setOf("id", "name", "kind", "target", "owner", "enabled")) { "动作区含未知字段" }
            fun text(key: String) = row.get(key) as? String ?: error("动作字段必须是文本")
            Entry(text("id"), text("name"), text("kind"), text("target"), text("owner"),
                row.get("enabled") as? Boolean ?: error("动作启用状态无效"))
        }.also(::validate)
    }
    @Synchronized fun read(context: Context): List<Entry> = SearchAtomicFile.read(context, FILE)?.let(::decode) ?: defaults
    @Synchronized fun snapshot(context: Context) = Snapshot(context.filesDir.absolutePath, writeVersion, read(context))
    @Synchronized fun replace(context: Context, expected: List<Entry>, next: List<Entry>) {
        require(read(context) == expected) { "动作区已在其他页面变化，请刷新后重试" }
        val payload = encode(next)
        // Restore previews are process-local. A write of the same layout also invalidates them.
        writeVersion++
        SearchAtomicFile.write(context, FILE, payload)
    }
    fun merge(current: List<Entry>, incoming: List<Entry>, mode: SearchImportPolicy.Mode): List<Entry> {
        validate(current); validate(incoming)
        val plan = SearchImportPolicy.plan(current, incoming, { it.id }, mode, LIMIT)
        if (mode == SearchImportPolicy.Mode.KEEP_CURRENT) return plan.merged
        // Restore the incoming relative order, retaining unrelated local actions afterwards.
        val imported = incoming.map { it.id }.toSet()
        return incoming + current.filter { it.id !in imported }
    }
}
