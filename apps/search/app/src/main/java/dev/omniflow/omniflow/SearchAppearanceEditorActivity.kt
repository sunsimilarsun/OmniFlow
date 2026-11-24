package dev.omniflow.omniflow

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.WindowInsets
import android.widget.*
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** Draft-only editor. Neither picking a photo nor changing preview writes a live override. */
class SearchAppearanceEditorActivity : Activity() {
    companion object {
        private const val PICK_IMAGE = 6142
        fun intent(context: Context, key: String, title: String, owner: String? = null,
                   fallback: String? = null): Intent =
            Intent(context, SearchAppearanceEditorActivity::class.java)
                .putExtra("target_key", key).putExtra("target_title", title)
                .putExtra("target_owner", owner).putExtra("fallback_icon", fallback)
    }
    private val ui = Handler(Looper.getMainLooper())
    private val loader = SearchLoadCoordinator("search-appearance-editor")
    private lateinit var body: LinearLayout
    private lateinit var status: TextView
    private lateinit var preview: CropPreview
    private lateinit var iconPreview: ImageView
    private lateinit var imageControls: LinearLayout
    private lateinit var textControls: LinearLayout
    private lateinit var saveButton: Button
    private var alias: EditText? = null
    private var pinned: CheckBox? = null
    private var hidden: CheckBox? = null
    private var hideShortcuts: CheckBox? = null
    private lateinit var textInput: EditText
    private lateinit var foreground: EditText
    private lateinit var backgroundColor: EditText
    private lateinit var shape: Spinner
    private lateinit var size: SeekBar
    private lateinit var zoom: SeekBar
    private lateinit var horizontal: SeekBar
    private lateinit var vertical: SeekBar
    private lateinit var binder: SearchButtonIconBinder
    private var key = ""
    private var title = ""
    private var owner: String? = null
    private var fallback: String? = null
    private var expected: String? = null
    private var expectedApp: SearchPersonalPolicy.AppChoice? = null
    private var expectedRule: NativeRouteStore.Rule? = null
    private var value: String? = null
    private var mode = "resource"
    private var input: ByteArray? = null
    private var inputFile: File? = null
    private var bitmap: Bitmap? = null
    private var loaded = false
    private var busy = false
    private var dirty = false
    private var filling = false
    private var restored: Bundle? = null
    private var dialog: AlertDialog? = null
    private var platformBack: Any? = null
    private val appTarget get() = key.startsWith("app:")
    private val shapes = arrayOf("none", "square", "round", "circle")

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        key = intent.getStringExtra("target_key").orEmpty()
        title = intent.getStringExtra("target_title").orEmpty().take(200)
        owner = intent.getStringExtra("target_owner")
        fallback = if (key in SearchButtonIconPolicy.targets) SearchButtonIconPolicy.defaultGlyph(key)
            else intent.getStringExtra("fallback_icon")
        if (key.isBlank() || key.length > 1600 || title.isBlank()) { finish(); return }
        restored = state
        binder = SearchButtonIconBinder(this)
        val palette = OmniPalette.current(this)
        body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
            setBackgroundColor(palette.screen)
        }
        body.addView(label(title, 21f))
        body.addView(label("应用偏好与图标", 14f))
        val scroll = ScrollView(this)
        val form = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(form)
        body.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        if (appTarget) {
            alias = input("别名（原名称仍可搜索）", 80).also(form::addView)
            pinned = check("置顶应用").also(form::addView)
            hidden = check("从搜索中隐藏应用").also(form::addView)
            hideShortcuts = check("同时隐藏此应用的搜索快捷入口").also(form::addView)
            hidden!!.setOnCheckedChangeListener { _, checked ->
                if (checked) pinned!!.isChecked = false else hideShortcuts!!.isChecked = false
                pinned!!.isEnabled = !checked && !busy
                hideShortcuts!!.isEnabled = checked && !busy
                if (!filling) dirty = true
            }
            form.addView(label("隐藏后仍可在应用偏好中恢复；不卸载应用或修改系统权限。", 12f))
        }
        iconPreview = ImageView(this).apply { contentDescription = "保存后的图标预览" }
        form.addView(iconPreview, LinearLayout.LayoutParams(dp(96), dp(96)).apply { gravity = android.view.Gravity.CENTER_HORIZONTAL })
        preview = CropPreview(this).apply { visibility = View.GONE; contentDescription = "图片裁剪预览" }
        form.addView(preview, LinearLayout.LayoutParams(dp(200), dp(200)).apply { gravity = android.view.Gravity.CENTER_HORIZONTAL })
        val choices = LinearLayout(this)
        choices.addView(button("选择图片") { pickImage() }, LinearLayout.LayoutParams(0,-2,1f))
        choices.addView(button("文字 / Emoji") { mode = "text"; dirty = true; updatePreview() }, LinearLayout.LayoutParams(0,-2,1f))
        form.addView(choices)
        val resources = LinearLayout(this)
        resources.addView(button("内置图标") { chooseGlyph() }, LinearLayout.LayoutParams(0,-2,1f))
        resources.addView(button("应用图标") { chooseAppIcon() }, LinearLayout.LayoutParams(0,-2,1f))
        form.addView(resources)
        form.addView(button("恢复默认图标") {
            mode = "resource"; value = null; dirty = true; updatePreview()
        })
        imageControls = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        zoom = slider(imageControls, "放大裁剪（1–4倍）", 300, 0)
        horizontal = slider(imageControls, "水平位置（左–右）", 100, 50)
        vertical = slider(imageControls, "垂直位置（上–下）", 100, 50)
        imageControls.addView(label("拖动滑杆调整方形裁剪，预览范围就是保存范围；透明部分会保留。", 12f))
        form.addView(imageControls)
        textControls = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        textInput = input("文字、数字或完整 Emoji", null).apply { setText("字") }.also(textControls::addView)
        foreground = input("文字颜色 #AARRGGBB", 9).apply { setText("#FFFFFFFF") }.also(textControls::addView)
        backgroundColor = input("背景颜色 #AARRGGBB（00为透明）", 9).apply { setText("#FF5267B8") }.also(textControls::addView)
        shape = Spinner(this).apply {
            adapter = ArrayAdapter(this@SearchAppearanceEditorActivity, android.R.layout.simple_spinner_dropdown_item,
                arrayOf("无背景", "方形", "圆角", "圆形"))
            setSelection(2)
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    if (!filling && loaded) { dirty = true; updatePreview() }
                }
                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        }.also(textControls::addView)
        size = slider(textControls, "文字大小（25%–90%）", 65, 43)
        form.addView(textControls)
        status = label("正在读取…", 12f); body.addView(status)
        val actions = LinearLayout(this)
        actions.addView(button("取消") { requestBack() }.apply { setOnClickListener { requestBack() } }, LinearLayout.LayoutParams(0,-2,1f))
        saveButton = button("保存") { save() }
        actions.addView(saveButton, LinearLayout.LayoutParams(0,-2,1f))
        body.addView(actions)
        setContentView(body)
        OmniNativeUi.applySystemBarContrast(window, palette.dark)
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            body.setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                val keyboard = insets.getInsets(WindowInsets.Type.ime())
                view.setPadding(dp(16) + bars.left, dp(12) + bars.top, dp(16) + bars.right,
                    dp(12) + maxOf(bars.bottom, keyboard.bottom))
                WindowInsets.CONSUMED
            }
        }
        if (Build.VERSION.SDK_INT >= 33) {
            val callback = android.window.OnBackInvokedCallback { requestBack() }
            platformBack = callback
            onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback)
        }
        load()
    }

    private fun readValue(): String? = when {
        key.startsWith("rule:") -> {
            val id = key.removePrefix("rule:")
            require(NativeRouteStore.loadAll(applicationContext).any { it.id == id }) { "来源已删除，请返回管理页" }
            OmniUiPreferences.read(applicationContext).sourceIcons[id]
        }
        key in SearchButtonIconPolicy.targets -> SearchButtonIconStore.read(applicationContext)[key]
        else -> SearchIconOverrides.read(applicationContext)[key]
    }
    private fun writeValue(before: String?, after: String?) {
        when {
            key.startsWith("rule:") -> synchronized(NativeRouteStore) {
                val id = key.removePrefix("rule:")
                require(expectedRule != null && NativeRouteStore.loadAll(applicationContext).any { it == expectedRule }) {
                    "来源已修改或删除，请重新进入编辑"
                }
                OmniUiPreferences.update(applicationContext) { prefs ->
                    require(prefs.sourceIcons[id] == before) { "图标已在另一页面更改，请重新进入编辑" }
                    prefs.copy(sourceIcons = prefs.sourceIcons.toMutableMap().apply {
                        if (after == null) remove(id) else put(id, after)
                    })
                }
            }
            key in SearchButtonIconPolicy.targets -> SearchButtonIconStore.update(applicationContext, key, before, after)
            else -> SearchIconOverrides.update(applicationContext, key, before, after)
        }
    }
    private fun load() {
        val state = restored
        loader.submit { current ->
            val result = runCatching {
                val icon = readValue()
                val choice = if (appTarget) SearchAppChoices.load(applicationContext)[key.removePrefix("app:")] else null
                val rule = if (key.startsWith("rule:")) NativeRouteStore.loadAll(applicationContext)
                    .firstOrNull { it.id == key.removePrefix("rule:") } else null
                val file = state?.getString("draft_file")?.takeIf { it.matches(Regex("search-icon-draft-[a-f0-9-]+")) }
                    ?.let { File(cacheDir, it) }?.takeIf { it.isFile && it.length() <= 8L * 1024 * 1024 }
                val bytes = file?.readBytes()
                val image = bytes?.let { SearchIconAssets.decodePreview(it) }
                arrayOf<Any?>(icon, choice, file, bytes, image, rule)
            }
            if (!current()) return@submit
            ui.post {
                if (isDestroyed || isFinishing) return@post
                result.onSuccess { data ->
                    filling = true
                    expected = if (state?.getBoolean("loaded") == true) state.getString("expected") else data[0] as String?
                    expectedApp = if (state?.getBoolean("loaded") == true)
                        state.getString("expected_app")?.let { SearchAppChoices.decode(JSONObject(it)) }
                        else data[1] as SearchPersonalPolicy.AppChoice?
                    expectedRule = if (state?.getBoolean("loaded") == true)
                        state.getString("expected_rule")?.let { NativeRouteStore.decode(it).single() }
                        else data[5] as NativeRouteStore.Rule?
                    expectedRule?.let { fallback = SearchIconTarget.fallback(it) }
                    value = if (state?.getBoolean("loaded") == true) state.getString("value") else expected
                    inputFile = data[2] as File?; input = data[3] as ByteArray?; bitmap = data[4] as Bitmap?
                    mode = state?.getString("mode") ?: if (value?.startsWith("text:") == true) "text" else "resource"
                    val textSpec = SearchIconTextSpec.parse(value.orEmpty())
                    textInput.setText(state?.getString("text") ?: textSpec?.text ?: "字")
                    foreground.setText(state?.getString("foreground") ?: textSpec?.foreground?.let(::colorText) ?: "#FFFFFFFF")
                    backgroundColor.setText(state?.getString("background") ?: textSpec?.background?.let(::colorText) ?: "#FF5267B8")
                    shape.setSelection(state?.getInt("shape") ?: shapes.indexOf(textSpec?.shape ?: "round").coerceAtLeast(0))
                    size.progress = state?.getInt("size") ?: ((textSpec?.scale ?: 68) - 25)
                    zoom.progress = state?.getInt("zoom") ?: 0
                    horizontal.progress = state?.getInt("horizontal") ?: 50
                    vertical.progress = state?.getInt("vertical") ?: 50
                    alias?.setText(state?.getString("alias") ?: expectedApp?.alias.orEmpty())
                    pinned?.isChecked = state?.getBoolean("pinned") ?: expectedApp?.pinned ?: false
                    hidden?.isChecked = state?.getBoolean("hidden") ?: expectedApp?.hidden ?: false
                    hideShortcuts?.isChecked = state?.getBoolean("hide_shortcuts") ?: expectedApp?.hideShortcuts ?: false
                    filling = false; loaded = true; dirty = state?.getBoolean("dirty") ?: false
                    restored = null; status.text = "修改保留在此页，点击保存后生效。"
                    updatePreview()
                }.onFailure { status.text = "读取失败，原设置未更改：${it.message}"; saveButton.isEnabled = false }
            }
        }
    }
    private fun parseColor(input: EditText, title: String): Int = runCatching {
        val text = input.text.toString().trim()
        require(text.matches(Regex("#[0-9a-fA-F]{6}([0-9a-fA-F]{2})?")))
        Color.parseColor(text)
    }.getOrElse { throw IllegalArgumentException("$title 请使用 #RRGGBB 或 #AARRGGBB") }
    private fun draftText(): String = SearchIconTextSpec(
        textInput.text.toString(), parseColor(foreground, "文字颜色"),
        parseColor(backgroundColor, "背景颜色"), shapes[shape.selectedItemPosition],
        size.progress + 25).encode()
    private fun crop(): SearchIconAssets.Crop {
        val image = bitmap ?: return SearchIconAssets.Crop()
        val side = minOf(image.width, image.height).toFloat() / (1f + zoom.progress / 100f)
        val x = (image.width - side) * horizontal.progress / 100f
        val y = (image.height - side) * vertical.progress / 100f
        return SearchIconAssets.Crop(x / image.width, y / image.height,
            (x + side) / image.width, (y + side) / image.height)
    }
    private fun updatePreview() {
        if (!loaded || filling) return
        imageControls.visibility = if (mode == "image") View.VISIBLE else View.GONE
        textControls.visibility = if (mode == "text") View.VISIBLE else View.GONE
        preview.visibility = if (mode == "image") View.VISIBLE else View.GONE
        iconPreview.visibility = if (mode == "image") View.GONE else View.VISIBLE
        pinned?.isEnabled = hidden?.isChecked != true && !busy
        hideShortcuts?.isEnabled = hidden?.isChecked == true && !busy
        val validated = runCatching {
            when (mode) {
                "text" -> draftText()
                "image" -> { require(input != null && bitmap != null) { "请重新选择图片" }; preview.display(bitmap!!, crop()); null }
                else -> value
            }
        }
        saveButton.isEnabled = loaded && !busy && validated.isSuccess
        validated.onSuccess { chosen ->
            if (mode != "image") {
                binder.cancel()
                val system = key.takeIf { it.startsWith("system:") }?.removePrefix("system:")
                if (system != null && '/' in system) {
                    val item = NativeLocalSearch.Item("shortcut", title, "系统入口", packageName = system.substringBefore('/'), shortcutId = system.substringAfter('/'))
                    binder.imageTarget(iconPreview, item, SearchUiPreferences(), chosen?.let { mapOf(key to it) }.orEmpty(), OmniPalette.current(this).text, 88)
                } else {
                    val defaultIcon = if (key in SearchButtonIconPolicy.targets) SearchButtonIconPolicy.defaultGlyph(key)
                        else fallback ?: owner?.takeIf(String::isNotBlank)?.let { "app:$it" } ?: "app"
                    binder.image(iconPreview, chosen, defaultIcon, OmniPalette.current(this).text, 88, owner)
                }
            }
            if (!busy) status.text = if (mode == "image") "当前方框为保存范围；原图文件删除后仍可显示。" else "点击保存后生效；取消保留原设置。"
        }.onFailure { status.text = it.message ?: "预览配置无效" }
    }
    private fun pickImage() {
        if (!loaded || busy) return
        runCatching {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).setType("image/*")
                .addCategory(Intent.CATEGORY_OPENABLE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), PICK_IMAGE)
        }.onFailure { status.text = "没有可用的图片/文件选择器：${it.message}" }
    }
    @Deprecated("Activity result bridge for framework-only Activity")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != PICK_IMAGE || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        busy = true; enableEditing(false); status.text = "正在读取图片…"
        loader.submit { current ->
            val result = runCatching {
                val bytes = SearchIconAssets.readInput(applicationContext, uri)
                val decoded = SearchIconAssets.decodePreview(bytes)
                val file = File(cacheDir, "search-icon-draft-" + UUID.randomUUID())
                file.outputStream().use { it.write(bytes) }
                Triple(bytes, decoded, file)
            }
            if (!current()) {
                result.getOrNull()?.third?.delete()
                return@submit
            }
            ui.post {
                if (isDestroyed || isFinishing) { result.getOrNull()?.third?.delete(); return@post }
                busy = false; enableEditing(true)
                result.onSuccess { (bytes, decoded, file) ->
                    inputFile?.delete(); inputFile = file; input = bytes; bitmap = decoded
                    mode = "image"; zoom.progress = 0; horizontal.progress = 50; vertical.progress = 50
                    dirty = true; updatePreview()
                }.onFailure { status.text = "图片读取失败，原设置未更改：${it.message}"; saveButton.isEnabled = true }
            }
        }
    }
    private fun chooseGlyph() {
        val glyphs = SearchUiPreferences.iconNames.sorted()
        dialog?.dismiss()
        dialog = AlertDialog.Builder(this).setTitle("选择内置图标")
            .setItems(glyphs.toTypedArray()) { _, i -> value = glyphs[i]; mode = "resource"; dirty = true; updatePreview() }
            .setNegativeButton("取消", null).show()
    }
    private fun chooseAppIcon() {
        status.text = "正在读取应用图标…"
        loader.submit { current ->
            val result = runCatching {
                val sources = NativeSearchIconResolver.listSources(applicationContext)
                (sources["apps"] as? List<*> ?: emptyList<Any>()) to (sources["appsTruncated"] == true)
            }
            if (!current()) return@submit
            ui.post {
                if (isDestroyed || isFinishing) return@post
                result.onSuccess { (entries, truncated) ->
                    val form = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12),0,dp(12),0) }
                    val filter = input("搜索应用名称或包名", 200)
                    val rows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                    form.addView(filter); form.addView(ScrollView(this).apply { addView(rows) }, LinearLayout.LayoutParams(-1,dp(300)))
                    fun paint() {
                        rows.removeAllViews()
                        val found = entries.mapNotNull { it as? Map<*, *> }.filter {
                            SearchProductPolicy.matches(filter.text.toString(), listOf(it["label"].toString(), it["packageName"].toString()))
                        }
                        rows.addView(label("${found.size} 项；显示前 40 项，可继续筛选" + if (truncated) "；应用图标目录已截断" else "", 12f))
                        found.take(40).forEach { entry ->
                            rows.addView(button(entry["label"].toString() + "\n" + entry["packageName"].toString()) {
                                value = entry["value"] as? String; mode = "resource"; dirty = true
                                dialog?.dismiss(); updatePreview()
                            })
                        }
                    }
                    filter.addTextChangedListener(watcher { paint() })
                    dialog?.dismiss()
                    dialog = AlertDialog.Builder(this).setTitle("选用应用图标").setView(form).setNegativeButton("取消", null).show()
                    paint()
                }.onFailure { status.text = "应用图标读取失败：${it.message}" }
            }
        }
    }
    private fun save() {
        if (!loaded || busy) return
        val preparedValue = runCatching { if (mode == "text") draftText() else value }
        if (preparedValue.isFailure) { status.text = preparedValue.exceptionOrNull()?.message; return }
        val choice = if (appTarget) SearchPersonalPolicy.AppChoice(key.removePrefix("app:"), title,
            alias?.text.toString().trim(), pinned?.isChecked == true, hidden?.isChecked == true,
            hideShortcuts?.isChecked == true) else null
        val bytes = input; val crop = crop(); val imageMode = mode == "image"; val icon = preparedValue.getOrNull()
        busy = true; enableEditing(false); status.text = "正在保存…"
        val job = SearchAsyncWorker.submit {
            val result = runCatching {
                choice?.let(SearchPersonalPolicy::validate)
                require(readValue() == expected) { "图标已在另一页面更改，请重新进入编辑" }
                if (choice != null) require(SearchAppChoices.load(applicationContext)[choice.packageName] == expectedApp) {
                    "应用偏好已在另一页面更改，请重新进入编辑"
                }
                fun apply(next: String?) {
                    // Restore only our own icon write if the independent app CAS loses a race.
                    writeValue(expected, next)
                    try {
                        if (choice != null && choice != expectedApp)
                            SearchAppChoices.update(applicationContext, expectedApp, choice)
                    } catch (failure: Throwable) {
                        runCatching { writeValue(next, expected) }.onFailure { failure.addSuppressed(it) }
                        throw failure
                    }
                }
                val prepared = if (imageMode) SearchIconAssets.prepare(requireNotNull(bytes) { "请重新选择图片" }, crop) else null
                synchronized(NativeRouteStore) { synchronized(SearchAppChoices) {
                    synchronized(OmniUiPreferences) { synchronized(SearchButtonIconStore) { synchronized(SearchIconOverrides) {
                        if (prepared != null) SearchIconAssets.commitAndReference(applicationContext, prepared) { apply(it) }
                        else apply(icon)
                    } } }
                } }
            }
            // Maintenance is independent of the successful transaction. Never roll back a saved icon
            // or report save failure merely because a separate authority could not be read for cleanup.
            val cleanup = if (result.isSuccess) runCatching { SearchIconAssets.cleanup(applicationContext) } else null
            ui.post {
                busy = false; enableEditing(true)
                if (isDestroyed || isFinishing) return@post
                result.onSuccess {
                    dirty = false; inputFile?.delete(); inputFile = null
                    val message = if (cleanup?.isFailure == true)
                        "已保存；图片清理暂未完成，可在图标管理中重试" else "已保存"
                    Toast.makeText(this, message, if (cleanup?.isFailure == true) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()
                    setResult(RESULT_OK); finish()
                }.onFailure {
                    status.text = "保存未完成，请核对后重试：${it.message}" +
                        if (it.suppressed.isNotEmpty()) "\n另一页面也更改了图标，请返回重新读取。" else ""
                    saveButton.isEnabled = true
                }
            }
        }
        if (job == null) { busy = false; enableEditing(true); updatePreview(); status.text = "操作繁忙，尚未保存" }
    }
    override fun onSaveInstanceState(out: Bundle) {
        if (!::textInput.isInitialized) { super.onSaveInstanceState(out); return }
        out.putBoolean("loaded", loaded); out.putBoolean("dirty", dirty)
        out.putString("expected", expected); out.putString("expected_app", expectedApp?.let { SearchAppChoices.encode(it).toString() })
        out.putString("expected_rule", expectedRule?.let { NativeRouteStore.encode(listOf(it)) })
        out.putString("value", value); out.putString("mode", mode); out.putString("draft_file", inputFile?.name)
        out.putString("text", textInput.text.toString()); out.putString("foreground", foreground.text.toString())
        out.putString("background", backgroundColor.text.toString()); out.putInt("shape", shape.selectedItemPosition)
        out.putInt("size", size.progress); out.putInt("zoom", zoom.progress)
        out.putInt("horizontal", horizontal.progress); out.putInt("vertical", vertical.progress)
        out.putString("alias", alias?.text?.toString()); out.putBoolean("pinned", pinned?.isChecked == true)
        out.putBoolean("hidden", hidden?.isChecked == true); out.putBoolean("hide_shortcuts", hideShortcuts?.isChecked == true)
        super.onSaveInstanceState(out)
    }
    @android.annotation.SuppressLint("GestureBackNavigation")
    @Deprecated("API 24–32 framework back bridge")
    override fun onBackPressed() { requestBack() }
    private fun requestBack() {
        if (busy) { status.text = "正在处理，请稍候"; return }
        if (!dirty) { finish(); return }
        dialog?.dismiss()
        dialog = AlertDialog.Builder(this).setTitle("放弃未保存修改？").setMessage("原图标和应用偏好保持不变。")
            .setPositiveButton("放弃修改") { _, _ -> dirty = false; finish() }.setNegativeButton("继续编辑", null).show()
    }
    override fun onDestroy() {
        loader.close(); if (::binder.isInitialized) binder.cancel(); dialog?.dismiss(); ui.removeCallbacksAndMessages(null)
        if (Build.VERSION.SDK_INT >= 33) (platformBack as? android.window.OnBackInvokedCallback)?.let { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it) }
        if (!isChangingConfigurations) inputFile?.delete()
        super.onDestroy()
    }
    private fun colorText(value: Int) = String.format("#%08X", value)
    private fun enableEditing(enabled: Boolean) {
        fun visit(view: View) {
            if (view is android.view.ViewGroup) for (i in 0 until view.childCount) visit(view.getChildAt(i))
            view.isEnabled = enabled
        }
        visit(body)
        if (enabled) {
            pinned?.isEnabled = hidden?.isChecked != true
            hideShortcuts?.isEnabled = hidden?.isChecked == true
        }
    }
    private fun slider(parent: LinearLayout, title: String, maximum: Int, initial: Int): SeekBar {
        parent.addView(label(title, 12f))
        return SeekBar(this).apply {
            max = maximum; progress = initial; contentDescription = title
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser && !filling) { dirty = true; updatePreview() }
                }
                override fun onStartTrackingTouch(bar: SeekBar?) {}
                override fun onStopTrackingTouch(bar: SeekBar?) {}
            })
        }.also(parent::addView)
    }
    private fun input(hint: String, limit: Int?): EditText = EditText(this).apply {
        this.hint = hint; setSingleLine(true)
        if (limit != null) filters = arrayOf(android.text.InputFilter.LengthFilter(limit))
        OmniNativeUi.styleGlassInput(this@SearchAppearanceEditorActivity, this, OmniPalette.current(this@SearchAppearanceEditorActivity))
        addTextChangedListener(watcher { if (!filling && loaded) { dirty = true; updatePreview() } })
    }
    private fun check(text: String) = CheckBox(this).apply {
        this.text = text; setTextColor(OmniPalette.current(this@SearchAppearanceEditorActivity).text)
        setOnCheckedChangeListener { _, _ -> if (!filling) dirty = true }
    }
    private fun label(text: String, size: Float) = TextView(this).apply {
        this.text = text; textSize = size; setTextColor(OmniPalette.current(this@SearchAppearanceEditorActivity).text)
        setPadding(0,dp(4),0,dp(4))
    }
    private fun button(text: String, action: () -> Unit) = Button(this).apply {
        this.text = text; textSize = 13f; minHeight = dp(48)
        OmniNativeUi.styleGlassButton(this@SearchAppearanceEditorActivity, this, OmniPalette.current(this@SearchAppearanceEditorActivity))
        setOnClickListener { if (!busy && loaded) action() }
    }
    private fun watcher(action: () -> Unit) = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { action() }
        override fun afterTextChanged(s: Editable?) {}
    }
    private fun dp(n: Int) = OmniNativeUi.dp(this,n)

    private class CropPreview(context: Context) : View(context) {
        private var image: Bitmap? = null
        private var region = SearchIconAssets.Crop()
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        fun display(bitmap: Bitmap, crop: SearchIconAssets.Crop) { image = bitmap; region = crop; invalidate() }
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            canvas.drawColor(Color.LTGRAY)
            val b = image ?: return
            val src = android.graphics.Rect((region.left*b.width).toInt(), (region.top*b.height).toInt(),
                (region.right*b.width).toInt(), (region.bottom*b.height).toInt())
            canvas.drawBitmap(b, src, RectF(0f,0f,width.toFloat(),height.toFloat()), paint)
        }
    }
}

