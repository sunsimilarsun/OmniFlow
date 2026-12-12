package dev.omniflow.notes

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import dev.omniflow.omniflow.content.ContentRejected
import java.io.InputStream
import java.util.concurrent.Executors

internal enum class Page { LIST, READER, EDITOR, PREVIEW, CLIP }
internal enum class Update { PAGE, BUSY }

/** Retained across rotations. Owns neither an Activity nor any View. */
internal class Notebook(private val store: NoteStore) {
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var closed = false
    var changed: ((Update) -> Unit)? = null
    var page = Page.LIST
        private set
    var scope = Scope.ACTIVE
        private set
    var query = ""
        private set
    var pendingQuery = ""
    var catalog: Catalog? = null
        private set
    var selected: Note? = null
        private set
    var previewClip: BrowserClip? = null
        private set
    var previousClip: Note? = null
        private set
    var waitingForFile = false
        private set
    var draft = Draft()
    var visibleRows = 24
    var listPosition = 0
    var listOffset = 0
    var selection = 0
    var busy = false
        private set
    var warning: String? = null
        private set
    var notice: String? = null
        private set
    var undo: NoteRef? = null
        private set
    var conflict = false
        private set
    private var editing: NoteRef? = null
    val hasChanges get() = draft != (selected?.draft() ?: Draft())
    val isEditing get() = editing != null

    private fun emit() { changed?.invoke(Update.PAGE) }
    fun close() { closed = true; changed = null; io.shutdown() }

    private fun explain(error: Throwable): String = when (error) {
        is ClipFailure -> error.reason.explanation
        is AlreadyImported -> "这条摘录刚刚已导入，未重复创建。"
        is Conflict -> "笔记已更改或移入回收站，请返回列表重新打开。"
        is ContentRejected -> when (error.code) {
            "EMPTY_TITLE" -> "请填写标题。"
            "BODY_STATE_MISMATCH" -> "请填写正文。"
            "TITLE_TOO_LARGE" -> "标题最多 300 个字符。"
            "TAG_TOO_LARGE" -> "每个标签最多 64 个字符。"
            "TAG_TOO_MANY", "TOO_MANY_TAGS" -> "最多可以添加 32 个标签。"
            else -> "文字格式不适用，请检查标题、标签与正文。"
        }
        else -> when (error.message) {
            "EDITOR_TOO_LARGE" -> "正文最多 30,000 个输入单元，请分成多条笔记。"
            "PRIMARY_SEARCH_QUERY_INVALID" -> "搜索词最多 128 个字符，支持 12 个以空格分隔的关键词。"
            "PRIMARY_HISTORY_LIMIT" -> "这条笔记已达到版本上限，可另存为新笔记。"
            else -> "本机文件读取或写入失败。请检查可用空间后重试。"
        }
    }

    private fun <T> work(task: () -> T, ok: (T) -> Unit) {
        if (busy || closed) return
        busy = true
        warning = null
        changed?.invoke(Update.BUSY)
        io.execute {
            val result = runCatching { task() }
            main.post {
                if (closed) return@post
                busy = false
                result.fold(onSuccess = ok, onFailure = { err ->
                    if (page == Page.EDITOR || page == Page.PREVIEW) {
                        page = Page.EDITOR
                        conflict = err is Conflict || err.message == "PRIMARY_HISTORY_LIMIT"
                    }
                    if (err is AlreadyImported && page == Page.CLIP) previousClip = err.original
                    warning = explain(err)
                    emit()
                })
            }
        }
    }

    fun reload(search: String = query, reset: Boolean = false, message: String? = null, restore: NoteRef? = null) {
        if (busy) return
        if (reset || query != search.trim()) { listPosition = 0; listOffset = 0; visibleRows = 24 }
        query = search.trim()
        pendingQuery = query
        clearClip()
        notice = message
        undo = restore
        conflict = false
        editing = null
        draft = Draft()
        selected = null
        page = Page.LIST
        catalog = null
        val activeQuery = query
        work({ store.catalog(activeQuery) }) { catalog = it; emit() }
    }

    fun filter(next: Scope) {
        if (busy) return
        if (next != scope) { listPosition = 0; listOffset = 0; visibleRows = 24 }
        scope = next
        if (pendingQuery.trim() != query) reload(pendingQuery,reset=true) else emit()
    }

    fun open(ref: NoteRef) {
        notice = null
        undo = null
        work({ store.read(ref) }) { display(it) }
    }

    private fun display(item: Note, message: String? = null) {
        clearClip()
        page = Page.READER
        selected = item
        notice = message
        undo = null
        warning = null
        conflict = false
        editing = null
        draft = Draft()
        emit()
    }

    fun editNote(item: Note? = null) {
        if (busy) return
        selected = item
        editing = item?.ref
        notice = null
        warning = null
        undo = null
        conflict = false
        draft = item?.draft() ?: Draft()
        selection = draft.body.length
        page = Page.EDITOR
        emit()
    }

    fun preview(show: Boolean) {
        if (busy) return
        page = if (show) Page.PREVIEW else Page.EDITOR
        emit()
    }

    fun abandon() {
        if (busy) return
        val old = selected
        if (old != null && !conflict) display(old) else reload()
    }

    private fun container(item: Note) = when {
        item.ref.trashed -> Scope.TRASH
        item.archived -> Scope.ARCHIVED
        else -> Scope.ACTIVE
    }

    fun save(asCopy: Boolean = false) {
        val value = draft
        val ref = if (asCopy) null else editing
        if (conflict && !asCopy) return
        work({ if (ref == null) store.create(value) else store.update(ref, value) }) {
            if (query.isNotEmpty() || ref == null) {
                query = ""; pendingQuery = ""
                listPosition = 0; listOffset = 0; visibleRows = 24
            }
            if (ref == null || scope != Scope.PINNED) scope = container(it)
            display(it, if (ref == null) "已在本机新建笔记" else "修改已保存")
        }
    }

    fun change(kind: Change) {
        val ref = selected?.ref ?: return
        work({ store.change(ref, kind) }) { n ->
            if (kind == Change.ARCHIVE || (!n.pinned && scope == Scope.PINNED)) scope = container(n)
            display(n, when (kind) {
                Change.ARCHIVE -> if (n.archived) "已归档，随时可以恢复" else "已移回全部笔记"
                Change.PIN -> if (n.pinned) "已固定到列表顶部" else "已取消固定"
            })
        }
    }

    fun trash() {
        val ref = selected?.ref ?: return
        work({ store.moveToTrash(ref) }) { n ->
            reload(message = "笔记已移入回收站", restore = n.ref)
        }
    }

    fun restore(ref: NoteRef) {
        work({ store.restore(ref) }) { n ->
            scope = container(n)
            query = ""; pendingQuery = ""; listPosition = 0; listOffset = 0
            display(n, if (n.archived) "已恢复到归档" else "已恢复到全部笔记")
        }
    }

    private fun clearClip() {
        previewClip = null
        previousClip = null
        waitingForFile = false
    }

    fun requestFile(): Boolean {
        if (busy || waitingForFile || page != Page.LIST) return false
        waitingForFile = true
        return true
    }

    /** Only a result paired to the current user action can request an input stream. */
    fun fileResult(failure: ClipIssue? = null, open: (() -> InputStream?)? = null) {
        if (!waitingForFile) return
        waitingForFile = false
        if (busy || page != Page.LIST) return
        if (failure != null) {
            warning = failure.explanation
            emit()
            return
        }
        if (open == null) return
        dismissNotice()
        work({
            val clip = try {
                open()?.use { BrowserClip.read(it) } ?: throw ClipFailure(ClipIssue.READ)
            } catch (e: ClipFailure) { throw e }
              catch (_: Exception) { throw ClipFailure(ClipIssue.READ) }
            clip to store.original(clip)
        }) { (clip,original) ->
            previewClip = clip
            previousClip = original
            page = Page.CLIP
            emit()
        }
    }

    fun cancelClip() {
        if (busy || page != Page.CLIP) return
        clearClip()
        warning = null
        page = Page.LIST
        emit()
    }

    fun confirmClip() {
        val clip = previewClip ?: return
        if (busy || page != Page.CLIP || previousClip != null) return
        work({ store.importClip(clip) }) { n ->
            scope = Scope.ACTIVE
            query = ""; pendingQuery = ""; listPosition = 0; visibleRows = 24
            display(n,"摘录已保存到本机")
        }
    }

    fun openOriginal() {
        val clip = previewClip ?: return
        if (busy || page != Page.CLIP || previousClip == null) return
        work({ store.original(clip) ?: throw ClipFailure(ClipIssue.DAMAGED) }) { n ->
            scope = container(n)
            query = ""; pendingQuery = ""; listPosition = 0; visibleRows = 24
            display(n)
        }
    }

    fun dismissNotice() {
        notice = null
        undo = null
    }

    // Keep small unsaved drafts across system recreation. Never restore over newer files.
    fun checkpoint(out: Bundle) {
        // URI grants, selected bytes and previews are never serialized into saved state.
        out.putBoolean("interruptedClip",waitingForFile || page == Page.CLIP)
        out.putString("scope",scope.name)
        out.putString("query",pendingQuery.take(256))
        out.putInt("position",listPosition)
        out.putInt("visible",visibleRows)
        val composing = page == Page.EDITOR || page == Page.PREVIEW
        if (composing && draft.title.length + draft.body.length + draft.tags.length <= 40000) {
            out.putString("draftTitle",draft.title)
            out.putString("draftBody",draft.body)
            out.putString("draftTags",draft.tags)
            out.putInt("selection",selection)
            out.putBoolean("preview",page == Page.PREVIEW)
        }
        if (page == Page.READER || (composing && out.containsKey("draftTitle"))) {
            val ref = if (composing) editing else selected?.ref
            ref?.let {
                out.putString("id",it.id)
                out.putString("digest",it.head)
                out.putBoolean("trashed",it.trashed)
            }
        }
    }

    fun begin(state: Bundle?) {
        if (state == null) { reload(); return }
        scope = Scope.entries.firstOrNull { it.name == state.getString("scope") } ?: Scope.ACTIVE
        query = state.getString("query").orEmpty()
        pendingQuery = query
        listPosition = state.getInt("position")
        visibleRows = state.getInt("visible",24)
        if (state.getBoolean("interruptedClip")) {
            reload(message="导入已中断，如需继续请重新选择摘录。")
            return
        }
        val ref = state.getString("id")?.let { NoteRef(it,state.getString("digest").orEmpty(),state.getBoolean("trashed")) }
        if (!state.containsKey("draftTitle")) {
            if (ref == null) reload() else {
                // If the note moved while away, recover through the list rather than an invalid reader.
                work({ runCatching { store.read(ref) }.getOrNull() }) { n ->
                    if (n != null) display(n) else reload(message="原笔记已变化，已返回列表")
                }
            }
            return
        }
        editing = ref
        page = if (state.getBoolean("preview")) Page.PREVIEW else Page.EDITOR
        draft = Draft(state.getString("draftTitle").orEmpty(),state.getString("draftBody").orEmpty(),
            state.getString("draftTags").orEmpty())
        selection = state.getInt("selection")
        if (ref == null) emit() else work({ runCatching { store.read(ref) }.getOrNull() }) { n ->
            selected = n
            if (n == null) {
                conflict = true
                warning = "原笔记已变化，草稿可另存为新笔记。"
            }
            emit()
        }
    }
}
