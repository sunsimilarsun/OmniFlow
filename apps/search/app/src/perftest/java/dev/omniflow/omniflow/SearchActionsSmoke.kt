package dev.omniflow.omniflow

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.OperationCanceledException
import android.os.SystemClock
import android.util.AtomicFile
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.CheckBox
import android.widget.TextView
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Device-only contract probe. No camera, clipboard reads, command execution or outbound Intent.
 * The only configuration writer is the quick-action fixture, restored byte-for-byte in finally. */
internal class SearchActionsSmoke(private val runner: Instrumentation, private val arguments: Bundle) {
    companion object {
        private const val PACKAGE = "dev.omniflow.search.perftest"
        private const val QUICK_FILE = "search_quick_actions_v1.json"
        private const val WORDS = "我喜欢北京大学的自然语言处理。\nhttps://example.invalid/a_(b)?q=北京&n=42 hello+tag@example.invalid Android14 👩🏽‍💻 🇨🇳"
    }
    private class ForegroundFailure(message: String, cause: Throwable? = null) : IllegalStateException(message, cause)
    private val context get() = runner.targetContext
    private val cases = JSONArray()
    private var stage = "initializing"
    private var bootstrap: Activity? = null
    private var page: Activity? = null
    private var captured = false
    private var originalRaw: String? = null
    private var original = emptyList<SearchQuickActionStore.Entry>()
    private val owned = mutableSetOf<List<SearchQuickActionStore.Entry>>()

    fun run() {
        val report = JSONObject().put("schema_version", 1).put("action", "actions-smoke")
            .put("package", context.packageName).put("sdk", Build.VERSION.SDK_INT).put("model", Build.MODEL)
            .put("cases", cases).put("boundary", "Isolated perftest only. Generated in-memory QR fixture, Android ICU, inert Intent/Shell previews, private quick-action backup/CAS with restoration. Optional pages only verify creation and visibility. No camera/clipboard read, permission grant, Root/process start, external action or network. Case elapsed_ms is diagnostic, not a performance comparison.")
        val allowed = context.packageName == PACKAGE
        try {
            require(allowed) { "Refusing a non-perftest package" }
            check(Looper.myLooper() != Looper.getMainLooper())
            val selectedPage = arguments.getString("page")
            require(selectedPage == null || selectedPage in setOf("words", "qr", "actions", "advanced")) { "Unknown page" }
            val holdSeconds = arguments.getString("holdSeconds")?.toIntOrNull() ?: 0
            require(holdSeconds in 0..60) { "holdSeconds must be 0..60" }
            step("generated_qr_bitmap_decodes_exact_text") { qr(report) }
            step("icu_words_graphemes_selection_and_cancellation") { words(report) }
            step("advanced_intent_raw_fields_and_encoded_query_preview") { advanced(report) }
            step("shell_literal_arguments_preview_only") { shell(report) }
            step("quick_actions_store_and_backup_roundtrip") { quickActions(report) }
            step("quick_actions_original_storage_restored") { restore() }
            if (selectedPage != null || arguments.getString("pages").equals("true", ignoreCase = true)) {
                showPages(selectedPage?.let(::listOf) ?: listOf("words", "qr", "actions", "advanced"), holdSeconds, report)
            } else report.put("pages", "not_requested")
            report.put("status", "ok")
        } catch (failure: Throwable) {
            report.put("status", "failed").put("failed_stage", stage)
                .put("failure_class", if (failure is ForegroundFailure) "runner_startup_or_foreground_gate" else "functional_assertion_or_io")
                .put("error", failure.toString().take(2000))
        } finally {
            if (allowed) {
                val errors = JSONArray()
                runCatching { onMain { page?.finish(); bootstrap?.finish() } }.onFailure { errors.put("Activity close: $it") }
                runCatching { restore() }.onFailure { errors.put("Quick-action restore: $it") }
                report.put("cleanup", JSONObject().put("status", if (errors.length() == 0) "ok" else "unconfirmed")
                    .put("errors", errors).put("quick_actions_captured", captured)
                    .put("other_configuration_modified", false))
                if (errors.length() > 0) report.put("status", "cleanup_unconfirmed")
            }
        }
        var path: String? = null
        if (allowed) runCatching {
            val file = File(requireNotNull(context.getExternalFilesDir(null)), "search-actions-smoke-latest.json")
            file.writeText(report.toString(2) + "\n", Charsets.UTF_8); path = file.absolutePath
        }.onFailure { report.put("status", "report_write_failed").put("report_error", it.toString()) }
        runner.finish(if (report.optString("status") == "ok") Activity.RESULT_OK else Activity.RESULT_CANCELED,
            Bundle().apply { putString("report_path", path); putString("actions_status", report.optString("status"))
                putString("actions_report", report.toString()) })
    }

    private fun qr(report: JSONObject) {
        val text = "OmniFlow 本机二维码 👩‍💻 https://example.invalid/?q=a%26b&n=42"
        val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 320, 320,
            mapOf(EncodeHintType.CHARACTER_SET to "UTF-8"))
        val bitmap = Bitmap.createBitmap(matrix.width, matrix.height, Bitmap.Config.ARGB_8888)
        try {
            val pixels = IntArray(matrix.width * matrix.height) { index ->
                if (matrix[index % matrix.width, index / matrix.width]) Color.BLACK else Color.TRANSPARENT
            }
            bitmap.setPixels(pixels, 0, matrix.width, 0, 0, matrix.width, matrix.height)
            val actual = IntArray(pixels.size)
            bitmap.getPixels(actual, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            check(SearchQrDecoder.argb(actual, bitmap.width, bitmap.height) == text) { "Generated QR did not roundtrip" }
            check(SearchQrDecoder.webUrl("https://example.invalid/?q=a%26b&n=42") != null)
            check(SearchQrDecoder.webUrl("intent:#Intent;action=android.intent.action.VIEW;end") == null)
            report.put("qr", JSONObject().put("fixture_text", text).put("transparent_background", true)
                .put("bitmap_width", bitmap.width).put("decoded_exact", true).put("outbound_action", false))
        } finally { bitmap.recycle() }
    }

    private fun words(report: JSONObject) {
        val blocks = SearchTextSelectionPolicy.segment(WORDS)
        val pieces = blocks.map { WORDS.substring(it.start, it.end) }
        check(pieces.count { it.length > 1 && it.all { c -> c in '\u4e00'..'\u9fff' } } >= 3) { "Chinese word boundaries missing" }
        check(pieces.containsAll(listOf("https://example.invalid/a_(b)?q=北京&n=42", "hello+tag@example.invalid", "Android14", "👩🏽‍💻", "🇨🇳")))
        check(SearchTextSelectionPolicy.combine(WORDS, blocks, blocks.indices.reversed().toSet()) == WORDS)
        val chars = SearchTextSelectionPolicy.segment("北京大学", true)
        check(chars.size == 4)
        val merged = SearchTextSelectionPolicy.merge("北京大学", chars, setOf(3, 1, 0, 2))
        check(SearchTextSelectionPolicy.combine("北京大学", merged.blocks, merged.selected) == "北京大学")
        val ordered = "alpha  beta\n\ngamma delta"
        check(SearchTextSelectionPolicy.combine(ordered, SearchTextSelectionPolicy.segment(ordered), setOf(3, 0)) == "alpha\ndelta")
        check(runCatching { SearchTextSelectionPolicy.segment(WORDS, current = { false }) }.exceptionOrNull() is OperationCanceledException)
        check(runCatching { SearchTextSelectionPolicy.segment("x".repeat(SearchTextSelectionPolicy.MAX_TEXT + 1)) }.isFailure)
        report.put("words", JSONObject().put("fixture_text", WORDS).put("blocks", JSONArray(pieces))
            .put("full_selection_exact", true).put("source_order_and_paragraphs", true).put("merged_text", "北京大学"))
    }

    private fun advanced(report: JSONObject) {
        val raw = "intent://example.invalid/search?q=hello%20world#Intent;scheme=https;action=android.intent.action.VIEW;type=text/plain;package=org.example.fixture;launchFlags=0x10000000;S.literal=a%26b%3Dc;i.count=7;B.enabled=true;end"
        val spec = SearchAdvancedIntentPolicy.parseRaw(raw)
        val intent = SearchAdvancedIntentPolicy.build(spec)
        check(intent.action == Intent.ACTION_VIEW && intent.dataString == "https://example.invalid/search?q=hello%20world")
        check(intent.type == "text/plain" && intent.`package` == "org.example.fixture" && intent.flags == Intent.FLAG_ACTIVITY_NEW_TASK)
        check(intent.getStringExtra("literal") == "a&b=c" && intent.getIntExtra("count", -1) == 7 && intent.getBooleanExtra("enabled", false))
        check(SearchAdvancedIntentPolicy.decode(SearchAdvancedIntentPolicy.encode(spec)) == spec)
        val query = "中文 &x=# +👩‍💻"
        val dynamic = SearchAdvancedIntentSpec(action = Intent.ACTION_VIEW,
            data = "https://example.invalid/?q={query}&fixed=a%2Bb", mimeType = "text/plain",
            extras = listOf(SearchIntentExtra("query", "string", "{query}")))
        val built = SearchAdvancedIntentPolicy.build(dynamic, query)
        check(built.data?.getQueryParameter("q") == query && built.data?.getQueryParameter("fixed") == "a+b")
        check(built.dataString?.endsWith("&fixed=a%2Bb") == true && built.getStringExtra("query") == query && built.type == "text/plain")
        check(runCatching { SearchAdvancedIntentPolicy.parseRaw("intent:#Intent;action=android.intent.action.VIEW;S.same=a;i.same=1;end") }.isFailure)
        report.put("advanced_intent", JSONObject().put("raw_fields_preserved", true).put("query_encoded_only_in_data", true)
            .put("duplicate_extra_rejected", true).put("executed", false))
    }

    private fun shell(report: JSONObject) {
        val preview = SearchShellLaunchPolicy.parse("am start -a android.intent.action.VIEW -d 'https://example.invalid/?q=a&n=2' --es note 'a b; literal' --es -n literal -p org.example.fixture")
        check(!preview.root && preview.argv.contains("a b; literal"))
        check(SearchShellLaunchPolicy.owner(preview) == "org.example.fixture")
        check(SearchShellLaunchPolicy.parse(SearchShellLaunchPolicy.display(preview)) == preview)
        check(SearchShellLaunchPolicy.decode(SearchShellLaunchPolicy.encode(preview)) == preview)
        check(runCatching { SearchShellLaunchPolicy.parse("am start -a android.intent.action.VIEW; echo unsafe") }.isFailure)
        check(runCatching { SearchShellLaunchPolicy.parse("am start -a android.intent.action.VIEW | cat") }.isFailure)
        report.put("shell", JSONObject().put("fixture_argv", JSONArray(preview.argv)).put("roundtrip_exact", true)
            .put("root", false).put("executed", false).put("shell_operators_rejected", true))
    }

    private fun quickActions(report: JSONObject) {
        synchronized(SearchQuickActionStore) {
            originalRaw = SearchAtomicFile.read(context, QUICK_FILE)
            original = SearchQuickActionStore.read(context)
            owned += original; captured = true
        }
        val fixture = listOf(
            SearchQuickActionStore.Entry("c10a7db8-3e93-435f-852e-aafed50b11b1", "本机验收：分词", "words"),
            SearchQuickActionStore.Entry("c10a7db8-3e93-435f-852e-aafed50b11b2", "本机验收：二维码", "qr", enabled = false),
            SearchQuickActionStore.Entry("c10a7db8-3e93-435f-852e-aafed50b11b3", "本机验收：设置", "settings"))
        replace(fixture)
        check(SearchQuickActionStore.read(context) == fixture)
        val bundle = SearchBackupStore.decode(SearchBackupStore.export(context, setOf("quickActions")))
        check(bundle.sections.keys == setOf("quickActions") && bundle.assets.isEmpty())
        check(SearchQuickActionStore.decode(bundle.sections.getValue("quickActions")) == fixture)
        check(SearchBackupStore.decode(SearchBackupStore.encode(bundle)).sections == bundle.sections)
        val stale = SearchBackupStore.preview(context, bundle, "quickActions", SearchImportPolicy.Mode.REPLACE_CONFLICTS)
        val newer = fixture.reversed(); replace(newer)
        check(runCatching { SearchBackupStore.apply(context, stale) }.isFailure) { "Stale quick-action preview overwrote newer order" }
        check(SearchQuickActionStore.read(context) == newer)
        replace(emptyList())
        SearchBackupStore.apply(context, SearchBackupStore.preview(context, bundle, "quickActions", SearchImportPolicy.Mode.REPLACE_CONFLICTS))
        check(SearchQuickActionStore.read(context) == fixture)
        report.put("quick_actions", JSONObject().put("fixture_count", fixture.size).put("order_and_enabled_preserved", true)
            .put("backup_sections", JSONArray(bundle.sections.keys.toList())).put("stale_preview_rejected", true)
            .put("entry_execution", false))
    }
    private fun replace(next: List<SearchQuickActionStore.Entry>) = synchronized(SearchQuickActionStore) {
        val current = SearchQuickActionStore.read(context)
        check(current in owned) { "Quick actions changed outside this runner" }
        owned += next // A successful write can outlive an exception in its read-back.
        SearchQuickActionStore.replace(context, current, next)
    }
    private fun restore() = synchronized(SearchQuickActionStore) {
        if (!captured) return@synchronized
        check(SearchQuickActionStore.read(context) in owned) { "Unknown quick-action edit; refusing to overwrite another writer" }
        val raw = originalRaw
        if (raw == null) AtomicFile(File(context.filesDir, QUICK_FILE)).delete()
        else SearchAtomicFile.write(context, QUICK_FILE, raw)
        check(SearchAtomicFile.read(context, QUICK_FILE) == raw && SearchQuickActionStore.read(context) == original) {
            "Original quick-action storage could not be confirmed"
        }
    }

    private fun showPages(names: List<String>, holdSeconds: Int, report: JSONObject) {
        step("public_main_foreground_bootstrap") {
            progress("waiting_for_public_main_host_may_am_start")
            bootstrap = startBounded(Intent(context, SearchMainActivity::class.java).setAction(Intent.ACTION_MAIN)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), "public Main")
            onMain { requireNotNull(bootstrap).window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            focused(bootstrap, "public Main")
        }
        val pages = JSONArray(); report.put("pages", pages)
        for (name in names) step("private_page_$name") {
            onMain { page?.finish(); page = null }
            focused(bootstrap, "public Main")
            val (intent, heading) = when (name) {
                "words" -> SearchTextSelectionActivity.intent(context, WORDS) to "选择文字再搜索"
                "qr" -> Intent(context, SearchQrActivity::class.java) to "扫描二维码"
                "actions" -> Intent(context, SearchQuickActionsActivity::class.java) to "自定义快捷动作区"
                else -> Intent(context, SearchAdvancedActionsActivity::class.java) to "高级启动入口"
            }
            page = startBounded(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), name)
            onMain { requireNotNull(page).window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            focused(page, name)
            await("$name heading") { onMain { views(requireNotNull(page).window.decorView).filterIsInstance<TextView>()
                .any { it.text.toString() == heading && it.isShown } } }
            if (name == "words") await("fixture word blocks") { onMain {
                views(requireNotNull(page).window.decorView).filterIsInstance<TextView>().any { it.text.toString().startsWith("已分为 ") }
            } }
            onMain {
                val root = requireNotNull(page).window.decorView
                check(root.width > 0 && root.height > 0 && root.isShown)
                if (name == "qr") check(!views(root).filterIsInstance<TextureView>().single().isShown)
                if (name == "advanced") check(!views(root).filterIsInstance<CheckBox>().single {
                    it.text.toString().contains("Root") }.isChecked)
            }
            pages.put(JSONObject().put("name", name).put("heading", heading).put("visible", true)
                .put("scope", "onCreate/foreground and fixture readiness; screenshot review remains separate"))
            progress("page_ready_$name")
            // Optional host screenshot window, bounded and outside all search measurement paths.
            repeat(holdSeconds) { SystemClock.sleep(1_000) }
        }
    }
    private fun focused(activity: Activity?, name: String) {
        try { await("$name foreground") { onMain { activity?.let {
            !it.isFinishing && !it.isDestroyed && it.hasWindowFocus() && it.window.decorView.isShown
        } == true } } } catch (failure: Throwable) {
            throw ForegroundFailure("$name foreground gate did not open; keep unlocked and host-am-start public Main if required", failure)
        }
    }
    private fun startBounded(intent: Intent, name: String): Activity {
        val accepting = AtomicBoolean(true); val observed = AtomicReference<Activity?>()
        val task = FutureTask {
            val started = runner.startActivitySync(intent); observed.set(started)
            if (!accepting.get()) Handler(Looper.getMainLooper()).post { started.finish() }
            started
        }
        Thread(task, "actions-smoke-start-$name").apply { isDaemon = true; start() }
        return try { task.get(25, TimeUnit.SECONDS) }
        catch (failure: TimeoutException) {
            accepting.set(false); task.cancel(true)
            observed.get()?.let { Handler(Looper.getMainLooper()).post { it.finish() } }
            throw ForegroundFailure("Timed out starting $name; host foreground bootstrap may be needed", failure)
        } catch (failure: ExecutionException) {
            accepting.set(false); throw ForegroundFailure("Could not start $name", failure.cause ?: failure)
        }
    }
    private fun views(view: View): List<View> = buildList {
        add(view); if (view is ViewGroup) for (index in 0 until view.childCount) addAll(views(view.getChildAt(index)))
    }
    private fun await(name: String, predicate: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 15_000
        while (SystemClock.uptimeMillis() < deadline) { if (predicate()) return; SystemClock.sleep(40) }
        error("Timed out waiting for $name")
    }
    private fun <T> onMain(block: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        val handler = Handler(Looper.getMainLooper()); val task = FutureTask<T> { block() }
        check(handler.post(task))
        return try { task.get(10, TimeUnit.SECONDS) }
        catch (failure: TimeoutException) {
            handler.removeCallbacks(task); task.cancel(false); throw IllegalStateException("Runner UI action timed out", failure)
        } catch (failure: ExecutionException) { throw failure.cause ?: failure }
    }
    private fun progress(value: String) {
        stage = value
        runner.sendStatus(0, Bundle().apply { putString("actions_stage", value); putString("package", PACKAGE) })
    }
    private fun step(name: String, action: () -> Unit) {
        progress(name); val row = JSONObject().put("name", name); cases.put(row)
        val started = SystemClock.elapsedRealtime()
        try { action(); row.put("status", "ok") }
        catch (failure: Throwable) { row.put("status", "failed").put("error", failure.toString().take(1500)); throw failure }
        finally { row.put("elapsed_ms", SystemClock.elapsedRealtime() - started) }
    }
}
