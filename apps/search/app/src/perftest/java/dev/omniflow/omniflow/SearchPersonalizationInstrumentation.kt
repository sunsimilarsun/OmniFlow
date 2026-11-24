package dev.omniflow.omniflow

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Local device contract only. R8-safe public Activity intents and visible controls, no reflection,
 * external actions, grants, package clears or writes to the user's regular Search installation. */
class SearchPersonalizationInstrumentation : Instrumentation() {
    companion object {
        private const val PACKAGE = "dev.omniflow.search.perftest"
        private const val BUTTON = "button:clear"
        private const val APP_KEY = "app:$PACKAGE"
        private const val TEXT = "搜A👩‍💻"
    }
    private data class State(val preferences: SearchUiPreferences, val display: SearchDisplayOptions,
        val buttons: Map<String, String>, val overrides: Map<String, String>,
        val apps: Map<String, SearchPersonalPolicy.AppChoice>)
    private var activity: Activity? = null
    private var bootstrap: Activity? = null
    private var stage = "initializing"
    private class RunnerStartupFailure(message: String, cause: Throwable? = null) : IllegalStateException(message, cause)
    private var original: State? = null
    private var sourceFile: File? = null
    private val ownPreferences = mutableSetOf<SearchUiPreferences>()
    private val ownDisplay = mutableSetOf<SearchDisplayOptions>()
    private val ownButtons = mutableSetOf<Map<String, String>>()
    private val ownOverrides = mutableSetOf<Map<String, String>>()
    private val createdAssets = mutableSetOf<String>()
    private val cases = JSONArray()
    private var runnerArguments = Bundle()

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments); runnerArguments = arguments?.let(::Bundle) ?: Bundle(); start()
    }
    override fun onStart() {
        when (runnerArguments.getString("action") ?: "personalization") {
            "actions-smoke" -> { SearchActionsSmoke(this, runnerArguments).run(); return }
            "personalization" -> Unit
            else -> { finish(Activity.RESULT_CANCELED, Bundle().apply {
                putString("personalization_status", "unknown_action")
            }); return }
        }
        val report = JSONObject().put("schema_version", 1).put("package", targetContext.packageName)
            .put("sdk", Build.VERSION.SDK_INT).put("model", Build.MODEL).put("cases", cases)
            .put("boundary", "Only the isolated perftest package. Real editor text input/save, real Android stores/AtomicFile/PNG rendering; no SAF picker, external app launch, OS permission grant, system pin, daily-app access or performance timing.")
        val allowed = targetContext.packageName == PACKAGE
        try {
            require(allowed) { "Refusing to modify a non-perftest package" }
            check(Looper.myLooper() != Looper.getMainLooper())
            step("runner_public_main_foreground_bootstrap") {
                progress("waiting_for_public_main_host_may_am_start")
                bootstrap = startBounded(Intent(targetContext, SearchMainActivity::class.java)
                    .setAction(Intent.ACTION_MAIN).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), "public Main")
                onMain { requireNotNull(bootstrap).window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
                awaitBootstrapFocus()
                progress("public_main_focused")
            }
            val before = State(OmniUiPreferences.read(targetContext), SearchDisplayOptions.read(targetContext),
                SearchButtonIconStore.read(targetContext), SearchIconOverrides.read(targetContext), SearchAppChoices.load(targetContext))
            original = before
            ownPreferences += before.preferences; ownDisplay += before.display
            ownButtons += before.buttons; ownOverrides += before.overrides
            val textValue = SearchIconTextSpec(TEXT, Color.WHITE, Color.TRANSPARENT, "none", 68).encode()
            val textButtons = before.buttons + (BUTTON to textValue)
            step("real_editor_unicode_text_save") {
                editor()
                await("editor load") { onMain { editorReady() } }
                onMain {
                    check(requireNotNull(button("文字 / Emoji")).performClick())
                    edit("文字、数字或完整 Emoji").setText(TEXT)
                    edit("文字颜色 #AARRGGBB").setText("#FFFFFFFF")
                    edit("背景颜色 #AARRGGBB（00为透明）").setText("#00000000")
                    allViews(requireNotNull(activity).window.decorView).filterIsInstance<Spinner>().single().setSelection(0)
                    allViews(requireNotNull(activity).window.decorView).filterIsInstance<SeekBar>().last().progress = 43
                }
                ownButtons += textButtons // Also clean up if a committed save loses its UI callback.
                onMain { check(requireNotNull(button("保存")).performClick()) }
                await("editor save") { onMain { activity?.isFinishing == true || activity?.isDestroyed == true } }
                check(SearchButtonIconStore.read(targetContext) == textButtons) { "Editor did not persist exact text/style" }
                check(SearchIconTextSpec.parse(textValue)?.text == TEXT)
                check(SearchAppChoices.load(targetContext) == before.apps) { "Control editor changed app preferences" }
                val rendered = requireNotNull(NativeSearchIconResolver.loadPng(targetContext, textValue, null, null, 96, Color.WHITE))
                inspectImage(rendered) { check(visiblePixels(it) > 0) { "Text renderer produced an empty icon" } }
            }

            val prepared = step("transparent_png_prepare_commit_and_source_independence") {
                val source = Bitmap.createBitmap(384, 256, Bitmap.Config.ARGB_8888)
                val png = try {
                    Canvas(source).drawRect(96f, 48f, 288f, 208f, Paint().apply {
                        color = UUID.randomUUID().hashCode() or (0xff shl 24)
                    })
                    ByteArrayOutputStream().use { output -> check(source.compress(Bitmap.CompressFormat.PNG, 100, output)); output.toByteArray() }
                } finally { source.recycle() }
                val file = File(targetContext.cacheDir, "personalization-probe-${UUID.randomUUID()}.png").also { sourceFile = it }
                file.writeBytes(png)
                val value = SearchIconAssets.prepare(file.readBytes(), SearchIconAssets.Crop(1f / 6f, 0f, 5f / 6f, 1f))
                val id = value.value.removePrefix("asset:")
                if (id !in assetInventory()) createdAssets += id
                SearchIconAssets.commit(targetContext, value)
                check(file.delete() && !file.exists()) { "Runner's original image could not be removed" }
                sourceFile = null
                val stored = SearchIconAssets.export(targetContext, listOf(value.value)).getValue(id)
                check(stored.contentEquals(value.png))
                inspectImage(stored) {
                    check(it.width == 256 && it.height == 256)
                    check(Color.alpha(it.getPixel(0, 0)) == 0 && Color.alpha(it.getPixel(128, 128)) == 255) {
                        "Normalized image lost transparent edges or opaque center"
                    }
                }
                val rendered = requireNotNull(NativeSearchIconResolver.loadPng(targetContext, value.value, null, null, 96, Color.WHITE))
                inspectImage(rendered) { check(Color.alpha(it.getPixel(0, 0)) == 0 && visiblePixels(it) > 0) }
                value
            }
            val source = NativeRouteStore.loadAll(targetContext).firstOrNull {
                it.enabled && SearchSourcePolicy.acceptsQuery(it.actionType, it.entryType)
            } ?: error("Perftest fixture has no usable search source")
            val modifiedPreferences = before.preferences.copy(theme = OmniThemeMode.DARK, defaultRuleId = source.id,
                sourceIcons = before.preferences.sourceIcons + (source.id to prepared.value))
            val modifiedDisplay = before.display.copy(keyboard = false, material = "highcontrast", textScale = 1.15f, reduceMotion = true)
            val modifiedButtons = textButtons + ("category:app" to prepared.value)
            val modifiedOverrides = before.overrides + (APP_KEY to prepared.value)
            step("all_three_icon_authorities_and_display_persist") {
                setPreferences(modifiedPreferences); setDisplay(modifiedDisplay)
                setButtons(modifiedButtons); setOverrides(modifiedOverrides)
            }
            val backup = step("complete_backup_asset_text_roundtrip") {
                val bundle = SearchBackupStore.decode(SearchBackupStore.export(targetContext, SearchBackupStore.titles.keys))
                check(bundle.sections.keys == SearchBackupStore.titles.keys)
                val id = prepared.value.removePrefix("asset:")
                check(bundle.assets.getValue(id).contentEquals(prepared.png))
                check(SearchButtonIconStore.decode(bundle.sections.getValue("buttonIcons"))[BUTTON] == textValue)
                check(SearchBackupStore.decode(SearchBackupStore.encode(bundle)).sections == bundle.sections)
                report.put("backup_sections", JSONArray(bundle.sections.keys.toList())).put("backup_assets", bundle.assets.size)
                bundle
            }
            step("stale_backup_preview_rejects_without_overwriting_newer_edit") {
                val preview = SearchBackupStore.preview(targetContext, backup, "iconOverrides", SearchImportPolicy.Mode.REPLACE_CONFLICTS)
                val newer = modifiedOverrides + (APP_KEY to "search")
                setOverrides(newer)
                check(runCatching { SearchBackupStore.apply(targetContext, preview) }.isFailure) { "Stale preview unexpectedly committed" }
                check(SearchIconOverrides.read(targetContext) == newer)
                setOverrides(modifiedOverrides)
            }
            step("missing_asset_backup_rejected_before_changes") {
                val broken = JSONObject(SearchBackupStore.encode(backup))
                broken.getJSONObject("assets").remove(prepared.value.removePrefix("asset:"))
                check(runCatching { SearchBackupStore.decode(broken.toString()) }.isFailure)
                check(SearchButtonIconStore.read(targetContext) == modifiedButtons)
                check(SearchIconOverrides.read(targetContext) == modifiedOverrides)
            }
            step("clear_runner_references_then_restore_asset_and_configuration") {
                setPreferences(before.preferences); setDisplay(before.display)
                setButtons(before.buttons); setOverrides(before.overrides)
                cleanupOwnAssets()
                if (prepared.value.removePrefix("asset:") in createdAssets) {
                    check(runCatching { SearchIconAssets.export(targetContext, listOf(prepared.value)) }.isFailure) {
                        "Runner asset should be absent before real restoration"
                    }
                }
                // Expected-state snapshots are rebuilt for every explicitly tested partition.
                ownPreferences += modifiedPreferences; ownDisplay += modifiedDisplay
                ownButtons += modifiedButtons; ownOverrides += modifiedOverrides
                for (section in listOf("appearance", "display", "buttonIcons", "iconOverrides")) {
                    SearchBackupStore.apply(targetContext, SearchBackupStore.preview(targetContext, backup, section,
                        SearchImportPolicy.Mode.REPLACE_CONFLICTS))
                }
                check(OmniUiPreferences.read(targetContext) == modifiedPreferences)
                check(SearchDisplayOptions.read(targetContext) == modifiedDisplay)
                check(SearchButtonIconStore.read(targetContext) == modifiedButtons)
                check(SearchIconOverrides.read(targetContext) == modifiedOverrides)
                check(SearchIconAssets.export(targetContext, listOf(prepared.value)).getValue(prepared.value.removePrefix("asset:")).contentEquals(prepared.png))
                check(SearchAppChoices.load(targetContext) == before.apps)
            }
            step("missing_asset_renderer_keeps_visible_builtin_fallback") {
                editor()
                await("editor second load") { onMain { editorReady() } }
                val missing = "asset:" + "0".repeat(64)
                require(missing.removePrefix("asset:") !in assetInventory())
                val resolved = CountDownLatch(1)
                var missingResult: Bitmap? = null
                check(NativeSearchIconResolver.load(targetContext, missing, null, null, 64, Color.WHITE) {
                    missingResult = it; resolved.countDown()
                } != null)
                check(resolved.await(10, TimeUnit.SECONDS) && missingResult == null) { "Missing asset did not report unavailable" }
                lateinit var view: ImageView
                lateinit var binder: SearchButtonIconBinder
                onMain {
                    val host = requireNotNull(activity)
                    view = ImageView(host)
                    host.findViewById<ViewGroup>(android.R.id.content).addView(view, ViewGroup.LayoutParams(96, 96))
                    binder = SearchButtonIconBinder(host)
                    binder.image(view, missing, "search", Color.WHITE, 32)
                }
                onMain { Unit } // Bounded UI queue barrier; no unbounded instrumentation idle wait.
                onMain {
                    check(view.isAttachedToWindow && view.drawable is OmniGlyph) { "Fallback icon was not attached" }
                    val bitmap = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
                    try {
                        view.drawable.setBounds(0, 0, 96, 96); view.drawable.draw(Canvas(bitmap))
                        check(visiblePixels(bitmap) > 0) { "Fallback icon is blank" }
                    } finally { bitmap.recycle(); binder.cancel(); (view.parent as ViewGroup).removeView(view) }
                }
            }
            report.put("status", "ok")
        } catch (failure: Throwable) {
            report.put("status", "failed").put("error", failure.toString().take(3000))
                .put("failed_stage", stage)
                .put("failure_class", if (failure is RunnerStartupFailure) "runner_startup_or_foreground_gate" else "functional_assertion_or_io")
        } finally {
            if (allowed) {
                val errors = JSONArray()
                runCatching { onMain { activity?.finish(); bootstrap?.finish() } }
                    .onFailure { errors.put("Activity close: $it") }
                runCatching { restoreOriginal() }.onFailure { errors.put("Restore: $it") }
                runCatching { cleanupOwnAssets() }.onFailure { errors.put("Assets: $it") }
                runCatching { sourceFile?.let { check(!it.exists() || it.delete()) } }.onFailure { errors.put("Source file: $it") }
                report.put("cleanup", JSONObject().put("status", if (errors.length() == 0) "ok" else "unconfirmed")
                    .put("errors", errors).put("app_preferences_modified", false))
                if (errors.length() > 0) report.put("status", "cleanup_unconfirmed")
            }
        }
        var path: String? = null
        if (allowed) runCatching {
            val file = File(requireNotNull(targetContext.getExternalFilesDir(null)), "search-personalization-latest.json")
            file.writeText(report.toString(2) + "\n", Charsets.UTF_8); path = file.absolutePath
        }.onFailure { report.put("status", "report_write_failed").put("report_error", it.toString()) }
        finish(if (report.optString("status") == "ok") Activity.RESULT_OK else Activity.RESULT_CANCELED,
            Bundle().apply {
                putString("report_path", path); putString("personalization_status", report.optString("status"))
                putString("personalization_report", report.toString())
            })
    }

    private fun editor() {
        onMain { activity?.takeUnless { it.isFinishing || it.isDestroyed }?.finish() }
        // The private editor must be requested while this process has a focused public Activity.
        // Keep Main alive across the separate management task; finishing it first triggers MIUI's
        // background-Activity gate even though the test package itself is correctly isolated.
        awaitBootstrapFocus()
        progress("starting_private_editor_from_foreground")
        activity = startBounded(SearchAppearanceEditorActivity.intent(targetContext, BUTTON,
            "本地验收：清空按钮", fallback = "search").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), "private Editor")
        onMain { requireNotNull(activity).window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
        try {
            await("editor foreground focus") { onMain { activity?.let {
                !it.isFinishing && !it.isDestroyed && it.hasWindowFocus() && it.window.decorView.isShown
            } == true } }
        } catch (failure: Throwable) { throw RunnerStartupFailure("Editor foreground/focus gate did not open", failure) }
        progress("private_editor_focused")
    }
    private fun awaitBootstrapFocus() {
        progress("waiting_for_public_main_focus")
        try {
            await("public Main foreground focus") { onMain { bootstrap?.let {
                !it.isFinishing && !it.isDestroyed && it.hasWindowFocus() && it.window.decorView.isShown
            } == true } }
        } catch (failure: Throwable) {
            throw RunnerStartupFailure("Main foreground/focus gate did not open; keep device unlocked and host-am-start the public Main component", failure)
        }
    }
    private fun startBounded(intent: Intent, name: String): Activity {
        val accepting = AtomicBoolean(true)
        val observed = AtomicReference<Activity?>()
        val task = FutureTask {
            val started = startActivitySync(intent)
            observed.set(started)
            if (!accepting.get()) Handler(Looper.getMainLooper()).post { started.finish() }
            started
        }
        Thread(task, "personalization-start-${name.replace(' ', '-')}").apply { isDaemon = true; start() }
        return try { task.get(25, TimeUnit.SECONDS) }
        catch (failure: TimeoutException) {
            accepting.set(false); task.cancel(true)
            observed.get()?.let { late -> Handler(Looper.getMainLooper()).post { late.finish() } }
            throw RunnerStartupFailure("Timed out starting $name; system background launch restriction may require host am start of public Main", failure)
        } catch (failure: ExecutionException) {
            accepting.set(false)
            throw RunnerStartupFailure("Could not start $name", failure.cause ?: failure)
        }
    }
    private fun progress(value: String) {
        stage = value
        sendStatus(0, Bundle().apply { putString("personalization_stage", value); putString("package", PACKAGE) })
    }
    private fun button(text: String) = allViews(requireNotNull(activity).window.decorView)
        .filterIsInstance<Button>().firstOrNull { it.text.toString() == text }
    private fun editorReady() = button("保存")?.isEnabled == true &&
        allViews(requireNotNull(activity).window.decorView).filterIsInstance<TextView>().any {
            it.text.toString() == "点击保存后生效；取消保留原设置。"
        }
    private fun edit(hint: String) = allViews(requireNotNull(activity).window.decorView)
        .filterIsInstance<EditText>().single { it.hint?.toString() == hint }
    private fun allViews(view: View): List<View> = buildList {
        add(view); if (view is ViewGroup) for (index in 0 until view.childCount) addAll(allViews(view.getChildAt(index)))
    }
    private fun await(name: String, predicate: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 15_000
        while (SystemClock.uptimeMillis() < end) {
            if (predicate()) return
            SystemClock.sleep(40)
        }
        val visible = onMain { activity?.window?.decorView?.let(::allViews)?.filterIsInstance<TextView>()
            ?.joinToString(" | ") { it.text.toString() }?.take(1200) }
        error("Timeout waiting for $name: $visible")
    }
    private fun <T> onMain(block: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        val handler = Handler(Looper.getMainLooper())
        val task = FutureTask<T> { block() }
        check(handler.post(task)) { "Main-thread dispatcher is unavailable" }
        return try { task.get(10, TimeUnit.SECONDS) }
        catch (failure: TimeoutException) {
            handler.removeCallbacks(task); task.cancel(false)
            throw IllegalStateException("Timed out waiting for runner UI action", failure)
        } catch (failure: ExecutionException) { throw failure.cause ?: failure }
    }
    private fun <T> step(name: String, action: () -> T): T {
        progress(name)
        val start = SystemClock.elapsedRealtime()
        val entry = JSONObject().put("name", name); cases.put(entry)
        try { return action().also { entry.put("status", "ok") } }
        catch (error: Throwable) { entry.put("status", "failed").put("error", error.toString().take(1500)); throw error }
        finally { entry.put("elapsed_ms", SystemClock.elapsedRealtime() - start) }
    }
    private fun inspectImage(bytes: ByteArray, inspect: (Bitmap) -> Unit) {
        val bitmap = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
        try { inspect(bitmap) } finally { bitmap.recycle() }
    }
    private fun visiblePixels(bitmap: Bitmap): Int {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return pixels.count { Color.alpha(it) > 0 }
    }
    private fun assetInventory(): Set<String> = File(targetContext.filesDir, "search_icon_assets_v1")
        .listFiles().orEmpty().filter { it.isFile && it.name.matches(Regex("[a-f0-9]{64}\\.png")) }
        .map { it.name.removeSuffix(".png") }.toSet()
    private fun cleanupOwnAssets() {
        if (createdAssets.isEmpty()) return
        // Preserve ALL other files, including unrelated unreferenced assets. The store itself also
        // rereads every current authority under locks before deciding whether our files are unused.
        SearchIconAssets.cleanup(targetContext, (assetInventory() - createdAssets).map { "asset:$it" })
    }
    private fun setPreferences(value: SearchUiPreferences) {
        ownPreferences += value
        OmniUiPreferences.update(targetContext) { current -> check(current in ownPreferences); value }
    }
    private fun setDisplay(value: SearchDisplayOptions) {
        ownDisplay += value
        SearchDisplayOptions.update(targetContext) { current -> check(current in ownDisplay); value }
    }
    private fun setButtons(value: Map<String, String>) = synchronized(SearchButtonIconStore) {
        val current = SearchButtonIconStore.read(targetContext); check(current in ownButtons)
        ownButtons += value; SearchButtonIconStore.replace(targetContext, current, value)
    }
    private fun setOverrides(value: Map<String, String>) = synchronized(SearchIconOverrides) {
        val current = SearchIconOverrides.read(targetContext); check(current in ownOverrides)
        ownOverrides += value; SearchIconOverrides.replace(targetContext, current, value)
    }
    private fun restoreOriginal() {
        val before = original ?: return
        val errors = mutableListOf<Throwable>()
        fun attempt(action: () -> Unit) { runCatching(action).onFailure { errors += it } }
        attempt { setPreferences(before.preferences); check(OmniUiPreferences.read(targetContext) == before.preferences) }
        attempt { setDisplay(before.display); check(SearchDisplayOptions.read(targetContext) == before.display) }
        attempt { setButtons(before.buttons); check(SearchButtonIconStore.read(targetContext) == before.buttons) }
        attempt { setOverrides(before.overrides); check(SearchIconOverrides.read(targetContext) == before.overrides) }
        attempt { check(SearchAppChoices.load(targetContext) == before.apps) { "App preferences changed; runner will not overwrite another writer" } }
        if (errors.isNotEmpty()) throw IllegalStateException("${errors.size} cleanup checks failed", errors.first()).also {
            errors.drop(1).forEach(it::addSuppressed)
        }
    }
}
