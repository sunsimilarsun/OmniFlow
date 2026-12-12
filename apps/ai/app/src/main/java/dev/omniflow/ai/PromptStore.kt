package dev.omniflow.ai

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.DatabaseErrorHandler
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONObject

internal data class Item(
    val id: String, val title: String, val subtitle: String, val revision: Long, val updated: Long,
)
internal data class Page(val items: List<Item>, val total: Long)

/** Private database. No hosted-module calls, implicit migration or destructive fallback. */
internal class PromptStore(context: Context) : SQLiteOpenHelper(
    context.applicationContext, DATABASE, null, 1,
    DatabaseErrorHandler { throw SQLiteException("Cannot read the local prompt database") },
) {
    companion object {
        const val DATABASE = "offline-prompts.db"
        private const val TABLE = "documents"
        private const val CHANGED = "记录已被修改或删除。请返回列表重新打开，未覆盖新内容。"
    }

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.rawQuery("PRAGMA secure_delete=ON", null).use { it.moveToFirst() }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE documents (
                id TEXT NOT NULL PRIMARY KEY,
                kind TEXT NOT NULL CHECK (kind IN ('TEMPLATE','DRAFT','HISTORY')),
                revision INTEGER NOT NULL CHECK (revision > 0),
                updated INTEGER NOT NULL, title TEXT NOT NULL, pattern TEXT NOT NULL,
                inputs TEXT NOT NULL, origin_id TEXT NOT NULL, origin_revision INTEGER NOT NULL,
                origin_title TEXT NOT NULL, expanded TEXT NOT NULL, digest TEXT NOT NULL,
                receipt TEXT UNIQUE
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX doc_timeline ON documents(kind, updated DESC)")
        db.execSQL("CREATE UNIQUE INDEX template_titles ON documents(title COLLATE NOCASE) WHERE kind='TEMPLATE'")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        throw SQLiteException("Unsupported schema version")
    }

    private inline fun <T> transaction(block: (SQLiteDatabase) -> T): T {
        val db = writableDatabase
        db.beginTransaction()
        return try {
            val value = block(db)
            db.setTransactionSuccessful()
            value
        } finally {
            db.endTransaction()
        }
    }

    private fun row(doc: Document) = ContentValues().apply {
        put("id", doc.id)
        put("kind", doc.kind.name)
        put("revision", doc.revision)
        put("updated", doc.updated)
        put("title", doc.title)
        put("pattern", doc.pattern)
        put("inputs", JSONObject(doc.inputs).toString())
        put("origin_id", doc.originId)
        put("origin_revision", doc.originRevision)
        put("origin_title", doc.originTitle)
        put("expanded", doc.expanded)
        put("digest", doc.digest)
        put("receipt", doc.receipt)
    }

    private fun Cursor.document(): Document {
        fun text(name: String): String = getString(getColumnIndexOrThrow(name))
        fun number(name: String) = getLong(getColumnIndexOrThrow(name))
        val obj = JSONObject(text("inputs"))
        val fields = linkedMapOf<String, String>()
        for (key in obj.keys()) {
            fields[key] = obj.get(key) as? String ?: throw Problem("草稿字段损坏，已停止操作。")
        }
        val document = Document(
            kind = Kind.valueOf(text("kind")), id = text("id"), title = text("title"),
            revision = number("revision"), updated = number("updated"), pattern = text("pattern"),
            inputs = fields, originId = text("origin_id"), originRevision = number("origin_revision"),
            originTitle = text("origin_title"), expanded = text("expanded"), digest = text("digest"),
            receipt = getString(getColumnIndexOrThrow("receipt")),
        )
        document.validateForSave()
        return document
    }

    private fun lookup(db: SQLiteDatabase, id: String): Document? =
        db.query(TABLE, null, "id=?", arrayOf(id), null, null, null).use {
            if (it.moveToFirst()) it.document() else null
        }

    fun get(id: String): Document = Presets.find(id) ?: lookup(readableDatabase, id) ?: throw Problem(CHANGED)

    fun list(kind: Kind, filter: String = "", limit: Int = 24): Page {
        val term = filter.trim()
        val db = readableDatabase
        val where = if (term.isEmpty()) "kind=?" else
            "kind=? AND (instr(lower(title),lower(?))>0 OR instr(lower(origin_title),lower(?))>0)"
        val args = if (term.isEmpty()) arrayOf(kind.name) else arrayOf(kind.name, term, term)
        val total = DatabaseUtils.queryNumEntries(db, TABLE, where, args)
        val list = mutableListOf<Item>()
        db.query(
            TABLE, arrayOf("id", "title", "origin_title", "revision", "updated"),
            where, args, null, null, "updated DESC, rowid DESC", limit.coerceAtLeast(1).toString(),
        ).use { c ->
            while (c.moveToNext()) {
                list += Item(c.getString(0), c.getString(1), c.getString(2), c.getLong(3), c.getLong(4))
            }
        }
        return Page(list, total)
    }

    /** Insert or update exactly one template/draft. Replaying a no-op does not bump the revision. */
    fun save(current: Document): Document {
        if (current.builtin || current.kind == Kind.HISTORY) throw Problem("请先创建副本再编辑。")
        val normalized = current.copy(
            title = current.title.trim().ifBlank { if (current.kind == Kind.DRAFT) "未命名草稿" else "" },
            inputs = current.inputs.toMap(),
        )
        normalized.validateForSave()
        return transaction { db ->
            val existing = lookup(db, normalized.id)
            if ((existing?.revision ?: 0L) != normalized.revision ||
                (existing != null && existing.kind != normalized.kind)) throw Problem(CHANGED)
            if (normalized.kind == Kind.TEMPLATE) {
                val duplicate = Presets.templates.any { it.title.equals(normalized.title, ignoreCase = true) } ||
                    DatabaseUtils.queryNumEntries(
                        db, TABLE, "kind='TEMPLATE' AND title=? COLLATE NOCASE AND id<>?",
                        arrayOf(normalized.title, normalized.id),
                    ) > 0
                if (duplicate) throw Problem("已有同名模板，请换个名称。", Document.TITLE)
            }
            if (existing != null && existing == normalized.copy(updated = existing.updated)) {
                return@transaction existing
            }
            val next = normalized.copy(
                revision = normalized.revision + 1,
                updated = System.currentTimeMillis(),
            )
            if (existing == null) {
                db.insertOrThrow(TABLE, null, row(next))
            } else {
                val changed = db.update(
                    TABLE, row(next), "id=? AND revision=?", arrayOf(existing.id, existing.revision.toString()),
                )
                if (changed != 1) throw Problem(CHANGED)
            }
            next
        }
    }

    /** Only an explicit 'save to history' calls this method. Verify the exact displayed snapshot. */
    fun archive(draftId: String, revision: Long, preview: String): Document = transaction { db ->
        val source = lookup(db, draftId) ?: throw Problem(CHANGED)
        if (source.kind != Kind.DRAFT || source.revision != revision || source.render() != preview) {
            throw Problem("草稿已变化，请重新预览再保存。")
        }
        val stamp = "$draftId/$revision"
        db.query(TABLE, null, "receipt=?", arrayOf(stamp), null, null, null).use {
            if (it.moveToFirst()) return@transaction it.document()
        }
        val record = Document(
            kind = Kind.HISTORY, title = source.title, pattern = source.pattern,
            inputs = Pattern.parse(source.pattern).names.associateWith { source.inputs.getValue(it) },
            originId = source.originId, originRevision = source.originRevision, originTitle = source.originTitle,
            expanded = preview, digest = Document.sha256(preview), receipt = stamp,
            revision = 1, updated = System.currentTimeMillis(),
        )
        record.validateForSave()
        db.insertOrThrow(TABLE, null, row(record))
        record
    }

    fun remove(doc: Document) {
        if (doc.builtin) throw Problem("内置模板只读。")
        transaction { db ->
            val changed = db.delete(
                TABLE, "id=? AND revision=? AND kind=?",
                arrayOf(doc.id, doc.revision.toString(), doc.kind.name),
            )
            if (changed != 1) throw Problem(CHANGED)
        }
    }

    /** Confirm exactly what was visible. A newly saved entry must not disappear with an old prompt. */
    fun historyKeys(): Set<String> =
        readableDatabase.rawQuery("SELECT id FROM documents WHERE kind='HISTORY'", null).use {
            buildSet { while (it.moveToNext()) add(it.getString(0)) }
        }

    fun clearHistory(expected: Set<String>) = transaction { db ->
        if (expected != historyKeys()) throw Problem("历史列表已变化。请重新确认。")
        db.delete(TABLE, "kind=?", arrayOf(Kind.HISTORY.name))
    }
}

/** A single editor may queue multiple snapshots before the first disk callback returns. */
internal class DraftStream(initial: Document) {
    @Volatile var head: Document = initial
        private set

    @Synchronized fun save(store: PromptStore, snapshot: Document): Document {
        require(snapshot.kind == Kind.DRAFT && snapshot.id == head.id)
        return store.save(snapshot.copy(revision = head.revision)).also { head = it }
    }
}
