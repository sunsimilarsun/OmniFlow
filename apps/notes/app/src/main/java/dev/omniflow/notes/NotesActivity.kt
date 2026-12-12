package dev.omniflow.notes

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.content.Intent
import android.content.Context
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.view.*
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.*
import android.window.BackEvent
import android.window.OnBackAnimationCallback
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Standalone launcher. All disk work goes through Notebook's single worker. */
class NotesActivity : Activity() {
    internal lateinit var book: Notebook
        private set
    private companion object { const val OPEN_CLIP = 4381 }
    private lateinit var host: FrameLayout
    private lateinit var page: LinearLayout
    private lateinit var shield: FrameLayout
    private var editor: EditText? = null
    private var search: EditText? = null
    private var list: ScrollView? = null
    private var dialog: AlertDialog? = null
    private var unregisterBack: (() -> Unit)? = null
    private val shortScreen get() = resources.configuration.screenHeightDp < 485
    private val inset get() = if (resources.configuration.screenWidthDp < 380) 16 else 22
    private val date = SimpleDateFormat("yyyy.MM.dd  HH:mm",Locale.CHINA)

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        host = FrameLayout(this).apply {
            setBackgroundColor(WHITE)
            isFocusableInTouchMode = true
            if (Build.VERSION.SDK_INT >= 26) importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        }
        if (Build.VERSION.SDK_INT >= 30) {
            if (Build.VERSION.SDK_INT < 35) {
                @Suppress("DEPRECATION")
                window.setDecorFitsSystemWindows(false)
            }
            host.setOnApplyWindowInsetsListener { target, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or
                    WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                target.setPadding(bars.left,bars.top,bars.right,bars.bottom)
                insets
            }
        }
        page = column()
        val width = if (resources.configuration.screenWidthDp > 760) dp(728) else FILL
        host.addView(page, FrameLayout.LayoutParams(width,FILL,Gravity.CENTER_HORIZONTAL))
        shield = FrameLayout(this).apply {
            tag = "state.busy"
            visibility = View.GONE
            isClickable = true
            isFocusable = true
            setBackgroundColor(0x66FFFFFF)
            addView(ProgressBar(this@NotesActivity).apply {
                contentDescription = "正在处理本机笔记"
            },FrameLayout.LayoutParams(dp(44),dp(44),Gravity.CENTER))
        }
        host.addView(shield, FrameLayout.LayoutParams(FILL,FILL))
        setContentView(host)
        if (Build.VERSION.SDK_INT >= 35) {
            // PhoneWindow has no DecorView until content is installed.
            val light = WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window.insetsController?.setSystemBarsAppearance(light,light)
        }
        val previous = lastNonConfigurationInstance as? Notebook
        book = previous ?: Notebook(NoteStore(File(noBackupFilesDir,"Notes")))
        book.changed = { update ->
            if (update == Update.BUSY) loading() else render()
        }
        if (previous == null) book.begin(state)
        else if (book.busy) loading() else render()
    }

    private fun loading() {
        hideKeyboard()
        host.requestFocus()
        shield.visibility = View.VISIBLE
        page.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        manageBack()
    }

    private fun capture() {
        editor?.let { book.selection = it.selectionEnd.coerceAtLeast(0) }
        if (book.page == Page.LIST) list?.let { book.listPosition = it.scrollY }
    }

    @Suppress("DEPRECATION")
    override fun onRetainNonConfigurationInstance(): Any {
        capture()
        return book
    }
    override fun onSaveInstanceState(out: Bundle) {
        capture()
        book.checkpoint(out)
        super.onSaveInstanceState(out)
    }
    override fun onDestroy() {
        dialog?.dismiss()
        unregisterBack?.invoke()
        if (::book.isInitialized) {
            book.changed = null
            if (!isChangingConfigurations) book.close()
        }
        super.onDestroy()
    }

    private fun needsBack() = book.busy || book.page != Page.LIST ||
        book.scope != Scope.ACTIVE || book.pendingQuery.isNotEmpty() || book.query.isNotEmpty()

    private fun manageBack() {
        if (Build.VERSION.SDK_INT >= 33) {
            if (needsBack()) {
                if (unregisterBack == null) {
                    val dispatcher = onBackInvokedDispatcher
                    val callback: OnBackInvokedCallback = if (Build.VERSION.SDK_INT >= 34) {
                        object : OnBackAnimationCallback {
                            override fun onBackProgressed(event: BackEvent) {
                                if (book.busy) return
                                val direction = if (event.swipeEdge == BackEvent.EDGE_LEFT) 1f else -1f
                                page.translationX = direction * event.progress.coerceIn(0f,1f) * dp(18)
                            }
                            override fun onBackCancelled() { page.translationX = 0f }
                            override fun onBackInvoked() { page.translationX = 0f; handleBack() }
                        }
                    } else OnBackInvokedCallback { handleBack() }
                    dispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT,callback)
                    unregisterBack = { dispatcher.unregisterOnBackInvokedCallback(callback) }
                }
            } else {
                unregisterBack?.invoke()
                unregisterBack = null
            }
        }
    }

    // API 24–32 invokes this fallback. API 33+ has a separately registered
    // platform callback in manageBack(), including Android 16 gesture navigation.
    @SuppressLint("GestureBackNavigation")
    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        if (needsBack()) handleBack() else super.onBackPressed()
    }

    private fun handleBack() {
        if (book.busy) return
        when (book.page) {
            Page.CLIP -> book.cancelClip()
            Page.PREVIEW -> book.preview(false)
            Page.EDITOR -> requestCancel()
            Page.READER -> book.reload()
            Page.LIST -> if (book.pendingQuery.isNotEmpty() || book.query.isNotEmpty())
                book.reload("",reset=true) else if (book.scope != Scope.ACTIVE) book.filter(Scope.ACTIVE)
                else finish()
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (::book.isInitialized && event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            if (book.busy) return true
            when {
                event.keyCode == KeyEvent.KEYCODE_ESCAPE && needsBack() -> handleBack()
                event.isCtrlPressed && event.keyCode == KeyEvent.KEYCODE_S &&
                    (book.page == Page.EDITOR || book.page == Page.PREVIEW) -> submit()
                event.isCtrlPressed && event.keyCode == KeyEvent.KEYCODE_O &&
                    book.page == Page.LIST -> chooseClip()
                event.isCtrlPressed && event.keyCode == KeyEvent.KEYCODE_N &&
                    book.page == Page.LIST -> { capture(); book.editNote() }
                event.isCtrlPressed && event.keyCode in listOf(KeyEvent.KEYCODE_K,KeyEvent.KEYCODE_F) &&
                    book.page == Page.LIST -> { search?.requestFocus(); search?.selectAll() }
                else -> return super.dispatchKeyEvent(event)
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun hideKeyboard() {
        val input = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        input.hideSoftInputFromWindow(host.windowToken,0)
    }

    private fun render() {
        hideKeyboard()
        host.requestFocus()
        editor = null
        search = null
        list = null
        page.translationX = 0f
        page.removeAllViews()
        page.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        shield.visibility = View.GONE
        page.tag = "page." + book.page.name
        manageBack()
        when (book.page) {
            Page.LIST -> library()
            Page.READER -> reader(requireNotNull(book.selected))
            Page.EDITOR -> edit()
            Page.PREVIEW -> draftPreview()
            Page.CLIP -> clipPreview()
        }
    }

    private fun confirm(title: String, detail: String, positive: String, proceed: () -> Unit) {
        dialog?.dismiss()
        dialog = AlertDialog.Builder(this)
            .setTitle(title).setMessage(detail)
            .setNegativeButton("取消",null).setPositiveButton(positive) { _,_ ->
                if (!book.busy) proceed()
            }.show()
    }

    private fun privacy() {
        dialog?.dismiss()
        dialog = AlertDialog.Builder(this).setTitle("仅存本机")
            .setMessage("笔记保存在本应用的私有目录，不会上传或同步。导入仅打开你主动选择的本地 JSON 文件，确认前不会创建笔记。删除只会移入回收站，可随时恢复。\n\n卸载应用或清除应用数据将移除所有本机笔记和回收站内容。")
            .setPositiveButton("知道了",null).show()
    }

    private fun banners() {
        book.warning?.let { banner(it,true,"warning") }
        book.notice?.let { banner(it,false,"notice") }
    }

    private fun banner(value: String, error: Boolean, name: String, retry: Boolean = false) {
        val bar = row().apply {
            background = panel(if (error) BLUSH else MINT,14)
            tag = name
            pad(13,0,4,0)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val wrap = column().apply { pad(inset,5); put(bar) }
        val undo = book.undo
        bar.put(label(value,14,if (error) ALERT else PINE,idTag="$name.text").apply {
            pad(0,10)
        },0,WRAP,1f)
        when {
            !error && undo != null -> bar.put(action("undo","撤销") { book.restore(undo) },WRAP)
            retry -> bar.put(action("retry","重试") { book.reload() },WRAP)
            !error -> bar.put(action("dismiss","知道了") {
                book.dismissNotice()
                wrap.visibility = View.GONE
            },WRAP)
        }
        page.put(wrap)
    }

    private fun bar(): LinearLayout {
        val line = row().apply { pad(9,6) }
        page.put(line)
        return line
    }

    private fun library() {
        if (!shortScreen) {
            val header = row().apply { pad(inset,8,inset,0) }
            header.put(picture(R.drawable.ic_notes),dp(32),dp(32))
            header.put(label("OmniFlow Notes",16,PINE,true,lines=1),0,WRAP,1f,left=10)
            header.put(action("privacy","仅存本机",icon=R.drawable.ic_lock) { privacy() }, WRAP)
            page.put(header)
        }
        val listTop = column().apply { pad(inset,if (shortScreen) 6 else 8,inset,0) }
        val result = book.catalog
        val rows = result?.rows.orEmpty().filter { it.inScope(book.scope) }
        if (!shortScreen) {
            val title = row()
            title.put(label("我的笔记",29,INK,true,"library.title",1).apply { heading() },0,WRAP,1f)
            if (result != null) title.put(label("${rows.size} 条",15,MUTED,idTag="count"),WRAP)
            listTop.put(title)
            listTop.gap(14)
        }
        val box = row().apply { background = panel(PAPER,16,BORDER); pad(12,1,3,1) }
        box.put(picture(R.drawable.ic_search),dp(20),dp(20))
        val clear = action("search.clear","清空") { book.reload("",reset=true) }.apply {
            visibility = if (book.pendingQuery.isEmpty() && book.query.isEmpty()) View.GONE else View.VISIBLE
            textSize = 14f
        }
        val query = field("search","搜索笔记","标题、正文或标签",book.pendingQuery,16) { raw ->
            book.pendingQuery = raw
            clear.visibility = if (raw.isEmpty() && book.query.isEmpty()) View.GONE else View.VISIBLE
            manageBack()
        }.apply {
            imeOptions = (imeOptions and EditorInfo.IME_MASK_ACTION.inv()) or EditorInfo.IME_ACTION_SEARCH
            setOnEditorActionListener { _,action,key ->
                if (action == EditorInfo.IME_ACTION_SEARCH ||
                    (key?.keyCode == KeyEvent.KEYCODE_ENTER && key.action == KeyEvent.ACTION_DOWN)) {
                    book.reload(book.pendingQuery,reset=true)
                    true
                } else false
            }
        }
        search = query
        box.put(query,0,WRAP,1f,left=8)
        box.put(clear,WRAP)
        box.put(action("search.run","搜索") { book.reload(book.pendingQuery,reset=true) },WRAP)
        listTop.put(box)
        page.put(listTop)
        val scopes = row().apply { pad(inset,if (shortScreen) 4 else 12,inset,6) }
        for (s in Scope.entries) {
            val count = result?.rows?.count { it.inScope(s) }
            val caption = s.caption + if (count == null || count == 0) "" else "  $count"
            val button = action("tab." + s.name,caption,
                if (book.scope == s) Tone.CHOSEN else Tone.TAG) { book.filter(s) }
            button.pad(11,5)
            scopes.put(button,WRAP,WRAP,1f,left=if (s == Scope.ACTIVE) 0 else 6)
        }
        page.put(strip(scopes))
        banners()
        if (result != null && result.unreadable != 0) {
            banner("有 ${result.unreadable} 条笔记无法读取，已保留原文件。",true,"unreadable",true)
        }
        val contents = column().apply { pad(inset,6,inset,16) }
        if (book.query.isNotEmpty() && result != null) {
            contents.put(label("“${book.query}” 的搜索结果",14,MUTED,idTag="search.current",lines=2))
            contents.gap(10)
        }
        if (rows.isEmpty()) {
            empty(contents,result)
        } else {
            val limit = book.visibleRows
            for ((index,item) in rows.take(limit).withIndex()) {
                contents.put(card(item,index))
                contents.gap(10)
            }
            if (rows.size > limit) contents.put(action("more","显示更多笔记",Tone.LIGHT) {
                capture()
                book.visibleRows += 24
                render()
            })
        }
        val scroller = pane(contents,"library.list")
        list = scroller
        page.put(scroller,FILL,0,1f)
        if (book.listPosition > 0) scroller.post { scroller.scrollTo(0,book.listPosition) }
        val footer = row().apply { pad(inset,8,inset,12) }
        val create = action("new","＋  新建笔记",Tone.MAIN) { capture(); book.editNote() }
        create.contentDescription = "新建笔记"
        create.textSize = 17f
        create.minHeight = dp(52)
        val choose = action("import","导入摘录",Tone.LIGHT,R.drawable.ic_clip) { chooseClip() }
        choose.minHeight = dp(52)
        footer.put(choose,0,WRAP,0.43f)
        footer.put(create,0,WRAP,0.57f,left=10)
        page.put(footer)
    }

    private fun empty(contents: LinearLayout, result: Catalog?) {
        contents.gravity = Gravity.CENTER
        val noMatch = book.query.isNotBlank()
        val (title, help) = when {
            result == null -> "暂时无法显示列表" to "可修改搜索词或重新读取本机笔记。"
            result.unreadable > 0 -> "当前没有可显示的笔记" to "无法读取的文件已单独保留。"
            noMatch -> "没找到匹配的笔记" to "试试更短的关键词，或切换上方分组。"
            book.scope == Scope.PINNED -> "还没有固定笔记" to "打开常用笔记，点「固定」即可置顶。"
            book.scope == Scope.ARCHIVED -> "归档是空的" to "暂时用不到的笔记，可以先收在这里。"
            book.scope == Scope.TRASH -> "回收站是空的" to "删除的笔记会留在这里，随时可以恢复。"
            else -> "写下第一条笔记" to "记下一段想法，或列出今天的清单。"
        }
        if (!shortScreen && !noMatch && result != null && result.unreadable == 0) {
            contents.put(picture(R.drawable.mountain),FILL,dp(134))
            contents.gap(15)
        }
        contents.put(label(title,20,INK,true,"empty.title").apply { gravity = Gravity.CENTER })
        contents.put(label(help,14,MUTED,idTag="empty.help").apply { gravity = Gravity.CENTER },top=7)
        when {
            noMatch -> contents.put(action("empty.clear","清除搜索",Tone.LIGHT) {
                book.reload("",reset=true)
            },WRAP,top=16)
            result == null -> contents.put(action("empty.retry","重新读取",Tone.LIGHT) {
                book.reload()
            },WRAP,top=16)
            book.scope != Scope.ACTIVE -> contents.put(action("empty.all","返回全部笔记",Tone.LIGHT) {
                book.filter(Scope.ACTIVE)
            },WRAP,top=16)
        }
    }

    private fun card(item: Row, index: Int): View {
        val box = column().apply {
            tag = "note.$index"
            pad(16,14)
            isFocusable = true
            background = surface(if (item.pinned && !item.archived && !item.ref.trashed) SAND else WHITE,18,BORDER)
            setOnClickListener { capture(); book.open(item.ref) }
        }
        val top = row()
        if (item.pinned && !item.archived && !item.ref.trashed) {
            top.put(picture(R.drawable.ic_pin),dp(19),dp(19))
            top.gap(6)
        }
        top.put(label(item.title,18,INK,true,"note.$index.title",2),0,WRAP,1f)
        box.put(top)
        val excerpt = if (item.imported) item.summary else ReadingText.excerpt(item.summary)
        box.put(label(excerpt,15,MUTED,idTag="note.$index.summary",lines=2).apply {
            setLineSpacing(0f,1.18f)
        },top=6)
        val meta = row()
        val detail = if (item.ref.trashed) "回收站" else if (item.archived) "已归档"
            else (if (item.imported) "摘录  " else "") + item.tags.take(3).joinToString("  ") { "#$it" }
        meta.put(label(detail,13,GREEN,idTag="note.$index.tags",lines=1),0,WRAP,1f)
        meta.put(label(date.format(Date(item.updated)),12,MUTED),WRAP,left=10)
        box.put(meta,top=12)
        box.contentDescription = listOfNotNull(if (item.pinned) "已固定" else null,
            item.title,excerpt,detail,date.format(Date(item.updated))).joinToString("，")
        return box
    }

    /** No share receiver or shared workspace. Only a file explicitly returned by this picker. */
    @Suppress("DEPRECATION")
    private fun chooseClip() {
        if (!book.requestFile()) return
        capture()
        hideKeyboard()
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            type = "application/json"
            addCategory(Intent.CATEGORY_OPENABLE)
            putExtra(Intent.EXTRA_LOCAL_ONLY,true)
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE,false)
            putExtra(Intent.EXTRA_MIME_TYPES,arrayOf("application/json","text/json","text/plain","application/octet-stream"))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            startActivityForResult(intent,OPEN_CLIP)
        } catch (_: ActivityNotFoundException) {
            book.fileResult(ClipIssue.PICKER)
        } catch (_: SecurityException) {
            book.fileResult(ClipIssue.READ)
        }
    }

    @Suppress("DEPRECATION","OVERRIDE_DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode != OPEN_CLIP) {
            super.onActivityResult(requestCode,resultCode,data)
            return
        }
        if (!book.waitingForFile) return
        if (resultCode != RESULT_OK) { book.fileResult(); return }
        val uri = data?.data
        if (uri == null || uri.scheme != ContentResolver.SCHEME_CONTENT || uri.authority.isNullOrBlank() ||
            (data.clipData?.itemCount ?: 0) > 1) {
            book.fileResult(ClipIssue.SELECTION)
            return
        }
        val resolver = applicationContext.contentResolver
        book.fileResult { resolver.openInputStream(uri) }
    }

    private fun clipPreview() {
        val clip = requireNotNull(book.previewClip)
        val original = book.previousClip
        val top = row().apply { pad(inset,12) }
        top.put(label("摘录预览",23,INK,true,"clip.heading").apply { heading() },0,WRAP,1f)
        top.put(label("只读",14,GREEN,true).apply {
            background = panel(MINT,10)
            pad(12,6)
        },WRAP)
        page.put(top)
        banners()
        val stack = column().apply { pad(inset,6,inset,24) }
        if (original == null) {
            stack.put(label("按纯文本显示，确认后才保存。",14,MUTED,
                idTag="clip.info").apply { setLineSpacing(0f,1.2f) })
        } else {
            val scope = when {
                original.ref.trashed -> "回收站"
                original.archived -> "归档"
                else -> "全部笔记"
            }
            val info = column().apply { background = panel(SAND,15); pad(15,13) }
            info.put(label("该摘录已导入，未重复创建。",15,INK,true,"clip.duplicate"))
            info.put(label("原笔记在「$scope」",14,MUTED,idTag="clip.scope"),top=6)
            info.put(label(original.title,16,PINE,true,"clip.original",3),top=5)
            stack.put(info)
        }
        stack.put(label(clip.title,24,INK,true,"clip.title").apply { heading() },top=22)
        stack.put(label("文件中的来源",13,GREEN,true),top=16)
        stack.put(label(clip.origin.label,15,MUTED,idTag="clip.source"),top=4)
        stack.gap(16)
        stack.rule()
        stack.put(label(clip.text,17,INK,idTag="clip.body").apply {
            setLineSpacing(0f,1.38f)
        },top=16)
        stack.gap(20)
        stack.put(label("摘录 ID",13,MUTED))
        stack.put(label(clip.origin.key,13,MUTED,idTag="clip.id").apply {
            typeface = Typeface.MONOSPACE
        },top=3)
        page.put(pane(stack,"clip.scroll"),FILL,0,1f)
        page.rule()
        val bottom = row().apply { pad(inset,10,inset,12) }
        bottom.put(action("clip.cancel","取消",Tone.TAG) { book.cancelClip() },0,WRAP,0.36f)
        val action = if (original == null)
            action("clip.confirm","确认导入",Tone.MAIN) { book.confirmClip() }
        else action("clip.open","查看原笔记",Tone.MAIN) { book.openOriginal() }
        bottom.put(action,0,WRAP,0.64f,left=10)
        page.put(bottom)
    }

    private fun reader(note: Note) {
        val toolbar = bar()
        toolbar.put(action("back","笔记",icon=R.drawable.ic_back) { book.reload() },WRAP)
        toolbar.put(Space(this),0,1,1f)
        when {
            note.ref.trashed -> toolbar.put(label("回收站 · 只读",14,MUTED),WRAP)
            note.archived -> toolbar.put(label("已归档 · 只读",14,MUTED),WRAP)
            else -> toolbar.put(action("edit","编辑",Tone.LIGHT,R.drawable.ic_pencil) {
                book.editNote(note)
            },WRAP)
        }
        banners()
        val status = buildString {
            if (note.pinned) append("已固定  ·  ")
            append(date.format(Date(note.updated)))
            append("  ·  第 ").append(note.revision).append(" 版")
        }
        reading(note.title,note.body,note.tags,status,note.origin)
        page.rule()
        val actions = row().apply { pad(inset,10,inset,12) }
        when {
            note.ref.trashed -> actions.put(action("restore","恢复笔记",Tone.MAIN) {
                book.restore(note.ref)
            },0,WRAP,1f)
            else -> {
                if (!note.archived) actions.put(action("pin",if (note.pinned) "取消固定" else "固定",
                    if (note.pinned) Tone.LIGHT else Tone.TAG) { book.change(Change.PIN) },0,WRAP,1f)
                actions.put(action("archive",if (note.archived) "取消归档" else "归档",Tone.TAG) {
                    book.change(Change.ARCHIVE)
                },0,WRAP,1f,left=if (note.archived) 0 else 8)
                actions.put(action("delete","删除",Tone.REMOVE) {
                    confirm("移入回收站？","所有版本都会保留。可以立即撤销，也可以从回收站恢复。","移入回收站") {
                        book.trash()
                    }
                },0,WRAP,1f,left=8)
            }
        }
        page.put(actions)
    }

    private fun reading(title: String, body: String, tags: List<String>, status: String, origin: Origin?) {
        val stack = column().apply { pad(inset,14,inset,30) }
        stack.put(label(title.ifBlank { "未命名笔记" },27,INK,true,"reader.title").apply {
            heading()
            typeface = Typeface.create("serif",Typeface.BOLD)
            setTextIsSelectable(true)
        })
        stack.put(label(status,13,MUTED,idTag="reader.meta"),top=12)
        if (tags.isNotEmpty()) stack.put(label(tags.joinToString("   ") { "#$it" },14,GREEN,
            idTag="reader.tags").apply { setLineSpacing(0f,1.25f) },top=10)
        if (origin != null) {
            stack.put(label("摘录来源",13,GREEN,true),top=14)
            stack.put(label(origin.label,15,MUTED,idTag="reader.source"),top=3)
        }
        stack.gap(19)
        stack.rule()
        val display = if (origin == null) ReadingText.render(body) else body
        stack.put(label(display,18,INK,idTag="reader.body").apply {
            setLineSpacing(0f,1.4f)
            setTextIsSelectable(true)
            linksClickable = false
        },top=20)
        page.put(pane(stack,"reader.scroll"),FILL,0,1f)
    }

    private fun requestCancel() {
        capture()
        if (!book.hasChanges) book.abandon()
        else confirm("放弃未保存的修改？","本次修改将丢失，之前保存的笔记不会改变。","放弃修改") {
            book.abandon()
        }
    }
    private fun submit() {
        capture()
        if (book.conflict) {
            confirm("另存为新笔记？","已保存的原件将保持不变。","另存为新笔记") { book.save(true) }
        } else book.save()
    }

    private fun editBar(isPreview: Boolean) {
        val toolbar = bar()
        if (isPreview) toolbar.put(action("resume","返回编辑",icon=R.drawable.ic_back) {
            book.preview(false)
        },WRAP)
        else toolbar.put(action("cancel","取消") { requestCancel() },WRAP)
        toolbar.put(Space(this),0,1,1f)
        if (!isPreview) toolbar.put(action("preview","预览",icon=R.drawable.ic_read) {
            capture()
            book.preview(true)
        },WRAP)
        toolbar.put(action("save",if (book.conflict) "另存为" else "保存",Tone.MAIN) {
            submit()
        },WRAP,left=6)
        banners()
    }

    private fun draftPreview() {
        editBar(true)
        val d = book.draft
        reading(d.title,d.body.ifBlank { "还没有正文" },
            d.tags.split(',', '，').map { it.trim() }.filter { it.isNotEmpty() },"预览 · 尚未保存",book.selected?.origin)
    }

    private fun edit() {
        editBar(false)
        val d = book.draft
        val fields = column().apply { pad(inset,6,inset,12) }
        val name = field("editor.title","笔记标题","标题",d.title,25) {
            book.draft = book.draft.copy(title=it)
        }.apply { typeface = Typeface.create("serif",Typeface.BOLD) }
        fields.put(name)
        val tags = field("editor.tags","标签，选填","标签，用逗号分隔（选填）",d.tags,15) {
            book.draft = book.draft.copy(tags=it)
        }.apply { setTextColor(GREEN) }
        fields.put(tags)
        fields.rule()
        val count = label("",13,MUTED,idTag="editor.count")
        fun updateCount(value: String) {
            count.text = getString(R.string.count_characters,value.codePointCount(0,value.length))
            count.setTextColor(if (value.length > 30000) ALERT else MUTED)
        }
        updateCount(d.body)
        val content = field("editor.body","笔记正文","写下想法…",d.body,18,true) {
            book.draft = book.draft.copy(body=it)
            updateCount(it)
        }.apply {
            setLineSpacing(0f,1.3f)
            minLines = 6
            setSelection(book.selection.coerceIn(0,text.length))
            pad(0,16)
        }
        editor = content
        fields.put(content,FILL,WRAP,1f)
        val scroll = pane(fields,"editor.scroll")
        page.put(scroll,FILL,0,1f)
        page.rule()
        val controls = row().apply { pad(9,2) }
        if (book.selected?.origin != null) {
            controls.put(label("摘录 · 纯文本",14,GREEN,idTag="editor.plain").apply { pad(9,12) }, WRAP)
        } else for ((key,caption) in listOf("heading" to "标题","bold" to "加粗","task" to "清单","quote" to "引用")) {
            controls.put(action("format.$key",caption) { format(content,key) },WRAP)
        }
        controls.put(Space(this),0,1,1f)
        controls.put(count,WRAP,left=8)
        controls.gap(10)
        page.put(strip(controls))
        // Do not force a keyboard on rotation or preview. Keep validation errors visible.
        val target = if (book.warning?.contains("标题") == true || (!book.isEditing && d.title.isEmpty()))
            name else if (book.warning?.contains("标签") == true) tags else content
        target.requestFocus()
    }

    private fun format(input: EditText, action: String) {
        if (book.busy) return
        input.requestFocus()
        val text = input.text
        val a = minOf(input.selectionStart,input.selectionEnd).coerceAtLeast(0)
        val b = maxOf(input.selectionStart,input.selectionEnd).coerceAtLeast(a)
        if (action == "bold") {
            val existing = text.substring(a,b)
            text.replace(a,b,"**$existing**")
            input.setSelection(a+2,b+2)
        } else {
            val prefix = when (action) { "task" -> "- [ ] "; "heading" -> "# "; else -> "> " }
            val line = if (a == 0) 0 else text.lastIndexOf('\n',a-1)+1
            if (text.startsWith(prefix,line)) {
                text.delete(line,line+prefix.length)
                input.setSelection(maxOf(line,a-prefix.length),maxOf(line,b-prefix.length))
            } else {
                text.insert(line,prefix)
                input.setSelection(a+prefix.length,b+prefix.length)
            }
        }
        book.selection = input.selectionEnd
    }
}
