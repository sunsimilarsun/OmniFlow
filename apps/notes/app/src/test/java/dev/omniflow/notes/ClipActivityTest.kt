package dev.omniflow.notes

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.Spanned
import android.text.style.ClickableSpan
import android.widget.EditText
import android.widget.TextView
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[33],qualifiers="w360dp-h760dp-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class ClipActivityTest : LauncherHarness() {
    private fun state() = if (!documents.isDirectory) emptyMap() else
        documents.walkTopDown().filter { it.isFile }.associate {
            it.relativeTo(documents).path to Pair(it.lastModified(),it.readBytes().toList())
        }

    private fun literal(tag: String, expected: String) {
        val field = node(tag) as TextView
        assertFalse(field is EditText)
        assertEquals(expected,field.text.toString())
        assertEquals(0,field.autoLinkMask)
        assertFalse(field.linksClickable)
        val value = field.text
        if (value is Spanned) assertTrue(value.getSpans(0,value.length,ClickableSpan::class.java).isEmpty())
    }

    @Test fun userActionOnlyPickerAndPreviewCancelNeverPublish() {
        launch()
        assertNull(shadowOf(activity).peekNextStartedActivityForResult())
        val pick = openPicker()
        shadowOf(activity).receiveResult(pick,Activity.RESULT_CANCELED,Intent())
        settle()
        assertEquals(Page.LIST,activity.book.page)
        assertFalse(documents.exists())
        selectBytes(fixture())
        assertEquals(Page.CLIP,activity.book.page)
        assertFalse(documents.exists())
        literal("clip.title","山野手记 · 第一缕光")
        assertTrue(text("clip.body").contains("**摘录文字**"))
        absent("edit")
        absent("save")
        session.recreate()
        settle()
        assertEquals(Page.CLIP,activity.book.page)
        tap("clip.cancel")
        assertFalse(documents.exists())
        assertEquals(Page.LIST,activity.book.page)
        selectBytes(fixture())
        activity.onBackPressed()
        settle()
        assertFalse(documents.exists())
        assertEquals("写下第一条笔记",text("empty.title"))
    }

    @Test fun confirmationPreservesPlainTextInPreviewReaderEditAndSearch() {
        launch()
        val original = JSONObject(fixture().toString(Charsets.UTF_8))
        val label = "https://example.invalid/ <strong>来源</strong>"
        original.getJSONObject("source").put("label",label)
        val bytes = original.toString().toByteArray()
        val value = original.getString("text")
        selectBytes(bytes)
        literal("clip.body",value)
        literal("clip.source",label)
        tap("clip.confirm")
        literal("reader.body",value)
        literal("reader.source",label)
        val id = activity.book.selected!!.ref.id
        restart()
        input("search","薄雾")
        tap("search.run")
        tap("note.0")
        assertEquals(id,activity.book.selected!!.ref.id)
        literal("reader.source",label)
        literal("reader.body",value)
        tap("edit")
        absent("format.bold")
        assertEquals("摘录 · 纯文本",text("editor.plain"))
        input("editor.title","重新命名")
        input("editor.body",value+"\n# 新的一行")
        tap("preview")
        literal("reader.source",label)
        literal("reader.body",value+"\n# 新的一行")
        tap("save")
        restart()
        val before = state()
        selectBytes(fixture())
        assertEquals("重新命名",text("clip.original"))
        absent("clip.confirm")
        tap("clip.open")
        assertEquals(id,activity.book.selected!!.ref.id)
        literal("reader.source",label)
        literal("reader.body",value+"\n# 新的一行")
        assertEquals(before,state())
        assertEquals(1,NoteStore(documents).catalog().rows.size)
    }

    @Test fun duplicateInTrashPointsToRestorableOriginalWithoutMutations() {
        launch()
        selectBytes(fixture())
        tap("clip.confirm")
        tap("delete")
        respond(true)
        restart()
        val before = state()
        selectBytes(fixture())
        assertTrue(text("clip.scope").contains("回收站"))
        absent("clip.confirm")
        tap("clip.open")
        absent("edit")
        assertEquals(before,state())
        tap("restore")
        assertEquals("山野手记 · 第一缕光",text("reader.title"))
        restart()
        assertEquals(1,NoteStore(documents).catalog().rows.size)
    }

    @Test fun invalidUnsupportedExtraOversizedAndRevokedSelectionLeaveOriginalIntact() {
        launch()
        write("原文件","原内容")
        tap("back")
        val before = state()
        val s=fixture().toString(Charsets.UTF_8)
        for ((bytes,issue) in listOf(
            "{bad".toByteArray() to ClipIssue.FORMAT,
            s.replace("clip/v1","clip/v4").toByteArray() to ClipIssue.VERSION,
            s.replace("\"source\":","\"junk\":\"x\",\"source\":").toByteArray() to ClipIssue.FORMAT,
            s.replace("山野手记 · 第一缕光"," ").toByteArray() to ClipIssue.LENGTH,
            byteArrayOf(0xc3.toByte(),0x28) to ClipIssue.ENCODING,
            ByteArray(BrowserClip.LIMIT+1) to ClipIssue.SIZE
        )) {
            selectBytes(bytes)
            assertEquals(issue.explanation,text("warning.text"))
            absent("clip.confirm")
            assertEquals(before,state())
        }
        var picker=openPicker()
        shadowOf(activity).receiveResult(picker,Activity.RESULT_OK,Intent().setData(Uri.fromParts("file", "rejected", null)))
        settle()
        assertEquals(ClipIssue.SELECTION.explanation,text("warning.text"))
        picker=openPicker()
        val blocked=Uri.parse("content://dev.omniflow.synthetic.fixture/revoked.json")
        shadowOf(activity.contentResolver).registerInputStreamSupplier(blocked) { throw SecurityException("revoked") }
        shadowOf(activity).receiveResult(picker,Activity.RESULT_OK,Intent().setData(blocked))
        settle()
        assertEquals(ClipIssue.READ.explanation,text("warning.text"))
        assertEquals(before,state())
        selectBytes(fixture())
        tap("clip.cancel")
        assertEquals(before,state())
    }

    @Test fun processRecreationDropsUncommittedPreviewAndPersistsNoPayload() {
        launch()
        selectBytes(fixture())
        val state = Bundle()
        restart(state)
        assertFalse(state.containsKey("draftBody"))
        assertFalse(state.toString().contains("山野手记"))
        assertEquals(Page.LIST,activity.book.page)
        assertFalse(documents.exists())
        absent("clip.confirm")
        assertTrue(text("notice.text").contains("中断"))
    }

    @Test fun duplicateArrivingBetweenPreviewAndConfirmIsRechecked() {
        launch()
        val bytes = fixture()
        selectBytes(bytes)
        val n = NoteStore(documents).importClip(BrowserClip.read(bytes.inputStream()))
        val before = state()
        tap("clip.confirm")
        absent("clip.confirm")
        assertTrue(text("clip.duplicate").contains("已导入"))
        tap("clip.open")
        assertEquals(n.ref,activity.book.selected!!.ref)
        assertEquals(before,state())
    }

    @Test fun readsVersionOneFilesAndLeavesTheirOriginalBytesIntactOnImport() {
        // Generated by the archived 0.1.0 storage classes, not the implementation under test.
        launch()
        val manifest = fixture("core-0.1.0/files.txt").toString(Charsets.UTF_8).trim().lines()
        assertEquals(8,manifest.size)
        for (entry in manifest) {
            val (digest,path) = entry.split("  ",limit=2)
            val bytes = fixture("core-0.1.0/$path")
            assertEquals(digest,sha256(bytes))
            val target = java.io.File(documents,path)
            require(target.canonicalPath.startsWith(documents.canonicalPath + java.io.File.separator))
            target.parentFile!!.mkdirs()
            target.writeBytes(bytes)
        }
        val original = state()
        restart()
        assertEquals("旧版手记",text("note.0.title"))
        tap("note.0")
        assertEquals(3L,activity.book.selected!!.revision)
        assertTrue(activity.book.selected!!.pinned)
        literal("reader.body","走过苔藓和松针。")
        tap("back")
        selectBytes(fixture("browser-native-export.json"))
        tap("clip.confirm")
        restart()
        val after = state()
        assertEquals(10,after.size)
        for ((path,bytes) in original) assertEquals(bytes,after[path])
        tap("tab.TRASH")
        tap("note.0")
        tap("restore")
        assertEquals("待恢复",text("reader.title"))
        assertEquals(3,NoteStore(documents).catalog().rows.size)
    }

    private fun sha256(bytes: ByteArray) = java.security.MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(java.util.Locale.ROOT,it.toInt() and 255) }

    /** The file below is the byte-for-byte Android UI export from Browser's delivery archive. */
    @Test @Config(sdk=[24,29,33,35])
    fun nativeBrowserExportActualBytesRoundTrip() {
        val bytes = fixture("browser-native-export.json")
        assertEquals(303,bytes.size)
        val hash = sha256(bytes)
        assertEquals("88dca8034f47dfc9bcd6c4a0971715ce0aed8b5da52582f9e6eee445e688dc97",hash)
        val title = "沿着湖岸，走进松林"
        val text = "沿着北岸的小路走，鞋底压过一层松针，脚步声一下子轻了下来。"
        val source = "山屿志"
        val key = "clip_43be7322160f6e89584462fb7357312d34e8eee17e5c75ae239ca49bed116120"
        launch()
        selectBytes(bytes)
        literal("clip.id",key)
        literal("clip.title",title)
        literal("clip.body",text)
        literal("clip.source",source)
        assertFalse(documents.exists())
        tap("clip.cancel")
        assertFalse(documents.exists())
        selectBytes(bytes)
        tap("clip.confirm")
        val note = requireNotNull(activity.book.selected)
        assertEquals(key,note.origin!!.key)
        assertEquals(1L,note.revision)
        val before = state()
        assertEquals(2,before.size)
        restart()
        input("search","湖岸 松针")
        tap("search.run")
        tap("note.0")
        literal("reader.title",title)
        literal("reader.source",source)
        literal("reader.body",text)
        assertEquals(note,activity.book.selected)
        tap("back")
        selectBytes(bytes)
        absent("clip.confirm")
        assertEquals(title,text("clip.original"))
        tap("clip.open")
        assertEquals(note,activity.book.selected)
        assertEquals(before,state())
        assertEquals(1,NoteStore(documents).catalog().rows.size)
        assertTrue(activity.contentResolver.persistedUriPermissions.isEmpty())
        assertNull(shadowOf(activity).peekNextStartedActivityForResult())
    }

    @Test @Config(sdk=[24,35]) fun pickAndRestartOnOlderAndNewerSystems() {
        launch()
        selectBytes(fixture())
        tap("clip.confirm")
        restart()
        tap("note.0")
        assertEquals("林间散步 · 合成阅读页",text("reader.source"))
    }
}
