package dev.omniflow.omniflow

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import android.os.Bundle
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

/** Opt-in candidate workload. The common performance runner and regular app remain untouched. */
class SearchIconPerfFixtureInstrumentation : Instrumentation() {
    companion object {
        private const val PACKAGE = "dev.omniflow.search.perftest"
        private const val SETTINGS = "com.android.settings"
        private const val BROWSER = "dev.omniflow.browser"
        private const val STATE = "search_icon_perf_fixture_v1.json"
    }
    private var arguments = Bundle()
    override fun onCreate(arguments: Bundle?) { this.arguments = arguments ?: Bundle(); super.onCreate(arguments); start() }
    override fun onStart() {
        val report = JSONObject().put("schema_version", 1).put("package", targetContext.packageName)
            .put("sdk", Build.VERSION.SDK_INT).put("mode", arguments.getString("mode", "seed"))
            .put("boundary", "Only candidate perftest overrides and one owned PNG. No app preferences, permissions, daily app or common performance fixture changes. Shared PNG intentionally measures caching across up to 32 real launchable apps.")
        val allowed = targetContext.packageName == PACKAGE
        try {
            require(allowed) { "Refusing to modify a non-perftest package" }
            when (val mode = report.getString("mode")) {
                "seed" -> seed(report)
                "reset" -> reset(report)
                else -> error("Unsupported mode: $mode")
            }
            report.put("status", "ok")
        } catch (failure: Throwable) { report.put("status", "failed").put("error", failure.toString().take(3000)) }
        var path: String? = null
        if (allowed) runCatching {
            val outputMode = report.getString("mode").takeIf { it in setOf("seed", "reset") } ?: "invalid"
            val file = File(requireNotNull(targetContext.getExternalFilesDir(null)), "search-icon-perf-fixture-$outputMode.json")
            file.writeText(report.toString(2) + "\n", Charsets.UTF_8); path = file.absolutePath
        }.onFailure { report.put("status", "report_write_failed").put("report_error", it.toString()) }
        finish(if (report.optString("status") == "ok") Activity.RESULT_OK else Activity.RESULT_CANCELED,
            Bundle().apply {
                putString("report_path", path); putString("fixture_status", report.optString("status"))
                putString("fixture_report", report.toString())
            })
    }
    @Suppress("DEPRECATION")
    private fun seed(report: JSONObject) {
        val maximum = arguments.getString("maxApps", "32").toInt()
        require(maximum in 2..32) { "maxApps must be 2..32" }
        val stateFile = AtomicFile(File(targetContext.filesDir, STATE))
        require(!stateFile.baseFile.exists()) { "Fixture state already exists; reset it before seeding again" }
        require(SearchIconOverrides.read(targetContext).isEmpty()) { "Perftest overrides must initially be empty" }
        val pm = targetContext.packageManager
        val launchable = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .mapNotNull { it.activityInfo }.filter { it.enabled && it.exported && it.applicationInfo.enabled }
            .map { it.packageName }.filter(SourceIconSpec::validPackage).distinct().sorted()
        for (required in listOf(SETTINGS, BROWSER)) {
            require(required in launchable && pm.getApplicationInfo(required, 0).enabled) { "Required installed launchable target missing: $required" }
        }
        val selected = (listOf(SETTINGS, BROWSER) + launchable.filter { it !in setOf(SETTINGS, BROWSER) }).take(maximum)
        val source = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888)
        val input = try {
            Canvas(source).drawCircle(128f, 128f, 84f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                // Unique fixture asset: resetting this run cannot remove a prior orphan with identical content.
                color = UUID.randomUUID().hashCode() or (0xff shl 24)
            })
            ByteArrayOutputStream().use { out -> check(source.compress(Bitmap.CompressFormat.PNG, 100, out)); out.toByteArray() }
        } finally { source.recycle() }
        val prepared = SearchIconAssets.prepare(input)
        val hash = prepared.value.removePrefix("asset:")
        val ownedAssets = if (hash in inventory()) emptySet() else setOf(hash)
        val text = SearchIconTextSpec("⚙️", Color.WHITE, Color.TRANSPARENT, "none", 72).encode()
        val expected = selected.associate { "app:$it" to if (it == SETTINGS) text else prepared.value }
        val manifest = JSONObject().put("format", "search.icon.perf.fixture").put("version", 1).put("package", PACKAGE)
            .put("expectedOverrides", SearchIconOverrides.encode(expected)).put("createdAssets", JSONArray(ownedAssets.toList()))
        report.put("keys", JSONArray(expected.keys.toList())).put("specs", JSONObject(expected))
            .put("asset_sha256", hash).put("owned_assets", JSONArray(ownedAssets.toList()))
            .put("app_count", expected.size).put("settings_text", "⚙️").put("png_bytes", prepared.png.size)
        try {
            SearchIconAssets.commitAndReference(targetContext, prepared) {
                SearchIconOverrides.replace(targetContext, emptyMap(), expected)
                val stream = stateFile.startWrite()
                try { stream.write(manifest.toString().toByteArray(Charsets.UTF_8)); stateFile.finishWrite(stream) }
                catch (error: Exception) { stateFile.failWrite(stream); throw error }
                check(stateFile.openRead().use { it.readBytes().toString(Charsets.UTF_8) } == manifest.toString())
            }
        } catch (failure: Throwable) {
            runCatching {
                synchronized(SearchIconOverrides) {
                    val current = SearchIconOverrides.read(targetContext)
                    if (current == expected) SearchIconOverrides.replace(targetContext, expected, emptyMap())
                    else require(current.isEmpty()) { "Overrides changed concurrently; refusing rollback" }
                }
                cleanup(ownedAssets)
                stateFile.delete()
            }.onFailure { failure.addSuppressed(it); report.put("cleanup", "unconfirmed: $it") }
            throw failure
        }
        check(SearchIconOverrides.read(targetContext) == expected)
        check(SearchIconAssets.export(targetContext, expected.values).getValue(hash).contentEquals(prepared.png))
        report.put("state_path", stateFile.baseFile.absolutePath).put("cleanup", "reset required after performance measurements")
    }
    private fun reset(report: JSONObject) {
        val stateFile = AtomicFile(File(targetContext.filesDir, STATE))
        val raw = stateFile.openRead().use { SearchImportPolicy.readUtf8(it, 64 * 1024) }
        SearchImportPolicy.checkShape(raw)
        val state = JSONObject(raw)
        require(state.keys().asSequence().toSet() == setOf("format", "version", "package", "expectedOverrides", "createdAssets"))
        require(state.getString("format") == "search.icon.perf.fixture" && state.getString("package") == PACKAGE)
        SearchValuePolicy.versionOne(state.get("version"))
        val expected = SearchIconOverrides.decode(state.getString("expectedOverrides"))
        require(expected.size in 2..32 && expected.keys.all { it.startsWith("app:") })
        val assets = state.getJSONArray("createdAssets")
        require(assets.length() <= 1)
        val owned = (0 until assets.length()).map { assets.getString(it) }.toSet()
        require(owned.all { it.matches(Regex("[a-f0-9]{64}")) && "asset:$it" in expected.values })
        // Refuse any map mismatch, including a partially changed or already emptied fixture.
        // No clearing another writer's overrides and no guessing what an earlier reset did.
        SearchIconOverrides.replace(targetContext, expected, emptyMap())
        cleanup(owned)
        check(SearchIconOverrides.read(targetContext).isEmpty())
        stateFile.delete(); check(!stateFile.baseFile.exists())
        report.put("keys", JSONArray(expected.keys.toList())).put("specs", JSONObject(expected))
            .put("owned_assets", JSONArray(owned.toList())).put("remaining_owned_assets", JSONArray((inventory() intersect owned).toList()))
            .put("overrides_restored_to_empty", true)
            .put("cleanup", "Only fixture-created assets with no remaining authority references were removed")
    }
    private fun inventory(): Set<String> = File(targetContext.filesDir, "search_icon_assets_v1").listFiles().orEmpty()
        .filter { it.isFile && it.name.matches(Regex("[a-f0-9]{64}\\.png")) }.map { it.name.removeSuffix(".png") }.toSet()
    private fun cleanup(owned: Set<String>) {
        SearchIconAssets.cleanup(targetContext, (inventory() - owned).map { "asset:$it" })
    }
}
