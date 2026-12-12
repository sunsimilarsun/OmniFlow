package dev.omniflow.omniflow

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Included ONLY when -PsearchPerf=true in the isolated perftest applicationId.
 * Drives the actual Activity/EditText/TextWatcher. Never launches a search result.
 * No AndroidX/test dependency, reflection on R8 names, fixture replacement or fake clock.
 */
class SearchPerfInstrumentation : Instrumentation() {
    private var arguments = Bundle()
    private var activity: Activity? = null
    private val events = CopyOnWriteArrayList<SearchQueryTelemetry.Event>()
    private data class Case(val name: String, val query: String, val packageName: String, val label: String)

    override fun onCreate(arguments: Bundle?) {
        this.arguments = arguments ?: Bundle()
        super.onCreate(arguments)
        start()
    }

    override fun onStart() {
        val report = JSONObject().put("schema_version", 1)
        try {
            require(targetContext.packageName == PERF_PACKAGE) { "Refusing to mutate a non-perftest package" }
            val mode = arguments.getString("mode", "warm")
            val inputMode = arguments.getString("inputMode", "replace")
            require(mode in setOf("warm", "process_cold"))
            require(inputMode in setOf("replace", "append", "backspace", "compose", "commit", "correct"))
            val multiSource = arguments.getString("sources", "apps") == "multi"
            val iterations = arguments.getString("iterations", "30").toInt()
            val warmup = arguments.getString("warmup", "2").toInt()
            require(iterations in 1..100 && warmup in 0..10)
            val cases = discoverCases().let { list ->
                arguments.getString("case")?.let { name -> list.filter { it.name == name } } ?: list
            }
            require(cases.isNotEmpty()) { "Requested case is not available" }
            if (mode == "process_cold") require(iterations == 1 && warmup == 0 && cases.size == 1) {
                "process_cold requires one case, one iteration, zero warmup; restart instrumentation each time"
            }

            // All writes are to the isolated perf package, never the user's installed Search.
            check(Looper.myLooper() != Looper.getMainLooper()) { "Setup must run off the UI thread" }
            val fixedRules = listOf(NativeRouteStore.defaults().first { it.id == "google" })
            val fixedPreferences = SearchUiPreferences(defaultRuleId = "google", scopes = SearchScopes(
                apps = true, contacts = multiSource, calendar = multiSource,
                content = multiSource, memos = multiSource, todos = multiSource))
            OmniUiPreferences.write(targetContext, fixedPreferences)
            NativeRouteStore.save(targetContext, fixedRules)
            SearchHistoryStore.setEnabled(targetContext, false)
            require(SearchAppChoices.load(targetContext).isEmpty()) {
                "Perftest app overrides exist; use a fresh isolated package for comparable runs"
            }
            val fixedDisplay = SearchDisplayOptions(keyboard = false, material = "balanced",
                textScale = 1f, reduceMotion = true)
            SearchDisplayOptions.update(targetContext) { fixedDisplay }
            // Exercise each real store's encoder/decoder and durable read path before Activity launch.
            // A valid write alone is insufficient: these checks also reject fixture drift/corruption.
            check(OmniUiPreferences.read(targetContext) == fixedPreferences) { "UI preferences did not round-trip" }
            check(NativeRouteStore.loadAll(targetContext) == fixedRules) { "Source rule did not round-trip" }
            check(SearchHistoryStore.load(targetContext).let { !it.enabled && it.rows.isEmpty() }) {
                "History is not disabled and empty"
            }
            check(SearchDisplayOptions.read(targetContext) == fixedDisplay) { "Display options did not round-trip" }
            report.put("package", PERF_PACKAGE).put("sdk", Build.VERSION.SDK_INT)
                .put("model", Build.MODEL).put("fingerprint", Build.FINGERPRINT)
                .put("pid", Process.myPid())
                .put("mode", mode).put("input_mode", inputMode)
                .put("iterations", iterations).put("warmup_rounds", warmup)
                .put("configuration", JSONObject().put("apps", true).put("other_scopes", multiSource)
                    .put("input_connection", true).put("external_ime_latency_included", false)
                    .put("contacts_granted", targetContext.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) == 0)
                    .put("calendar_granted", targetContext.checkSelfPermission(android.Manifest.permission.READ_CALENDAR) == 0)
                    .put("source_rules", 1).put("source_rule_id", "google").put("default_rule_id", "google")
                    .put("history", false).put("app_overrides", 0)
                    .put("keyboard", false).put("reduce_motion", true).put("material", "balanced")
                    .put("text_scale", 1).put("store_round_trip_verified", true))
                .put("cases", JSONArray(cases.map { JSONObject().put("name", it.name)
                    .put("query", it.query).put("target_package", it.packageName).put("target_label", it.label) }))
                .put("boundary", "EditText TextWatcher input to current actionable result draw; draw is pre-render traversal; frame_commit is swap-chain submission, not physical presentation. Process cold still has OS/PM/filesystem caches; PM labels are inspected before timing.")

            activity = startActivitySync(Intent(targetContext, SearchMainActivity::class.java)
                .setAction(Intent.ACTION_MAIN).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            waitForIdleSync()
            val input = arrayOfNulls<EditText>(1)
            runOnMainSync {
                activity!!.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                input[0] = findInput(activity!!.window.decorView)
            }
            val edit = requireNotNull(input[0]) { "Real Search EditText not found" }
            val samples = JSONArray()
            for (round in 0 until warmup) for (case in cases) {
                val result = measure(edit, case, "warmup-$round-${case.name}", inputMode)
                require(result.getString("status") == "ok") {
                    "Warmup did not produce a valid current result for ${case.name}: ${result.getString("status")}"
                }
            }
            for (round in 0 until iterations) for (case in cases) {
                samples.put(measure(edit, case, "sample-$round-${case.name}", inputMode))
            }
            report.put("samples", samples)
            report.put("status", if ((0 until samples.length()).all {
                samples.getJSONObject(it).getString("status") == "ok" }) "ok" else "incomplete")
            report.put("result_definition", "first visible, enabled, current-generation result card; old rows, headings and notices excluded by production hook")
            val output = File(requireNotNull(targetContext.getExternalFilesDir(null)), "search-first-results-latest.json")
            output.writeText(report.toString(2) + "\n", Charsets.UTF_8)
            finish(Activity.RESULT_OK, Bundle().apply {
                putString("report_path", output.absolutePath)
                putString("measurement_status", report.getString("status"))
                putInt("sample_count", samples.length())
            })
        } catch (error: Throwable) {
            report.put("status", "setup_or_runner_failed").put("error", error.toString())
            finish(Activity.RESULT_CANCELED, Bundle().apply { putString("search_perf_error", report.toString()) })
        } finally {
            runOnMainSync {
                SearchQueryTelemetry.cancel()
                SearchQueryTelemetry.listener = null
                SearchQueryTelemetry.desiredResult = null
                activity?.finish()
            }
        }
    }

    private fun measure(edit: EditText, case: Case, id: String, inputMode: String): JSONObject {
        runOnMainSync {
            SearchQueryTelemetry.cancel()
            SearchQueryTelemetry.listener = null
            edit.setText("")
        }
        SystemClock.sleep(250) // Explicit idle condition; never part of the reported interval.
        val connection = arrayOfNulls<android.view.inputmethod.InputConnection>(1)
        runOnMainSync { connection[0] = edit.onCreateInputConnection(EditorInfo()) }
        val input = requireNotNull(connection[0]) { "Actual EditText InputConnection unavailable" }
        if (inputMode != "replace") {
            runOnMainSync {
                when (inputMode) {
                    "append" -> input.commitText(case.query.dropLast(1), 1)
                    "backspace", "correct" -> input.commitText(case.query + "z", 1)
                    "compose", "commit" -> input.setComposingText(if (case.name == "chinese") "shezhi" else case.query.dropLast(1), 1)
                }
            }
            SystemClock.sleep(60) // Exercise the <180ms continuation policy.
        }
        events.clear()
        val draw = CountDownLatch(1)
        val commit = CountDownLatch(1)
        val desired = CountDownLatch(1)
        val icons = CountDownLatch(1)
        val complete = CountDownLatch(1)
        SearchQueryTelemetry.desiredResult = { it.kind == "app" && it.packageName == case.packageName }
        SearchQueryTelemetry.listener = { event ->
            if (event.sample == id) {
                events.add(event)
                if (event.stage == "first_result_draw") draw.countDown()
                if (event.stage == "frame_commit") commit.countDown()
                if (event.stage == "desired_result_draw") desired.countDown()
                if (event.stage == "first_screen_icons_draw") icons.countDown()
                if (event.stage == "all_results_bound") complete.countDown()
            }
        }
        runOnMainSync {
            SearchQueryTelemetry.arm(id)
            when (inputMode) {
                "append" -> input.commitText(case.query.takeLast(1), 1)
                "backspace" -> input.deleteSurroundingText(1, 0)
                "compose" -> input.setComposingText(case.query, 1)
                "commit" -> { input.commitText(case.query, 1); input.finishComposingText() }
                else -> { input.setSelection(0, edit.text.length); input.commitText(case.query, 1) }
            }
        }
        val drew = draw.await(10, TimeUnit.SECONDS)
        if (drew && Build.VERSION.SDK_INT >= 29) commit.await(1500, TimeUnit.MILLISECONDS)
        if (drew) { desired.await(2500, TimeUnit.MILLISECONDS); icons.await(1200, TimeUnit.MILLISECONDS) }
        if (drew) complete.await(2500, TimeUnit.MILLISECONDS)
        // Preserve all generations. A draw accepted while its generation was current remains
        // a valid first result even if a same-input refresh begins later. The host validates it.
        val snapshot = events.toList()
        runOnMainSync { SearchQueryTelemetry.cancel(); SearchQueryTelemetry.listener = null
            SearchQueryTelemetry.desiredResult = null; input.finishComposingText(); input.closeConnection() }
        val latest = snapshot.lastOrNull { it.stage == "input" }?.generation
        val validDraw = snapshot.any { it.stage == "first_result_draw" }
        return JSONObject().put("id", id).put("case", case.name).put("query", case.query)
            .put("status", if (validDraw) "ok" else if (latest == null) "missing_input_hook" else "no_current_result_timeout")
            .put("desired_result_observed", snapshot.any { it.stage == "desired_result_draw" })
            .put("real_icons_observed", snapshot.any { it.stage == "first_screen_icons_draw" })
            .put("all_results_observed", snapshot.any { it.stage == "all_results_bound" })
            .put("events", JSONArray(snapshot.map { event -> JSONObject()
                .put("sample", event.sample).put("generation", event.generation).put("stage", event.stage)
                .put("at_ns", event.atNs).put("input_at_ns", event.inputAtNs).put("query_length", event.queryLength) }))
    }

    private fun discoverCases(): List<Case> {
        val pm = targetContext.packageManager
        val entries = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .filter { it.activityInfo.packageName != PERF_PACKAGE }
            .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
            .distinctBy { it.first }
        val english = entries.firstOrNull { it.second.contains("OmniFlow", ignoreCase = true) }
            ?: entries.firstOrNull { it.second.contains("Chrome", ignoreCase = true) }
            ?: error("No known English launcher target (OmniFlow/Chrome); supply a controlled device fixture")
        val enQuery = if (english.second.contains("OmniFlow", ignoreCase = true)) "OmniFlow" else "Chrome"
        val chinese = entries.firstOrNull { it.first == "com.android.settings" && it.second.contains("设置") }
            ?: entries.firstOrNull { it.second.contains("设置") }
            ?: error("No verified 设置 launcher label; Chinese/pinyin cases unavailable, not a latency timeout")
        return listOf(Case("english", enQuery, english.first, english.second),
            Case("chinese", "设置", chinese.first, chinese.second),
            Case("pinyin", "shezhi", chinese.first, chinese.second))
    }

    private fun findInput(view: View): EditText? {
        if (view is EditText) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) findInput(view.getChildAt(i))?.let { return it }
        return null
    }

    companion object { private const val PERF_PACKAGE = "dev.omniflow.search.perftest" }
}
