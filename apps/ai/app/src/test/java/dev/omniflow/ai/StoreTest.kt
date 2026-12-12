package dev.omniflow.ai

import android.net.Uri
import android.content.Intent
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class StoreTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private lateinit var db: PromptStore
    @Before fun before() {
        app.deleteDatabase(PromptStore.DATABASE)
        db = PromptStore(app)
    }
    @After fun close() { db.close() }

    @Test fun reopenDatabaseAndKeepTemplatesDraftsAndHistoryIndependent() {
        val original = db.save(Document(Kind.TEMPLATE, title = "问候", pattern = "你好 {{姓名}}"))
        val draft = db.save(original.asDraft().copy(inputs = mapOf("姓名" to "青禾")))
        val history = db.archive(draft.id, draft.revision, draft.render())
        val update = db.save(original.copy(title = "新名字", pattern = "换个说法"))
        assertEquals(2L, update.revision)
        db.close()
        db = PromptStore(app)
        assertEquals(update, db.get(update.id))
        assertEquals("你好 青禾", db.get(draft.id).render())
        assertEquals(history, db.get(history.id))
        db.remove(update)
        db.remove(draft)
        assertEquals("你好 青禾", db.get(history.id).expanded)
        assertEquals(0L, db.list(Kind.TEMPLATE).total)
        assertEquals(0L, db.list(Kind.DRAFT).total)
        assertEquals(1L, db.list(Kind.HISTORY).total)
    }

    @Test fun duplicateWritesStaleVersionsAndDeletes() {
        val input = Document(Kind.DRAFT, title = "草稿", pattern = "第一版")
        val first = db.save(input)
        assertEquals(first, db.save(first))
        val record = db.archive(first.id, first.revision, first.render())
        assertEquals(record, db.archive(first.id, first.revision, first.render()))
        val next = db.save(first.copy(pattern = "第二版"))
        assertThrows(Problem::class.java) { db.save(first.copy(title = "覆盖")) }
        assertThrows(Problem::class.java) { db.remove(first) }
        assertThrows(Problem::class.java) { db.archive(first.id, first.revision, first.render()) }
        assertThrows(Problem::class.java) { db.archive(next.id, next.revision, "错误预览") }
        assertEquals(next, db.get(first.id))
        assertEquals(1L, db.list(Kind.HISTORY).total)
        assertThrows(Problem::class.java) { db.save(record) }
        assertThrows(Problem::class.java) { db.remove(Presets.templates.first()) }
    }

    @Test fun draftsQueueNeverRevivesDeletedRows() {
        val a = Document(Kind.DRAFT, pattern = "未完成 {{")
        val writer = DraftStream(a)
        writer.save(db, a)
        val value = writer.save(db, a.copy(pattern = "最新"))
        assertEquals(2L, value.revision)
        assertEquals("未命名草稿", value.title)
        db.remove(value)
        assertThrows(Problem::class.java) { writer.save(db, a) }
        assertEquals(0L, db.list(Kind.DRAFT).total)
    }

    @Test fun removedFieldsDoNotLeakIntoHistory() {
        val d = db.save(Document(Kind.DRAFT, pattern = "{{留}}", inputs = mapOf("留" to "要点", "弃" to "未选择的片段")))
        val h = db.archive(d.id, d.revision, d.render())
        assertEquals(mapOf("留" to "要点"), h.inputs)
        assertFalse(ExportSpec.content(h, Format.HISTORY).contains("未选择的片段"))
        assertEquals(d.inputs, db.get(d.id).inputs)
    }

    @Test fun staleBulkClearDoesNotRemoveNewEntriesOrDrafts() {
        val d = db.save(Document(Kind.DRAFT, pattern = "版本 1"))
        db.archive(d.id, d.revision, d.render())
        val keys = db.historyKeys()
        val next = db.save(d.copy(pattern = "版本 2"))
        db.archive(next.id, next.revision, next.render())
        assertThrows(Problem::class.java) { db.clearHistory(keys) }
        assertEquals(2, db.clearHistory(db.historyKeys()))
        assertEquals(0L, db.list(Kind.HISTORY).total)
        assertEquals(next, db.get(d.id))
    }

    @Test fun duplicateTitleSearchAndPaging() {
        val first = db.save(Document(Kind.TEMPLATE, title = "First", pattern = "固定文本"))
        assertThrows(Problem::class.java) { db.save(first.copy(id = "new", revision = 0, title = "first")) }
        assertThrows(Problem::class.java) { db.save(first.copy(id = "new", revision = 0, title = "材料摘要")) }
        repeat(26) { db.save(Document(Kind.DRAFT, title = "演示'$it", pattern = "x")) }
        assertEquals(24, db.list(Kind.DRAFT).items.size)
        assertEquals(26, db.list(Kind.DRAFT, limit = 48).items.size)
        assertEquals(1L, db.list(Kind.DRAFT, "演示'21").total)
        assertEquals(0L, db.list(Kind.DRAFT, "%").total)
    }

    @Test fun exportIsScopedAndContentIsVerifiedAfterPickerReturns() {
        val d = db.save(Document(Kind.DRAFT, title = "测试", pattern = "写给{{姓名}}", inputs = mapOf("姓名" to "青禾\n🌱")))
        val spec = ExportSpec.prepare(d, Format.PREVIEW)
        val request = spec.picker()
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, request.action)
        assertTrue(request.hasCategory(Intent.CATEGORY_OPENABLE))
        assertEquals("text/plain", request.type)
        assertNull(request.getStringExtra(Intent.EXTRA_TEXT))
        assertTrue(request.getBooleanExtra(Intent.EXTRA_LOCAL_ONLY, false))
        val uri = Uri.parse("content://test.local/documents/a")
        val out = ByteArrayOutputStream()
        shadowOf(app.contentResolver).registerOutputStream(uri, out)
        assertThrows(Problem::class.java) { spec.write(app.contentResolver, Uri.fromParts("file", "rejected", null), d) }
        assertThrows(Problem::class.java) { spec.write(app.contentResolver, uri, d.copy(pattern = "已变更")) }
        assertThrows(Problem::class.java) { spec.write(app.contentResolver, uri, d.copy(revision = 5)) }
        assertEquals(0, out.size())
        spec.write(app.contentResolver, uri, d)
        assertEquals("写给青禾\n🌱", out.toString("UTF-8"))
        val json = JSONObject(ExportSpec.content(d, Format.DRAFT))
        assertEquals("青禾\n🌱", json.getJSONObject("variables").getString("姓名"))
        assertEquals("写给{{姓名}}", json.getString("template"))
        assertEquals(d.pattern, ExportSpec.content(d.asTemplate(), Format.TEMPLATE))
    }

    @Test fun failedExportNeverMutatesUserData() {
        val d = db.save(Document(Kind.DRAFT, pattern = "保留"))
        val uri = Uri.parse("content://test.local/fail")
        val broken = object : java.io.OutputStream() {
            override fun write(b: Int) { throw IOException("no space") }
        }
        shadowOf(app.contentResolver).registerOutputStream(uri, broken)
        assertThrows(IOException::class.java) {
            ExportSpec.prepare(d, Format.PREVIEW).write(app.contentResolver, uri, d)
        }
        assertEquals(d, db.get(d.id))
        assertEquals(0L, db.list(Kind.HISTORY).total)
    }
}
