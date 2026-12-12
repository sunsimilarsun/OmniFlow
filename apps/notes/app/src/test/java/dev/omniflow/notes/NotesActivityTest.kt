package dev.omniflow.notes

import android.os.Bundle
import android.text.Spanned
import android.text.style.ClickableSpan
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.TextView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w360dp-h740dp-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class NotesActivityTest : LauncherHarness() {
    @Test fun emptyValidationEditSearchRestartDeleteUndoAndRecover() {
        launch()
        assertEquals("写下第一条笔记",text("empty.title"))
        assertFalse(documents.exists())
        tap("new")
        tap("save")
        assertEquals("请填写标题。",text("warning.text"))
        input("editor.title","山径")
        tap("save")
        assertEquals("请填写正文。",text("warning.text"))
        assertEquals("山径",text("editor.title"))
        input("editor.tags","阅读，散步")
        input("editor.body","傍晚走过松林")
        tap("preview")
        assertEquals("傍晚走过松林",text("reader.body"))
        assertTrue(NoteStore(documents).catalog().rows.isEmpty())
        tap("resume")
        tap("save")
        val first = activity.book.selected!!
        assertEquals("山径",text("reader.title"))
        tap("edit")
        input("editor.title","湖边山径")
        input("editor.body","傍晚走过松林，遇到白鹭。")
        tap("save")
        assertEquals(2L,activity.book.selected!!.revision)
        restart()
        assertEquals("湖边山径",text("note.0.title"))
        assertTrue(text("note.0.summary").contains("白鹭"))
        input("search","湖边 白鹭 散步")
        (node("search") as EditText).onEditorAction(EditorInfo.IME_ACTION_SEARCH)
        settle()
        assertEquals("湖边山径",text("note.0.title"))
        input("search","风筝")
        tap("search.run")
        assertEquals("没找到匹配的笔记",text("empty.title"))
        tap("empty.clear")
        tap("note.0")
        tap("delete")
        respond(false)
        assertEquals("湖边山径",text("reader.title"))
        tap("delete")
        respond(true)
        assertTrue(text("notice.text").contains("回收站"))
        absent("note.0")
        tap("undo")
        assertEquals(first.ref.id,activity.book.selected!!.ref.id)
        assertEquals("湖边山径",text("reader.title"))
        tap("delete")
        respond(true)
        restart()
        absent("note.0")
        tap("tab.TRASH")
        tap("note.0")
        absent("edit")
        absent("delete")
        tap("restore")
        assertEquals(first.ref.id,activity.book.selected!!.ref.id)
        restart()
        assertEquals("湖边山径",text("note.0.title"))
        absent("note.1")
    }

    @Test fun pinFirstArchiveSearchWithinGroupAndReturn() {
        launch()
        write("晨光","清晨","田野")
        tap("pin")
        tap("back")
        write("傍晚","晚霞")
        tap("back")
        assertEquals("晨光", text("note.0.title"))
        tap("tab.PINNED")
        absent("note.1")
        tap("note.0")
        tap("archive")
        absent("edit")
        tap("back")
        tap("tab.ACTIVE")
        assertEquals("傍晚",text("note.0.title"))
        input("search","田野")
        tap("search.run")
        absent("note.0")
        tap("tab.ARCHIVED")
        tap("note.0")
        tap("archive")
        tap("pin")
        tap("back")
        tap("tab.PINNED")
        absent("note.0")
    }

    @Test fun cancelDraftAndDiscardLeavesNoNewFile() {
        launch()
        tap("new")
        input("editor.title","临时")
        input("editor.body","草稿")
        tap("cancel")
        respond(false)
        assertEquals("草稿",text("editor.body"))
        tap("cancel")
        respond(true)
        assertFalse(documents.exists())
        assertEquals("写下第一条笔记",text("empty.title"))
    }

    @Test fun backFromPreviewAndRecreatedDraftDoNotOverwriteAnotherEdit() {
        launch()
        write("未改","最初")
        val first = activity.book.selected!!
        tap("edit")
        input("editor.body","草稿")
        tap("preview")
        val external = NoteStore(documents).update(first.ref,Draft("版本二","已保存内容"))
        restart(Bundle())
        assertEquals(Page.PREVIEW,activity.book.page)
        assertEquals("草稿",text("reader.body"))
        assertEquals("另存为",text("save"))
        activity.onBackPressed()
        settle()
        tap("save")
        respond(true)
        assertNotEquals(external.ref.id,activity.book.selected!!.ref.id)
        assertEquals("草稿",activity.book.selected!!.body)
        assertEquals("已保存内容",NoteStore(documents).read(external.ref).body)
        assertEquals(2, NoteStore(documents).catalog().rows.size)
    }

    @Test fun markupButtonsOnlyChangeTextAndNoClickableLinksAppear() {
        launch()
        tap("new")
        input("editor.title","格式")
        input("editor.body","待办")
        tap("format.task")
        assertEquals("- [ ] 待办",text("editor.body"))
        (node("editor.body") as EditText).setSelection(6,8)
        tap("format.bold")
        assertEquals("- [ ] **待办**",text("editor.body"))
        val raw = "<b>本地</b> https://test.invalid/ [a](about:blank)"
        input("editor.body","# 标题\n- [ ] **待办**\n$raw")
        tap("preview")
        val value = (node("reader.body") as TextView).text as Spanned
        assertEquals("标题\n☐  待办\n$raw",value.toString())
        assertTrue(value.getSpans(0,value.length,ClickableSpan::class.java).isEmpty())
        tap("resume")
        assertTrue(text("editor.body").startsWith("# 标题\n- [ ] **待办**"))
        session.recreate()
        settle()
        assertTrue(text("editor.body").endsWith(raw))
        activity.dispatchKeyEvent(KeyEvent(0L,0L,KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_S,0,
            KeyEvent.META_CTRL_ON))
        settle()
        assertEquals("格式",text("reader.title"))
    }

    @Test fun brokenFileIsReportedWithoutErasingHealthyFileOrDraft() {
        launch()
        write("有效","保留内容")
        tap("back")
        write("损坏样本","演示内容")
        val id = activity.book.selected!!.ref.id
        val damaged = File(documents,"Fresh/$id").listFiles()!!.single { it.extension=="md" }
        damaged.appendText("故障")
        val bytes = damaged.readBytes()
        tap("back")
        assertTrue(text("unreadable.text").contains("1 条"))
        assertEquals("有效",text("note.0.title"))
        tap("retry")
        assertArrayEquals(bytes,damaged.readBytes())
        tap("new")
        input("editor.title","标题")
        input("editor.body","文".repeat(30001))
        tap("save")
        assertTrue(text("warning.text").contains("30,000"))
        assertEquals(30001,text("editor.body").length)
    }

    @Test fun badQueryCanBeClearedAfterFailure() {
        launch()
        write("春天","雨后")
        tap("back")
        input("search","搜".repeat(129))
        tap("search.run")
        assertTrue(text("warning.text").contains("128"))
        tap("search.clear")
        assertEquals("春天",text("note.0.title"))
        absent("warning")
    }

    @Test @Config(sdk=[35]) fun predictiveBackCancelAndCommitKeepDraftSafe() {
        org.robolectric.shadows.ShadowApplication.setEnableOnBackInvokedCallback(true)
        launch()
        tap("new")
        input("editor.title","草稿")
        input("editor.body","只在当前编辑器")
        tap("preview")
        val first = org.robolectric.shadows.ShadowWindowManagerGlobal.startPredictiveBackGesture(0)
        requireNotNull(first).use { it.moveBy(40f,0f); it.cancel() }
        settle()
        assertEquals(Page.PREVIEW,activity.book.page)
        val second = org.robolectric.shadows.ShadowWindowManagerGlobal.startPredictiveBackGesture(0)
        requireNotNull(second).use { it.moveBy(80f,0f) }
        settle()
        assertEquals(Page.EDITOR,activity.book.page)
        assertEquals("只在当前编辑器",text("editor.body"))
        assertFalse(documents.exists())
    }

    @Test @Config(sdk=[24,29,35],qualifiers="w390dp-h844dp-mdpi")
    fun launchAcrossSupportedVersions() {
        launch()
        write("重新打开","原生本机笔记 📗","阅读")
        restart()
        tap("note.0")
        assertEquals("原生本机笔记 📗",text("reader.body"))
        tap("delete")
        respond(true)
        tap("undo")
        assertEquals("重新打开",text("reader.title"))
    }
}
