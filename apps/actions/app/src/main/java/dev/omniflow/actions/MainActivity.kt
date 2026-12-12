package dev.omniflow.actions

import android.app.Dialog
import android.database.sqlite.SQLiteException
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.viewModels
import androidx.core.view.isGone
import androidx.lifecycle.ViewModel

internal class Session : ViewModel() {
    var initialized = false
    val workspace = Workspace()
    var recoverable: SavedFlow? = null
}

class MainActivity : ComponentActivity() {
    internal val session: Session by viewModels()
    internal val workspace: Workspace get() = session.workspace
    internal lateinit var book: LocalBook
    internal var popup: Dialog? = null
    internal var foreground = false
    private lateinit var root: LinearLayout
    private lateinit var notice: TextView
    private lateinit var body: LinearLayout
    private lateinit var dock: LinearLayout
    private lateinit var scroller: ScrollView
    // Only the review owns Back. Editor navigation belongs to the system.
    private val backToEditor = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            val active = popup
            if (active?.isShowing == true) active.cancel()
            else if (workspace.review != null) returnToEditor()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        book = LocalBook(this)
        val retained = session.initialized
        session.initialized = true
        onBackPressedDispatcher.addCallback(this, backToEditor)
        workspace.discardApproval()
        root = line().apply {
            id = R.id.root
            setBackgroundColor(Ink.fog)
        }
        setContentView(root)
        if (Build.VERSION.SDK_INT >= 35) {
            root.setOnApplyWindowInsetsListener { view, insets ->
                val safe = insets.getInsets(WindowInsets.Type.systemBars() or
                    WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
                insets
            }
            root.requestApplyInsets()
        }
        render()
        if (!retained && savedInstanceState == null) {
            when (val launch = TextHandoff.incoming(intent)) {
                is Incoming.Plain -> {
                    workspace.replaceInput(launch.value)
                    render()
                    announce("已带入所选文字，仅在本页编辑，不会改写来源应用。")
                }
                is Incoming.Rejected -> announce(launch.reason, true)
                Incoming.None -> Unit
            }
        } else if (!retained) {
            announce("应用已重新启动。未保存会话文字，已保存的流程仍在流程库。")
        }
    }

    override fun onResume() {
        super.onResume()
        foreground = true
    }

    override fun onPause() {
        foreground = false
        workspace.discardApproval()
        if (popup?.findViewById<View>(R.id.share_confirm) != null) popup?.dismiss()
        super.onPause()
    }

    override fun onDestroy() {
        popup?.dismiss()
        book.close()
        super.onDestroy()
    }

    internal fun announce(message: String, warning: Boolean = false) {
        notice.text = message
        notice.setTextColor(if (warning) Ink.warning else Ink.green)
        notice.background = shape(if (warning) Ink.warm else Ink.mint, 12)
        notice.visibility = View.VISIBLE
        scroller.scrollTo(0, 0)
    }

    internal fun reportFailure(error: Throwable) {
        val message = (error as? InvalidFlow)?.reason ?: getString(R.string.unavailable)
        val inline = popup?.findViewById<TextView>(R.id.status_line)
        if (inline != null) {
            inline.text = message
            inline.visibility = View.VISIBLE
        } else announce(message, true)
    }

    internal fun safely(block: () -> Unit) {
        try {
            block()
        } catch (error: InvalidFlow) {
            reportFailure(error)
        } catch (error: SQLiteException) {
            reportFailure(error)
        }
    }

    internal fun hideKeyboard() {
        currentFocus?.let {
            (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager)
                .hideSoftInputFromWindow(it.windowToken, 0)
            it.clearFocus()
        }
    }

    internal fun render(keepPosition: Boolean = false) {
        val previousY = if (keepPosition && ::scroller.isInitialized) scroller.scrollY else 0
        hideKeyboard()
        root.removeAllViews()
        val reviewing = workspace.review != null
        val width = if (resources.configuration.screenWidthDp > 740) dp(700) else FILL
        val top = line(false).apply {
            setBackgroundColor(Ink.white)
            pad(14, 5)
        }
        if (reviewing) {
            top.put(iconButton(R.drawable.ic_back, getString(R.string.return_editor), R.id.back_edit) {
                returnToEditor()
            }, dp(48), dp(48))
            top.grow(label("结果预览", 20, Ink.black, true, R.id.heading).apply { heading() }, left = 5)
        } else {
            top.put(picture(R.drawable.ic_mark), dp(32), dp(32))
            val title = label(getString(R.string.app_name), 18, Ink.forest, true, R.id.brand)
            title.letterSpacing = -0.03f
            top.grow(title, left = 8, right = 4)
            top.put(action(getString(R.string.library), R.id.open_library) { showLibrary() }, NATURAL)
        }
        top.put(iconButton(R.drawable.ic_clock, getString(R.string.history), R.id.top_history) {
            showHistory()
        }, dp(48), dp(48))
        root.put(top)
        root.rule()

        val wrap = line().apply { gravity = Gravity.CENTER_HORIZONTAL }
        body = line().apply {
            id = R.id.main_content
            pad(16, 14)
        }
        wrap.put(body, width)
        scroller = ScrollView(this).apply {
            id = R.id.scroll
            isFillViewport = true
            isSaveEnabled = false
            addView(wrap, FrameLayout.LayoutParams(FILL, NATURAL))
        }
        root.put(scroller, height = 0, weight = 1f)
        notice = body.put(label("", 14, viewId = R.id.notice).apply {
            visibility = View.GONE
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            pad(12, 10)
        }, bottom = 12)
        root.rule()
        val footer = line().apply {
            setBackgroundColor(Ink.white)
            gravity = Gravity.CENTER_HORIZONTAL
        }
        dock = line(false).apply { pad(14, 10) }
        footer.put(dock, width)
        root.put(footer)
        val review = workspace.review
        if (review == null) editorPage() else reviewPage(review)
        backToEditor.isEnabled = reviewing
        if (previousY > 0) {
            val scroll = scroller
            scroll.post { scroll.scrollTo(0, previousY) }
        }
    }

    private fun hero(): View {
        val example = action(getString(R.string.example), R.id.sample) {
            workspace.replaceInput(Presets.SAMPLE, sample = true)
            render()
            announce("已填入示例文字。可编辑、预览或撤销。")
        }.apply {
            setPaddingRelative(0, 0, dp(8), 0)
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_book, 0, 0, 0)
            compoundDrawablePadding = dp(6)
        }
        // Leave space for the input field on short screens and in split-screen mode.
        if (resources.configuration.screenHeightDp in 1..440) {
            return line(false).apply {
                background = shape(Ink.cream, 14)
                pad(13, 2)
                grow(label("文本工作台", 18, Ink.forest, true, R.id.heading).apply { heading() })
                put(example, NATURAL)
            }
        }
        val box = FrameLayout(this).apply {
            background = shape(Ink.cream, 17)
            clipToOutline = true
            minimumHeight = dp(110)
        }
        val scene = picture(R.drawable.wetland).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        box.addView(scene, FrameLayout.LayoutParams(dp(211), FILL, Gravity.END or Gravity.BOTTOM))
        val wash = View(this).apply {
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(Ink.cream, Ink.cream, 0x00F7F2E3)
            )
        }
        box.addView(wash, FrameLayout.LayoutParams(dp(216), FILL))
        val copy = line().apply { pad(15, 10) }
        copy.put(label("本地处理 · 无需联网", 12, Ink.muted), top = 2)
        copy.put(label("文本工作台", 23, Ink.forest, true, R.id.heading).apply { heading() }, top = 4)
        copy.put(example, NATURAL)
        box.addView(copy, FrameLayout.LayoutParams(NATURAL, NATURAL, Gravity.CENTER_VERTICAL or Gravity.START))
        return box
    }

    private fun editorPage() {
        val state = workspace.editor
        body.put(hero())
        val entry = body.put(card(12), top = 12)
        val bar = entry.put(line(false))
        bar.grow(label(if (state.sample) "示例文字" else "原文", 16, Ink.black, true, R.id.original_label).apply {
            labelFor = R.id.text_input
        })
        val counter = bar.put(label("", 12, Ink.muted, viewId = R.id.counter), NATURAL, right = 6)
        val clear = bar.put(action("清空", R.id.clear_input, enabled = state.raw.isNotEmpty()) {
            workspace.replaceInput("")
            render()
            announce("原文已清空，可撤销。")
        }, NATURAL)
        val input = entry.put(field("原文", getString(R.string.original_hint), true).apply {
            id = R.id.text_input
            setText(state.raw)
            setSelection(text.length)
        })
        entry.put(label("原文仅保留在本次会话。", 12, Ink.muted), top = 9, bottom = 2)

        val flowTitle = body.put(line(false), top = 9)
        val title = if (state.modified) "${state.name} · 已调整" else state.name
        flowTitle.grow(label(title, 17, Ink.black, true, R.id.flow_title).apply { heading() }, right = 6)
        flowTitle.put(action(getString(R.string.save), R.id.save_flow, enabled = state.steps.isNotEmpty()) {
            saveDialog()
        }, NATURAL)
        val rowHolder = body.put(line().apply { id = R.id.step_list })
        if (state.steps.isEmpty()) {
            rowHolder.put(label(getString(R.string.empty_flow), 14, Ink.muted).apply { pad(10, 15) })
        }
        state.steps.forEachIndexed { index, step ->
            val row = rowHolder.put(line(false).apply {
                background = shape(Ink.white, 14, Ink.line)
                pad(6, 7)
            }, top = if (index == 0) 0 else 8)
            val check = CheckBox(this).apply {
                tag = "enable-$index"
                isChecked = step.enabled
                gravity = Gravity.CENTER
                contentDescription = "第 ${index + 1} 步，${step.operation.title}"
                minimumHeight = dp(48)
                minimumWidth = dp(48)
                isSaveEnabled = false
                setOnClickListener {
                    val next = state.steps.toMutableList()
                    next[index] = step.copy(enabled = isChecked)
                    workspace.setSteps(next)
                    render(true)
                }
            }
            row.put(check, dp(48), dp(48))
            val detail = line().apply {
                isClickable = true
                isFocusable = true
                minimumHeight = dp(48)
                gravity = Gravity.CENTER_VERTICAL
                tag = "step-$index"
                background = interactive(Color.TRANSPARENT)
                contentDescription = "编辑第 ${index + 1} 步，${step.operation.title}。${step.detail}"
                setOnClickListener { stepMenu(index) }
            }
            val tone = if (step.enabled) Ink.black else Ink.muted
            detail.put(label("${index + 1}  ${step.operation.title}", 15, tone, true))
            detail.put(label(if (step.enabled) step.detail else "已停用，本次跳过", 12, Ink.muted), top = 3)
            row.grow(detail)
            row.put(iconButton(R.drawable.ic_more, "调整第 ${index + 1} 步") {
                stepMenu(index)
            }.apply { tag = "more-$index" }, dp(48), dp(48))
        }
        val options = body.put(line(false), top = 6, bottom = 6)
        options.grow(label("已启用 ${state.steps.count { it.enabled }} / ${state.steps.size} 步", 13, Ink.muted, viewId = R.id.step_count))
        options.put(action(getString(R.string.add_step), R.id.add_step, enabled = state.steps.size < TextFlow.MAX_STEPS) {
            operationPicker()
        }.apply {
            setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_add,0,0,0)
        }, NATURAL)

        val undo = dock.put(iconButton(R.drawable.ic_undo, getString(R.string.undo), R.id.undo, workspace.canUndo) {
            travel(true)
        }, dp(48), dp(48))
        dock.put(iconButton(R.drawable.ic_redo, getString(R.string.redo), R.id.redo, workspace.canRedo) {
            travel(false)
        }, dp(48), dp(48))
        val preview = action(getString(R.string.preview), R.id.preview, Tone.MAIN) {
            safely {
                workspace.preview()
                render()
            }
        }
        dock.grow(preview, left = 12)

        fun refresh() {
            val text = workspace.editor.raw
            val issue = TextFlow.inputError(text)
            val countText = "${text.length} / ${TextFlow.MAX_TEXT}"
            counter.text = countText
            counter.setTextColor(if (issue != null && text.isNotBlank()) Ink.warning else Ink.muted)
            clear.isEnabled = text.isNotEmpty()
            clear.paint(Tone.LINK)
            undo.isEnabled = workspace.canUndo
            undo.imageTintList = android.content.res.ColorStateList.valueOf(if (workspace.canUndo) Ink.green else Ink.muted)
            preview.isEnabled = issue == null && workspace.editor.steps.any { it.enabled }
            preview.paint(Tone.MAIN)
            preview.contentDescription = when {
                issue != null -> "预览结果。$issue"
                workspace.editor.steps.none { it.enabled } -> "预览结果。至少启用一个步骤。"
                else -> getString(R.string.preview)
            }
        }
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                workspace.type(s?.toString().orEmpty())
                findViewById<TextView>(R.id.original_label).text = getString(R.string.original)
                val redo = findViewById<View>(R.id.redo)
                redo.isEnabled = false
                redo.alpha = .5f
                notice.visibility = View.GONE
                refresh()
                val problem = TextFlow.inputError(workspace.editor.raw)
                input.error = problem.takeIf { workspace.editor.raw.isNotBlank() }
            }
        })
        refresh()
    }

    private fun travel(undo: Boolean) {
        val moved = if (undo) workspace.undo() else workspace.redo()
        if (!moved) return
        render()
        logLocal(if (undo) RecordType.UNDONE else RecordType.REDONE)
    }

    private fun logLocal(kind: RecordType, review: Review? = null) {
        try {
            val steps = review?.output?.stages?.map { it.step.operation }.orEmpty()
            if (review == null) book.record(kind, steps) else book.record(kind, steps, review.id)
            announce(kind.title + "。")
        } catch (_: SQLiteException) {
            announce(kind.title + "。未能保存本地记录。", true)
        }
    }

    private fun returnToEditor() {
        workspace.cancel()
        render()
    }

    private fun reviewPage(review: Review) {
        val result = review.output.result
        val changed = result != review.source.raw
        val panel = body.put(card())
        val title = panel.put(line(false))
        title.grow(label(if (review.source.sample) "示例结果" else "处理后", 18, Ink.black, true, R.id.result_title))
        title.put(label("${result.length} 个字符", 13, Ink.muted), NATURAL)
        panel.put(label(result, 16, viewId = R.id.output).apply {
            background = shape(Ink.fog, 12)
            pad(14)
            setLineSpacing(dp(4).toFloat(), 1f)
        }, top = 12)
        val raw = label(review.source.raw, 15, Ink.muted, viewId = R.id.preview_original).apply {
            background = shape(Ink.cream, 12)
            pad(14)
            visibility = View.GONE
        }
        lateinit var compare: Button
        compare = action("展开原文对照", R.id.compare) {
            raw.isGone = !raw.isGone
            compare.setText(if (raw.isGone) R.string.expand else R.string.collapse)
        }
        panel.put(compare, top = 3)
        panel.put(raw)

        val trace = body.put(card().apply { id = R.id.detail_steps }, top = 14)
        trace.put(label("${review.source.name} · ${review.output.stages.size} 步", 17, Ink.black, true))
        review.output.stages.forEach { stage ->
            val row = trace.put(line(false), top = 12)
            row.grow(label("${stage.ordinal}  ${stage.step.operation.title}", 14, Ink.black), right = 6)
            val count = if (stage.changed) "${stage.before} → ${stage.after} 字符" else "未变化"
            row.put(label(count, 13, Ink.muted), NATURAL)
            if (stage.step.operation == Operation.KEEP) trace.put(label(stage.step.detail, 13, Ink.muted), top = 4)
        }
        val impact = if (changed) "替换只影响本页文字，可撤销。分享需另行确认。" else "结果与原文相同，无需替换。分享需另行确认。"
        trace.put(label(impact, 13, Ink.green, viewId = R.id.preview_info).apply {
            background = shape(Ink.mint, 11)
            pad(12,10)
        }, top = 14)
        dock.grow(action(getString(R.string.share), R.id.share, Tone.OUTLINE) {
            shareDialog(review)
        }, right = 6)
        dock.grow(action(getString(R.string.replace), R.id.apply, Tone.MAIN, changed) {
            if (workspace.apply(review)) {
                render()
                logLocal(if (review.source.sample) RecordType.SAMPLE else RecordType.REPLACED, review)
            }
        }, left = 6)
    }
}
