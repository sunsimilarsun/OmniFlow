package dev.omniflow.actions

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.util.UUID

data class SavedFlow(val id: String, val version: Long, val preset: Preset)
enum class RecordType(val code: String, val title: String) {
    REPLACED("replaced", "已替换本页原文"),
    SAMPLE("sample", "示例文字已在本页替换"),
    UNDONE("undo", "已撤销本页修改"),
    REDONE("redo", "已重做本页修改"),
    REQUEST("request", "曾请求系统分享，结果未知"),
    CHOOSER("chooser", "已请求系统选择目标，发送情况未知"),
    NO_TARGET("no_target", "没有可接收纯文本的应用"),
    UNAVAILABLE("unavailable", "无法打开系统分享")
}

data class LogEntry(val id: String, val time: Long, val kind: RecordType, val operations: List<Operation>)

object StepCodec {
    fun encode(steps: List<Step>): String {
        TextFlow.validate(steps, requireEnabled = false)
        return JSONArray().apply {
            steps.forEach {
                put(JSONObject().put("type", it.operation.key).put("keyword", it.keyword).put("enabled", it.enabled))
            }
        }.toString()
    }

    fun decode(value: String): List<Step> {
        val failure = InvalidFlow("这份流程的格式不受支持，未应用任何步骤。")
        if (value.length > 8_192) throw failure
        try {
            val array = JSONArray(value)
            if (array.length() !in 1..TextFlow.MAX_STEPS) throw failure
            val result = List(array.length()) { i ->
                val obj = array.getJSONObject(i)
                if (obj.length() != 3) throw failure
                val op = Operation.fromKey(obj.get("type") as? String ?: throw failure) ?: throw failure
                Step(op, obj.get("keyword") as? String ?: throw failure, obj.get("enabled") as? Boolean ?: throw failure)
            }
            TextFlow.validate(result, requireEnabled = false)
            return result
        } catch (_: JSONException) {
            throw failure
        }
    }
}

/**
 * No source text, operation output, recipient, or share payload is written to
 * this database. Only a user-saved definition may contain a filter keyword.
 */
class LocalBook(context: Context) : SQLiteOpenHelper(context.applicationContext, FILE, null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE flows (
            id TEXT PRIMARY KEY NOT NULL, name TEXT NOT NULL UNIQUE,
            revision INTEGER NOT NULL, body TEXT NOT NULL)""")
        db.execSQL("""CREATE TABLE receipts (
            seq INTEGER PRIMARY KEY AUTOINCREMENT, token TEXT NOT NULL UNIQUE,
            created INTEGER NOT NULL, state TEXT NOT NULL, steps TEXT NOT NULL)""")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        throw InvalidFlow("本地数据版本不匹配，请保留原数据。")
    }

    fun list(): List<SavedFlow> =
        readableDatabase.rawQuery("SELECT id,revision,name,body FROM flows ORDER BY rowid DESC", null).use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.readFlow()) }
        }

    fun lookup(id: String): SavedFlow? =
        readableDatabase.rawQuery("SELECT id,revision,name,body FROM flows WHERE id=?", arrayOf(id)).use { cursor ->
            if (cursor.moveToFirst()) cursor.readFlow() else null
        }

    private fun Cursor.readFlow() = SavedFlow(
        getString(0), getLong(1), Preset(TextFlow.cleanName(getString(2)), StepCodec.decode(getString(3)))
    )

    fun save(preset: Preset, existing: String? = null, expected: Long = 0L): SavedFlow {
        val title = TextFlow.cleanName(preset.name)
        val encoded = StepCodec.encode(preset.steps)
        val id = existing ?: UUID.randomUUID().toString()
        val version = if (existing == null) 1L else expected + 1
        val values = ContentValues().apply {
            put("name", title)
            put("revision", version)
            put("body", encoded)
        }
        return try {
            transaction { db ->
                if (existing == null) {
                    val count = db.rawQuery("SELECT count(*) FROM flows", null).use { it.moveToFirst(); it.getInt(0) }
                    if (count >= TextFlow.MAX_SAVED) throw InvalidFlow("最多保存 ${TextFlow.MAX_SAVED} 份流程，请先删除不用的流程。")
                    values.put("id", id)
                    db.insertOrThrow("flows", null, values)
                } else if (db.update("flows", values, "id=? AND revision=?", arrayOf(id, expected.toString())) != 1) {
                    throw InvalidFlow("流程已在其他窗口更改或删除，请重新载入或另存为。")
                }
                SavedFlow(id, version, Preset(title, preset.steps.toList()))
            }
        } catch (_: SQLiteConstraintException) {
            throw InvalidFlow("已有同名流程，请换一个名称。")
        }
    }

    fun remove(flow: SavedFlow) {
        if (writableDatabase.delete("flows", "id=? AND revision=?", arrayOf(flow.id, flow.version.toString())) != 1)
            throw InvalidFlow("流程已发生变化，请重新打开流程库。")
    }

    fun record(kind: RecordType, operations: List<Operation>, token: String = UUID.randomUUID().toString()): Boolean {
        require(operations.size <= TextFlow.MAX_STEPS)
        val values = ContentValues().apply {
            put("token", token)
            put("created", System.currentTimeMillis())
            put("state", kind.code)
            put("steps", operations.joinToString(",") { it.key })
        }
        return transaction { db ->
            val inserted = db.insertWithOnConflict("receipts", null, values, SQLiteDatabase.CONFLICT_IGNORE) != -1L
            if (inserted) db.execSQL("DELETE FROM receipts WHERE seq NOT IN (SELECT seq FROM receipts ORDER BY seq DESC LIMIT 50)")
            inserted
        }
    }

    fun concludeRequest(token: String, kind: RecordType): Boolean {
        require(kind in setOf(RecordType.CHOOSER, RecordType.NO_TARGET, RecordType.UNAVAILABLE))
        val update = ContentValues().apply { put("state", kind.code) }
        return writableDatabase.update("receipts", update, "token=? AND state=?", arrayOf(token, RecordType.REQUEST.code)) == 1
    }

    fun history(): List<LogEntry> = readableDatabase.rawQuery(
        "SELECT token,created,state,steps FROM receipts ORDER BY seq DESC LIMIT 50", null
    ).use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                val state = RecordType.entries.firstOrNull { it.code == cursor.getString(2) } ?: continue
                val codes = cursor.getString(3).split(',').mapNotNull { Operation.fromKey(it) }
                add(LogEntry(cursor.getString(0), cursor.getLong(1), state, codes))
            }
        }
    }

    fun clearHistory() {
        writableDatabase.delete("receipts", null, null)
    }

    private fun <T> transaction(block: (SQLiteDatabase) -> T): T {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val result = block(db)
            db.setTransactionSuccessful()
            return result
        } finally {
            db.endTransaction()
        }
    }

    companion object { const val FILE = "actions_local_v1.db" }
}
