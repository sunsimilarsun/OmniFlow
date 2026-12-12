package dev.omniflow.ai

import android.app.Activity
import android.app.AlertDialog
import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.window.OnBackInvokedDispatcher
import java.io.IOException
import java.util.concurrent.Executors

class PromptApplication : Application() {
    internal val io = Executors.newSingleThreadExecutor { r -> Thread(r, "OfflinePromptStore") }
    internal val database by lazy { PromptStore(this) }
    override fun onTerminate() {
        io.shutdown()
        database.close()
        super.onTerminate()
    }
}

internal enum class Screen { LIBRARY, TEMPLATE, TEMPLATE_EDIT, DRAFT, PREVIEW, HISTORY }
internal class TemplateEdit(val original: Document, var value: Document = original)
internal class DraftEdit(
    var value: Document,
    val writer: DraftStream = DraftStream(value),
    var dirty: Boolean = false,
    var bodyOpen: Boolean = value.pattern.isBlank() || value.originId.isBlank(),
) {
    var savedDescription = if (value.revision == 0L) "编辑后自动保存到本机" else "已保存到本机"
}

/** Only data objects are retained, never an Activity or a View. */
private data class Rotation(
    val screen: Screen, val template: TemplateEdit?, val draft: DraftEdit?, val doc: Document?,
    val scroll: Int, val search: String,
)

class MainActivity : Activity() {
    internal lateinit var ui: Widgets
    internal lateinit var content: LinearLayout
    internal lateinit var header: LinearLayout
    internal lateinit var footer: LinearLayout
    internal lateinit var scroller: ScrollView
    private lateinit var alert: TextView
    private lateinit var veil: View
    private val main = Handler(Looper.getMainLooper())
    private val app get() = application as PromptApplication
    private var busy = false
    private var pendingExport: ExportSpec? = null
    private var restoreY: Int? = null
    private var currentDialog: AlertDialog? = null
    private var autosave: Runnable? = null
    internal var currentTab = Kind.TEMPLATE
    internal var search = ""
    internal var limit = 24
    internal var page = Screen.LIBRARY
    internal var current: Document? = null
    internal var draftEdit: DraftEdit? = null
    internal var templateEdit: TemplateEdit? = null
    internal var saving: TextView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = Widgets(this)
        installChrome()
        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) {
                goBack()
            }
        }
        if (savedInstanceState == null) {
            library()
            return
        }
        currentTab = Kind.valueOf(savedInstanceState.getString("tab") ?: Kind.TEMPLATE.name)
        limit = savedInstanceState.getInt("limit", 24)
        savedInstanceState.getString("export_id")?.let { id ->
            pendingExport = ExportSpec(
                id, savedInstanceState.getLong("export_rev"),
                Format.valueOf(requireNotNull(savedInstanceState.getString("export_kind"))),
                savedInstanceState.getString("export_hash").orEmpty(),
            )
        }
        val old = lastNonConfigurationInstance as? Rotation
        search = old?.search.orEmpty()
        val target = old?.screen ?: Screen.valueOf(savedInstanceState.getString("screen") ?: Screen.LIBRARY.name)
        restoreY = old?.scroll ?: savedInstanceState.getInt("scroll")
        when {
            old?.draft != null && target == Screen.DRAFT -> showDraft(old.draft)
            old?.template != null && target == Screen.TEMPLATE_EDIT -> showTemplateEdit(old.template)
            target == Screen.LIBRARY -> library()
            else -> {
                val id = savedInstanceState.getString("doc").orEmpty()
                if (id.isEmpty()) library() else request(
                    task = { it.get(id) },
                    success = { doc ->
                        when (target) {
                            Screen.PREVIEW -> showPreview(doc)
                            Screen.TEMPLATE_EDIT -> showTemplateEdit(TemplateEdit(doc))
                            else -> open(doc)
                        }
                    },
                    failure = { library(message = "已返回列表。未完成的操作没有自动执行。") },
                )
            }
        }
    }

    override fun onRetainNonConfigurationInstance(): Any =
        Rotation(page, templateEdit, draftEdit, current, scroller.scrollY, search)

    override fun onSaveInstanceState(state: Bundle) {
        super.onSaveInstanceState(state)
        // Never put typed content, exported URIs or expanded text into Android saved-state IPC.
        state.putString("screen", page.name)
        state.putString("doc", draftEdit?.value?.id ?: templateEdit?.original?.id ?: current?.id)
        state.putString("tab", currentTab.name)
        state.putInt("limit", limit)
        state.putInt("scroll", scroller.scrollY)
        pendingExport?.let {
            state.putString("export_id", it.id)
            state.putString("export_kind", it.format.name)
            state.putLong("export_rev", it.revision)
            state.putString("export_hash", it.digest)
        }
    }

    override fun onPause() {
        draftEdit?.let { if (it.dirty) schedule(it, now = true) }
        super.onPause()
    }

    override fun onDestroy() {
        currentDialog?.dismiss()
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    // API 33+ uses onBackInvokedDispatcher above. Android 7–12L still needs this callback.
    @android.annotation.SuppressLint("GestureBackNavigation")
    @Deprecated("Legacy API 24–32 back dispatch")
    override fun onBackPressed() = goBack()

    internal fun goBack() {
        if (busy) return
        when (page) {
            Screen.LIBRARY -> if (search.isNotEmpty()) library(currentTab, "") else finish()
            Screen.TEMPLATE_EDIT -> {
                val editor = templateEdit ?: return
                val leave = {
                    if (editor.original.revision == 0L) library() else showTemplate(editor.original)
                }
                if (editor.value == editor.original) leave()
                else ask("放弃未保存的修改？", "原模板不会被更改。", "放弃修改", leave)
            }
            Screen.DRAFT -> {
                val editor = draftEdit ?: return
                if (editor.dirty) saveDraft(editor) { library() } else library()
            }
            Screen.PREVIEW -> current?.let { showDraft(DraftEdit(it)) }
            Screen.TEMPLATE, Screen.HISTORY -> library()
        }
    }

    private fun installChrome() = with(ui) {
        val host = FrameLayout(this@MainActivity)
        val root = column().apply {
            setBackgroundColor(Color.WHITE)
            isFocusableInTouchMode = true
            if (Build.VERSION.SDK_INT >= 26) importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        }
        host.addView(root, FrameLayout.LayoutParams(-1, -1))
        header = put(root, row()).apply {
            setPaddingRelative(dp(gutter), dp(8), dp(gutter), dp(8))
            setBackgroundColor(Color.WHITE)
        }
        put(root, View(this@MainActivity).apply { setBackgroundColor(Palette.edge) }, height = 1)
        scroller = put(root, ScrollView(this@MainActivity).apply {
            isFillViewport = true
            setBackgroundColor(Palette.paper)
        }, weight = 1f)
        content = column().apply {
            setPaddingRelative(dp(gutter), dp(19), dp(gutter), dp(26))
        }
        scroller.addView(content, FrameLayout.LayoutParams(-1, -2))
        alert = put(root, label("", 14)).apply {
            tag = "notice"
            visibility = View.GONE
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            padded(this, gutter, 9)
        }
        put(root, View(this@MainActivity).apply { setBackgroundColor(Palette.edge) }, height = 1)
        footer = put(root, row()).apply {
            tag = "footer"
            setPaddingRelative(dp(gutter), dp(10), dp(gutter), dp(10))
            setBackgroundColor(Color.WHITE)
        }
        veil = View(this@MainActivity).apply {
            isClickable = true
            visibility = View.GONE
            setBackgroundColor(0x12ffffff)
        }
        host.addView(veil, FrameLayout.LayoutParams(-1, -1))
        // PhoneWindow exposes an insets controller only after installing its decor.
        setContentView(host)
        if (Build.VERSION.SDK_INT >= 30) {
            // Target 36 is already edge-to-edge on 35+. Older devices still need the opt-in.
            if (Build.VERSION.SDK_INT < 35) {
                @Suppress("DEPRECATION")
                window.setDecorFitsSystemWindows(false)
            }
            window.insetsController?.setSystemBarsAppearance(
                WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                    WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
                WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                    WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
            )
            root.setOnApplyWindowInsetsListener { v, insets ->
                val pad = insets.getInsets(
                    WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime(),
                )
                v.setPadding(pad.left, pad.top, pad.right, pad.bottom)
                insets
            }
        }
    }

    internal fun start(screen: Screen, doc: Document? = null) = with(ui) {
        cancelAutosave()
        hideKeyboard()
        page = screen
        current = doc
        draftEdit = null
        templateEdit = null
        saving = null
        header.removeAllViews()
        content.removeAllViews()
        footer.removeAllViews()
        alert.visibility = View.GONE
        if (screen == Screen.LIBRARY) {
            put(header, ImageView(this@MainActivity).apply {
                setImageResource(R.mipmap.ic_launcher)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, width = 36, height = 36)
            put(header, label(getString(R.string.app_name), if (compact) 17 else 20, Palette.ink, true), space = 9, weight = 1f)
        } else {
            put(header, button("back", "‹ 返回", Tone.QUIET, ::goBack))
            spacer(header)
        }
        put(header, button("privacy", "离线工具", Tone.SOFT, ::privacy))
        val y = restoreY ?: 0
        restoreY = null
        scroller.scrollTo(0, 0)
        if (y > 0) scroller.post { scroller.scrollTo(0, y) }
        Unit
    }

    internal fun notifyUser(note: String, isError: Boolean = false) {
        alert.text = note
        alert.setTextColor(if (isError) Palette.warning else Palette.forest)
        alert.setBackgroundColor(if (isError) Palette.redPaper else Palette.sage)
        alert.visibility = View.VISIBLE
    }
    internal fun clearNotice() { alert.visibility = View.GONE }

    internal fun hideKeyboard() {
        val token = currentFocus?.windowToken ?: return
        getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(token, 0)
    }

    internal fun present(dialog: AlertDialog) {
        currentDialog?.dismiss()
        currentDialog = dialog
        dialog.show()
    }

    internal fun ask(title: String, message: String, yes: String, action: () -> Unit) {
        present(AlertDialog.Builder(this).setTitle(title).setMessage(message)
            .setNegativeButton("取消", null).setPositiveButton(yes) { _, _ -> action() }.create())
    }
    private fun privacy() {
        present(AlertDialog.Builder(this).setTitle("本机离线工具").setMessage(
            "AI 是应用名称。这里只把变量填入提示词，不调用模型，也不执行提示词里的指令。\n\n" +
                "模板、草稿和历史保存在本应用的私有数据库。请勿输入密码或密钥。\n\n" +
                "只有手动导出并选择保存位置后才写出文件。导出的明文副本需在保存位置单独管理。",
        ).setPositiveButton("知道了", null).create())
    }

    private fun errorText(e: Exception) = when (e) {
        is Problem -> e.messageForUser
        is IOException, is SecurityException -> "文件操作未完成，原内容仍保留。"
        else -> "无法读写本机记录。请检查可用空间后重试，未自动清空数据。"
    }

    /** All private database and provider I/O is serialized off the UI thread. */
    private fun <T> enqueue(task: (PromptStore) -> T, finish: (Result<T>) -> Unit) {
        val owner = app
        owner.io.execute {
            val answer = try { Result.success(task(owner.database)) }
            catch (error: Exception) { Result.failure(error) }
            main.post { if (!isDestroyed && !isFinishing) finish(answer) }
        }
    }

    internal fun <T> request(
        task: (PromptStore) -> T,
        failure: (String) -> Unit = { notifyUser(it, true) },
        success: (T) -> Unit,
    ) {
        if (busy) return
        busy = true
        veil.visibility = View.VISIBLE
        enqueue(task) { answer ->
            busy = false
            veil.visibility = View.GONE
            answer.fold(
                onSuccess = { success(it) },
                onFailure = { failure(errorText(it as Exception)) },
            )
        }
    }


    internal fun rememberScroll(y: Int) { restoreY = y }

    internal fun scheduleRestored(editor: DraftEdit) { schedule(editor) }

    internal fun deleteDraft(editor: DraftEdit) {
        ask("确认删除这份草稿？", "将删除正文和变量，包括本次未保存的改动。独立保存的历史快照不受影响。", "删除草稿") {
            cancelAutosave()
            request({
                val doc = editor.writer.head
                if (doc.revision > 0L) it.remove(doc)
            }) {
                editor.dirty = false
                library(Kind.DRAFT, "", message = "草稿已删除。")
            }
        }
    }

    private fun cancelAutosave() {
        autosave?.let(main::removeCallbacks)
        autosave = null
    }

    internal fun edited(editor: DraftEdit, value: Document) {
        if (value == editor.value) return
        editor.value = value
        editor.dirty = true
        editor.savedDescription = "等待保存…"
        saving?.text = editor.savedDescription
        clearNotice()
        schedule(editor)
    }

    private fun schedule(editor: DraftEdit, now: Boolean = false) {
        cancelAutosave()
        val save = Runnable {
            if (!editor.dirty) return@Runnable
            val snapshot = editor.value
            enqueue({ editor.writer.save(it, snapshot) }) { result ->
                if (editor.value != snapshot || editor !== draftEdit) return@enqueue
                result.fold(
                    onSuccess = {
                        editor.value = it
                        editor.dirty = false
                        editor.savedDescription = "已自动保存到本机"
                        saving?.text = editor.savedDescription
                    },
                    onFailure = {
                        editor.savedDescription = "自动保存未完成"
                        saving?.text = editor.savedDescription
                        notifyUser(errorText(it as Exception), true)
                    },
                )
            }
        }
        autosave = save
        if (now) save.run() else main.postDelayed(save, 520)
    }

    internal fun saveDraft(editor: DraftEdit, ok: (Document) -> Unit) {
        cancelAutosave()
        val snapshot = editor.value
        request(task = { editor.writer.save(it, snapshot) }) { doc ->
            if (draftEdit !== editor) return@request
            if (editor.value != snapshot && editor.value != doc) {
                notifyUser("内容已改变，请核对后再继续。", true)
                schedule(editor)
                return@request
            }
            editor.value = doc
            editor.dirty = false
            editor.savedDescription = "已保存到本机"
            saving?.text = editor.savedDescription
            ok(doc)
        }
    }

    internal fun export(doc: Document, format: Format) {
        if (pendingExport != null || busy) return
        try {
            val spec = ExportSpec.prepare(doc, format)
            pendingExport = spec
            @Suppress("DEPRECATION")
            startActivityForResult(spec.picker(), EXPORT_REQUEST)
        } catch (_: ActivityNotFoundException) {
            pendingExport = null
            notifyUser("此设备没有可用的文件选择器，未写入文件。", true)
        } catch (e: Exception) {
            pendingExport = null
            notifyUser(errorText(e), true)
        }
    }

    @Deprecated("Platform document picker result for API 24 and later")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != EXPORT_REQUEST) return
        val spec = pendingExport ?: return
        pendingExport = null
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) {
            afterLoad { notifyUser("已取消导出，未写入内容。") }
            return
        }
        val resolver = applicationContext.contentResolver
        afterLoad {
            request(
                task = { spec.write(resolver, uri, it.get(spec.id)) },
                failure = {
                    notifyUser("导出未完成。请核对目标文件，原内容仍在本机。", true)
                },
            ) { notifyUser("导出完成，已写入所选位置。") }
        }
    }

    /** The picker can return while a recreated Activity is loading its selected document. */
    private fun afterLoad(action: () -> Unit) {
        if (isFinishing || isDestroyed) return
        if (busy) main.postDelayed({ afterLoad(action) }, 40) else action()
    }

    companion object {
        internal const val EXPORT_REQUEST = 7021
    }
}
