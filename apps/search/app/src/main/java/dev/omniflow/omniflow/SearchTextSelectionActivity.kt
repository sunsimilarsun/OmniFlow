package dev.omniflow.omniflow

import android.app.Activity
import android.app.ActivityManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.OperationCanceledException
import android.os.SystemClock
import android.text.Editable
import android.text.InputFilter
import android.text.TextWatcher
import android.view.View
import android.view.WindowInsets
import android.widget.*
import java.util.UUID

/** Explicit local clipboard action. Text is never persisted or put in this page's base Intent by intent(). */
class SearchTextSelectionActivity : Activity() {
    companion object {
        private const val TOKEN = "text_selection_token"
        private const val PAGE_SIZE = 64
        private data class Payload(val text: String, val time: Long)
        private val pending = LinkedHashMap<String, Payload>()
        fun intent(context: Context, text: CharSequence? = null): Intent =
            Intent(context, SearchTextSelectionActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS).apply {
                    if (text != null) {
                        SearchTextSelectionPolicy.validate(text)
                        val now = SystemClock.elapsedRealtime()
                        val token = UUID.randomUUID().toString()
                        synchronized(pending) {
                            pending.entries.removeAll { now - it.value.time > 60_000 }
                            while (pending.size >= 8) pending.remove(pending.keys.first())
                            pending[token] = Payload(text.toString(), now)
                        }
                        putExtra(TOKEN, token)
                    }
                }
        private fun consume(token: String?): String? = synchronized(pending) {
            val payload = token?.let(pending::remove)
            payload?.takeIf { SystemClock.elapsedRealtime() - it.time <= 60_000 }?.text
        }
    }

    private data class Draft(val text: String, val characters: Boolean,
        val blocks: List<SearchTextSelectionPolicy.Block>?, val selected: Set<Int>, val page: Int)
    private val ui = Handler(Looper.getMainLooper())
    private val worker = SearchLoadCoordinator("search-text-segmentation")
    private lateinit var input: EditText
    private lateinit var characters: CheckBox
    private lateinit var rows: LinearLayout
    private lateinit var status: TextView
    private lateinit var output: TextView
    private lateinit var search: Button
    private lateinit var copy: Button
    private lateinit var merge: Button
    private var source = ""
    private var blocks: List<SearchTextSelectionPolicy.Block>? = null
    private var selected = emptySet<Int>()
    private var page = 0
    private var epoch = 0L
    private var resumed = false
    private var filling = false
    private var parsing = false
    private val parseLater = Runnable { parse() }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val restored = lastNonConfigurationInstance as? Draft
        var initial = restored?.text.orEmpty()
        var notice = "只在点击时读取剪贴板；文本只在本页内存中处理，不联网。"
        if (restored == null && state == null) {
            runCatching {
                consume(intent.getStringExtra(TOKEN)) ?: intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.let {
                    SearchTextSelectionPolicy.validate(it); it.toString()
                }.orEmpty()
            }.onSuccess { initial = it }.onFailure { notice = it.message ?: "预填文本不可读" }
        } else if (restored == null) notice = "页面已重建，文本未持久保存；请重新粘贴。"
        // A raw EXTRA_TEXT caller is supported, but callers should use intent() to keep task metadata clean.
        setIntent(Intent(this, SearchTextSelectionActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS))
        excludeCurrentTask()
        val palette = OmniPalette.current(this)
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(14), dp(16), dp(14))
            setBackgroundColor(palette.screen)
        }
        body.addView(label("选择文字再搜索", 21f))
        body.addView(label("点选词块后按原文顺序组合；跳过词块用空格，跨段保留换行。可切换按字并合并相邻选择。", 12f))
        body.addView(button("读取剪贴板") { readClipboard() })
        input = EditText(this).apply {
            hint = "粘贴或输入文本"; minLines = 2; maxLines = 5
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
            isSaveEnabled = false
            OmniNativeUi.styleGlassInput(this@SearchTextSelectionActivity, this, palette)
            filters = arrayOf(InputFilter { incoming, start, end, dest, dstart, dend ->
                if (dest.length - (dend - dstart) + (end - start) > SearchTextSelectionPolicy.MAX_TEXT) {
                    status.text = "最多处理 ${SearchTextSelectionPolicy.MAX_TEXT} 个字符；此次输入未加入"
                    dest.subSequence(dstart, dend)
                } else null
            })
        }
        body.addView(input)
        characters = CheckBox(this).apply { text = "按字切分（仍保留 URL、邮箱、英文组合和完整表情）"; setTextColor(palette.text); isSaveEnabled = false }
        body.addView(characters)
        body.addView(button("重新分词") { invalidate(); parse() })
        val selectionActions = LinearLayout(this)
        listOf("全选" to { selected = blocks?.indices?.toSet().orEmpty(); refreshSelection() },
            "清空选择" to { selected = emptySet(); refreshSelection() },
            "反选" to { selected = blocks?.indices?.filterNot { it in selected }?.toSet().orEmpty(); refreshSelection() })
            .forEach { (text, action) -> selectionActions.addView(button(text, action), LinearLayout.LayoutParams(0, -2, 1f)) }
        body.addView(selectionActions)
        merge = button("合并选中词块") {
            val current = blocks ?: return@button
            runCatching { SearchTextSelectionPolicy.merge(source, current, selected) }
                .onSuccess { blocks = it.blocks; selected = it.selected; page = 0; refreshSelection() }
                .onFailure { status.text = it.message }
        }
        body.addView(merge)
        rows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        body.addView(rows)
        status = label(notice, 12f).apply { setPadding(dp(16), dp(4), dp(16), dp(4)) }
        output = label("尚未选择词块", 15f).apply { maxLines = 3; contentDescription = "组合文本预览"; isSaveEnabled = false }
        val actions = LinearLayout(this)
        copy = button("复制组合") { combined()?.let { text ->
            runCatching { (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                .setPrimaryClip(ClipData.newPlainText("所选文字", text)) }
                .onSuccess { status.text = "已复制所选文字" }.onFailure { status.text = "复制失败，请重试" }
        } }
        search = button("填入搜索") { combined()?.let { text ->
            runCatching { startActivity(Intent(this, SearchMainActivity::class.java)
                .setAction(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)) }
                .onSuccess { finish() }.onFailure { status.text = "搜索页暂不可用；文本仍保留在本页" }
        } }
        actions.addView(copy, LinearLayout.LayoutParams(0, -2, 1f)); actions.addView(search, LinearLayout.LayoutParams(0, -2, 1f))
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(palette.screen)
            addView(ScrollView(this@SearchTextSelectionActivity).apply { addView(body) }, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(status)
            output.setPadding(dp(16), dp(4), dp(16), dp(4)); addView(output)
            actions.setPadding(dp(12), dp(4), dp(12), dp(8)); addView(actions)
        }
        setContentView(root)
        OmniNativeUi.applySystemBarContrast(window, palette.dark)
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            root.setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                val ime = insets.getInsets(WindowInsets.Type.ime())
                view.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
                WindowInsets.CONSUMED
            }
        }
        filling = true; input.setText(initial); characters.isChecked = restored?.characters == true; filling = false
        source = initial; blocks = restored?.blocks; selected = restored?.selected.orEmpty(); page = restored?.page ?: 0
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (!filling) { invalidate(); ui.postDelayed(parseLater, 180) }
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })
        characters.setOnCheckedChangeListener { _, _ -> if (!filling) { invalidate(); parse() } }
        refreshSelection()
    }

    override fun onResume() { super.onResume(); resumed = true; if (blocks == null) parse() }
    override fun onPause() { resumed = false; epoch++; worker.cancel(); ui.removeCallbacks(parseLater); parsing = false; super.onPause() }
    override fun onDestroy() { worker.close(); ui.removeCallbacksAndMessages(null); super.onDestroy() }
    override fun onRetainNonConfigurationInstance(): Any = Draft(input.text.toString(), characters.isChecked,
        blocks?.takeIf { source == input.text.toString() }, selected.toSet(), page)
    override fun onSaveInstanceState(out: Bundle) { super.onSaveInstanceState(out); out.putBoolean("opened", true) }

    @Suppress("DEPRECATION") private fun excludeCurrentTask() {
        runCatching { (getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.appTasks
            ?.firstOrNull { it.taskInfo.id == taskId }?.setExcludeFromRecents(true) }
    }
    private fun readClipboard() {
        // Do not coerce a URI/Intent into text: that can access a provider. Read only explicit plain text.
        runCatching {
            val clip = (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip
            val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text ?: error("剪贴板没有可读取的文本")
            SearchTextSelectionPolicy.validate(text); text.toString()
        }.onSuccess { input.setText(it); input.setSelection(input.text.length) }
            .onFailure { status.text = it.message ?: "剪贴板暂不可读，请手动粘贴" }
    }
    private fun invalidate() {
        epoch++; worker.cancel(); ui.removeCallbacks(parseLater)
        blocks = null; selected = emptySet(); page = 0; parsing = false
        status.text = "文本已改变，正在等待重新分词…"; refreshSelection()
    }
    private fun parse() {
        if (!resumed) return
        ui.removeCallbacks(parseLater)
        val text = input.text.toString(); val byCharacter = characters.isChecked; val token = ++epoch
        blocks = null; selected = emptySet(); page = 0; parsing = true
        status.text = "正在本机分词…"; refreshSelection()
        if (!worker.submit { current ->
            val result = runCatching { SearchTextSelectionPolicy.segment(text, byCharacter, current) }
            if (current()) ui.post {
                if (!resumed || isFinishing || isDestroyed || token != epoch || input.text.toString() != text || characters.isChecked != byCharacter) return@post
                parsing = false
                result.onSuccess { source = text; blocks = it; status.text = if (it.isEmpty()) "请输入或粘贴需要选择的文本" else "已分为 ${it.size} 个词块；点选后组合" }
                    .onFailure { if (it !is OperationCanceledException) status.text = it.message ?: "分词暂不可用，请重试" }
                refreshSelection()
            }
        }) { parsing = false; status.text = "后台任务繁忙，请重新分词"; refreshSelection() }
    }
    private fun combined(): String? = blocks?.takeIf { !parsing && source == input.text.toString() }
        ?.let { SearchTextSelectionPolicy.combine(source, it, selected) }?.takeIf(String::isNotBlank)
    private fun refreshSelection() {
        rows.removeAllViews()
        val current = blocks.orEmpty()
        page = page.coerceIn(0, ((current.size - 1).coerceAtLeast(0)) / PAGE_SIZE)
        current.drop(page * PAGE_SIZE).take(PAGE_SIZE).forEachIndexed { offset, block ->
            val index = page * PAGE_SIZE + offset
            rows.addView(CheckBox(this).apply {
                val raw = source.substring(block.start, block.end)
                text = raw.replace("\r\n", " ↵ ").replace("\n", " ↵ ").replace("\r", " ↵ ")
                setTextColor(OmniPalette.current(this@SearchTextSelectionActivity).text)
                contentDescription = "词块 ${index + 1}：$raw"; tag = index; isChecked = index in selected
                isSaveEnabled = false; minHeight = dp(44)
                setOnCheckedChangeListener { _, checked ->
                    selected = if (checked) selected + index else selected - index
                    updateActions()
                }
            })
        }
        if (current.size > PAGE_SIZE) {
            val navigation = LinearLayout(this)
            navigation.addView(button("上一页") { page--; refreshSelection() }.apply { isEnabled = page > 0 }, LinearLayout.LayoutParams(0, -2, 1f))
            navigation.addView(label("${page + 1}/${(current.size + PAGE_SIZE - 1) / PAGE_SIZE}", 13f), LinearLayout.LayoutParams(0, -2, 1f))
            navigation.addView(button("下一页") { page++; refreshSelection() }.apply { isEnabled = (page + 1) * PAGE_SIZE < current.size }, LinearLayout.LayoutParams(0, -2, 1f))
            rows.addView(navigation)
        }
        updateActions()
    }
    private fun updateActions() {
        val text = combined()
        output.text = text ?: "尚未选择词块"
        copy.isEnabled = text != null && !parsing; search.isEnabled = copy.isEnabled
        merge.isEnabled = !parsing && blocks != null && selected.size >= 2
    }
    private fun button(text: String, action: () -> Unit) = Button(this).apply {
        this.text = text; OmniNativeUi.styleGlassButton(this@SearchTextSelectionActivity, this, OmniPalette.current(this@SearchTextSelectionActivity))
        setOnClickListener { action() }
    }
    private fun label(text: String, size: Float) = TextView(this).apply {
        this.text = text; textSize = size; setTextColor(OmniPalette.current(this@SearchTextSelectionActivity).text)
    }
    private fun dp(value: Int) = OmniNativeUi.dp(this, value)
}
