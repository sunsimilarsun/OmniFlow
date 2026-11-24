package dev.omniflow.omniflow

import android.content.Intent
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SearchAdvancedActionsTest {
    private fun rule(spec: SearchAdvancedIntentSpec) = NativeRouteStore.Rule("sample", "Example", "", "", "specifiedApp", "intent",
        "com.example.app", "com.example.app.Entry", advancedIntent = spec, showInDock = false)
    private fun spec() = SearchAdvancedIntentSpec("com.example.OPEN", component = "com.example.app/.Entry")
    private fun fails(block: () -> Unit) { try { block(); fail("Expected explicit rejection") } catch (_: RuntimeException) {} }
    private fun <T> worker(block: () -> T): T {
        val task = FutureTask(block); Thread(task, "advanced-test-worker").start(); return task.get(5, TimeUnit.SECONDS)
    }

    @Test fun structuredIntentKeepsEverySupportedPrimitiveType() {
        val value = spec().copy(data = "sample://open/path?q={query}", mimeType = "text/plain", flags = 0x10008000,
            categories = listOf("com.example.CATEGORY"), extras = listOf(
                SearchIntentExtra("s", "string", "find {query}"), SearchIntentExtra("b", "boolean", "true"),
                SearchIntentExtra("y", "byte", "7"), SearchIntentExtra("c", "char", "中"), SearchIntentExtra("d", "double", "2.5"),
                SearchIntentExtra("f", "float", "1.5"), SearchIntentExtra("i", "int", "17"), SearchIntentExtra("l", "long", "9000000000"),
                SearchIntentExtra("h", "short", "123"), SearchIntentExtra("n", "null", "")))
        val intent = SearchAdvancedIntentPolicy.build(value, "中 文&x")
        assertEquals("sample://open/path?q=%E4%B8%AD%20%E6%96%87%26x", intent.dataString)
        assertEquals("find 中 文&x", intent.getStringExtra("s")); assertTrue(intent.getBooleanExtra("b", false))
        assertEquals(7.toByte(), intent.getByteExtra("y", 0)); assertEquals('中', intent.getCharExtra("c", 'x'))
        assertEquals(2.5, intent.getDoubleExtra("d", 0.0), 0.0); assertEquals(1.5f, intent.getFloatExtra("f", 0f), 0f)
        assertEquals(17, intent.getIntExtra("i", 0)); assertEquals(9000000000L, intent.getLongExtra("l", 0))
        assertEquals(123.toShort(), intent.getShortExtra("h", 0)); assertTrue(intent.hasExtra("n")); assertNull(intent.getStringExtra("n"))
        assertEquals(0x10008000, intent.flags); assertEquals("text/plain", intent.type)
        assertEquals(value, SearchAdvancedIntentPolicy.decode(SearchAdvancedIntentPolicy.encode(value)))
    }
    @Test fun rawIntentPreservesTypedValuesFlagsComponentAndTemplate() {
        val raw = "sample://open?q={query}#Intent;action=com.example.OPEN;launchFlags=0x10008000;component=com.example.app/.Entry;S.mode=scan;B.enabled=true;i.count=3;end"
        val value = SearchAdvancedIntentPolicy.parseRaw(raw)
        assertEquals("com.example.app/com.example.app.Entry", value.component)
        assertTrue(SearchAdvancedIntentPolicy.needsQuery(value))
        assertEquals(3, SearchAdvancedIntentPolicy.build(value, "hello").getIntExtra("count", 0))
        assertEquals("sample://open?q=hello", SearchAdvancedIntentPolicy.build(value, "hello").dataString)
    }
    @Test fun duplicateTypedExtraAndEncodedKeyAliasAreRejectedBeforeAndroidOverwrites() {
        fails { SearchAdvancedIntentPolicy.parseRaw("#Intent;action=com.example.OPEN;S.foo=a;i.foo=2;end") }
        fails { SearchAdvancedIntentPolicy.parseRaw("#Intent;action=com.example.OPEN;S.foo=a;i.%66oo=2;end") }
        fails { SearchAdvancedIntentPolicy.parseRaw("#Intent;action=com.example.OPEN;B.foo=garbage;end") }
        fails { SearchAdvancedIntentPolicy.parseRaw("#Intent;action=com.example.OPEN;c.foo=abc;end") }
    }
    @Test fun unsupportedIntentFieldsAndGrantsAreNeverStripped() {
        fails { SearchAdvancedIntentPolicy.parseRaw("#Intent;action=com.example.OPEN;sourceBounds=0%200%201%201;end") }
        fails { SearchAdvancedIntentPolicy.parseRaw("#Intent;action=com.example.OPEN;launchFlags=0x1;end") }
        fails { SearchAdvancedIntentPolicy.validate(spec().copy(extras = listOf(SearchIntentExtra("items", "int[]", "1,2")))) }
        fails { SearchAdvancedIntentPolicy.validate(spec().copy(data = "content://private/file")) }
    }
    @Test fun expandedKeywordPayloadRemainsBounded() {
        fails { SearchAdvancedIntentPolicy.build(spec().copy(extras = listOf(SearchIntentExtra("x", "string", "{query}".repeat(20)))), "x".repeat(4096)) }
        fails { SearchAdvancedIntentPolicy.build(spec().copy(data = "sample://open?q={query}"), "中".repeat(4000)) }
    }
    @Test fun schemaThreeRoundTripAndLegacyTwoRemainSeparate() {
        val value = rule(spec())
        val encoded = NativeRouteStore.encode(listOf(value))
        assertEquals(3, JSONObject(encoded).getInt("schemaVersion"))
        assertEquals(listOf(value), NativeRouteStore.decode(encoded))
        assertFalse(value.acceptsQuery); assertFalse(value.dockVisible)
        val old = NativeRouteStore.defaults()
        assertEquals(2, JSONObject(NativeRouteStore.encode(old)).getInt("schemaVersion"))
        val legacyOne = JSONObject(NativeRouteStore.encode(old)).put("schemaVersion", 1)
        assertEquals(old, NativeRouteStore.decode(legacyOne.toString()))
        fails { NativeRouteStore.decode(JSONObject(encoded).put("schemaVersion", 2).toString()) }
    }
    @Test fun shellParsesArgumentsAndKeepsLiteralNestedClassAndBackslashes() {
        val raw = "shell am start -n 'com.example.app/com.example.Settings\$Panel' --es note \"a\\qb\" --es literal 'a;b & c'"
        val parsed = SearchShellLaunchPolicy.parse(raw)
        assertEquals("com.example.app", SearchShellLaunchPolicy.owner(parsed))
        assertEquals("a\\qb", parsed.argv[6]); assertEquals("a;b & c", parsed.argv.last())
        assertEquals(parsed, SearchShellLaunchPolicy.parse(SearchShellLaunchPolicy.display(parsed)))
        assertEquals("/system/bin/am", SearchShellLaunchPolicy.processArgv(parsed).first())
        val root = SearchShellLaunchPolicy.processArgv(parsed.copy(root = true))
        assertEquals(listOf("su", "-c"), root.take(2)); assertTrue(root.last().contains("'a;b & c'"))
    }
    @Test fun shellOwnerDoesNotTreatExtraValueAsOption() {
        val parsed = SearchShellLaunchPolicy.parse("am start --es note '-n' -a com.example.OPEN")
        assertNull(SearchShellLaunchPolicy.owner(parsed))
        assertEquals("com.example.app", SearchShellLaunchPolicy.owner(SearchShellLaunchPolicy.parse("am start --es note '-p' -n com.example.app/.Entry")))
    }
    @Test fun shellRejectsCommandGrammarUnknownOptionsAndDynamicSubstitution() {
        listOf("am start -a X; id", "am start -a X | id", "am start -a X > out", "am start -a \$(id)",
            "am start -a `id`", "am start -a X --activity-clear-top", "am start -a X --es note 'unterminated", "sh -c 'am start -a X'")
            .forEach { fails { SearchShellLaunchPolicy.parse(it) } }
    }
    private class FakeProcess(private val running: Boolean, private val output: String = "", private val code: Int = 0) : Process() {
        val destroyed = AtomicBoolean()
        override fun getOutputStream() = ByteArrayOutputStream()
        override fun getInputStream() = ByteArrayInputStream(output.toByteArray())
        override fun getErrorStream() = ByteArrayInputStream(byteArrayOf())
        override fun waitFor() = code
        override fun exitValue(): Int { if (running && !destroyed.get()) throw IllegalThreadStateException(); return code }
        override fun destroy() { destroyed.set(true) }
    }
    @Test fun executorTimeoutCancelsBoundedProcessWithoutClaimingTargetCompletion() {
        val process = FakeProcess(true)
        val result = worker { SearchShellExecutor.run(SearchShellLaunchPolicy.parse("am start -a com.example.OPEN"), 30) { process } }
        assertEquals("timeout", result.status); assertTrue(process.destroyed.get()); fails { result.requireAccepted() }
    }
    @Test fun executorRejectsOverflowAndExitZeroErrorOutput() {
        val spec = SearchShellLaunchPolicy.parse("am start -a com.example.OPEN")
        val overflow = worker { SearchShellExecutor.run(spec) { FakeProcess(false, "x".repeat(5000)) } }
        assertEquals("overflow", overflow.status)
        val error = worker { SearchShellExecutor.run(spec) { FakeProcess(false, "Error: Activity not started") } }
        fails { error.requireAccepted() }
        assertTrue(worker { SearchShellExecutor.run(spec) { FakeProcess(false, "Starting: Intent") }.requireAccepted() }.contains("不代表目标功能已完成"))
    }
    @Test fun executorRejectsMainThreadBeforeCreatingProcessAndHonorsPreCancellation() {
        assertEquals(Looper.getMainLooper(), Looper.myLooper())
        var started = false
        try { SearchShellExecutor.run(SearchShellLaunchPolicy.parse("am start -a X")) { started = true; FakeProcess(false) }; fail("main") }
        catch (_: IllegalStateException) {}
        assertFalse(started)
        val cancelled = worker { Thread.currentThread().interrupt(); SearchShellExecutor.run(SearchShellLaunchPolicy.parse("am start -a X")) { started = true; FakeProcess(false) } }
        assertEquals("cancelled", cancelled.status); assertFalse(started)
    }
    private fun evo(vararg rows: JSONObject) = JSONObject().put("version", 3).put("search", JSONArray()).put("shortcut", JSONArray(rows.toList()))
    @Test fun evoPreviewIsNonExecutingDisabledAndDeduplicatedByTargetNotFeature() {
        val row = JSONObject().put("name", "Example").put("pkgName", "com.example.app").put("state", 97).put("feature", "one")
            .put("intentUri", "#Intent;action=com.example.OPEN;component=com.example.app/.Entry;S.mode=scan;end").put("icon", "saveIcon-example")
        val duplicate = JSONObject(row.toString()).put("feature", "two").put("name", "Other name")
        val preview = SearchAdvancedActionImport.preview(evo(row, duplicate).toString(), NativeRouteStore.defaults())
        assertEquals(2, preview.rows.size); assertNotNull(preview.rows[0].rule); assertFalse(preview.rows[0].rule!!.enabled)
        assertTrue(preview.rows[1].duplicate); assertNull(preview.rows[1].rule)
        assertTrue(preview.rows[0].notes.any { "图标" in it })
        assertEquals("intent", preview.rows[0].rule!!.actionType)
    }
    @Test fun evoUnsupportedAuxiliaryFieldsRemainVisibleAndShellNeverAutoElevates() {
        val ambiguous = JSONObject().put("name", "Ambiguous").put("externUrl", "#Intent;action=X;end").put("intentUri", "https://example.org")
        val shell = JSONObject().put("name", "Launch").put("intentUri", "shell am start -n com.example.app/.Entry")
        val result = SearchAdvancedActionImport.preview(evo(ambiguous, shell).toString(), NativeRouteStore.defaults())
        assertNull(result.rows[0].rule); assertTrue(result.rows[0].reason!!.contains("externUrl"))
        assertFalse(result.rows[1].rule!!.shellLaunch!!.root)
    }
    @Test fun evoClassifiesKeywordTemplatesBySourceAndBinding() {
        fun row(url: String, pkg: String = "") = JSONObject().put("name", "搜索").put("url", url).put("pkgName", pkg)
        val web = "https://example.org/search?q=%q"
        val app = "sample://search?q=%s"
        val rows = JSONArray().put(row(web)).put(row(web, "org.example.browser")).put(row(web, "org.example.store"))
            .put(row(app, "org.example.app")).put(row(app, "org.example.app")).put(row(app))
            .put(row("market://details?id=%s", "org.example.store")).put(row("sample://%s/path", "org.example.app"))
        val shortcut = JSONObject().put("name", "直达").put("pkgName", "org.example.app")
            .put("intentUri", "sample://search?q={query}")
        val root = JSONObject().put("version", 3).put("search", rows).put("shortcut", JSONArray().put(shortcut))
        val values = SearchAdvancedActionImport.preview(root.toString(), emptyList()) { it == "org.example.browser" }.rows
        assertEquals(listOf("url", "url", "app_search", "app_search"), values.take(4).map { it.rule!!.actionType })
        assertEquals("org.example.browser", values[1].rule!!.packageName)
        assertEquals("https://example.org/search?q={query}", values[2].rule!!.urlTemplate)
        assertTrue(values[4].duplicate)
        for (unsupported in values.subList(5, 8)) assertNull(unsupported.rule)
        assertEquals("intent", values[8].rule!!.actionType)
        assertFalse(values[8].rule!!.acceptsQuery)
    }
    @Test fun malformedJsonEscapeDoesNotBecomeADifferentCommand() {
        fails { SearchAdvancedActionImport.preview("""{"version":3,"shortcut":[{"name":"Example","intentUri":"https://example.org/\q"}]}""", NativeRouteStore.defaults()) }
        val escaped = evo(JSONObject().put("name", "Example").put("intentUri", "am start -a X --es value 'a\\b'"))
        assertEquals("a\\b", SearchAdvancedActionImport.preview(escaped.toString(), NativeRouteStore.defaults()).rows.single().rule!!.shellLaunch!!.argv.last())
    }
    @Test fun importMergeRequiresSelectionKeepsCurrentAndRoundTripsNativeAdvancedRules() {
        val old = NativeRouteStore.defaults(); val value = rule(spec())
        val preview = SearchAdvancedActionImport.preview(NativeRouteStore.encode(listOf(value)), old)
        assertEquals(value, preview.rows.single().rule)
        assertEquals(old + value, SearchAdvancedActionImport.merge(old, listOf(value)))
        fails { SearchAdvancedActionImport.merge(old, emptyList()) }
        assertTrue(SearchAdvancedActionImport.preview(NativeRouteStore.encode(listOf(value)), old + value).rows.single().duplicate)
    }
    @Test fun largeEvoFileCanBePreviewedBeforeSelectingRulesWithinRemainingCapacity() {
        val current = NativeRouteStore.defaults()
        val remaining = SearchRuleLimits.COUNT - current.size
        val rows = (0..remaining).map { JSONObject().put("name", "Example $it").put("intentUri", "sample://open/$it") }
        val preview = SearchAdvancedActionImport.preview(evo(*rows.toTypedArray()).toString(), current)
        val rules = preview.rows.map { requireNotNull(it.rule) }
        assertEquals(remaining + 1, rules.size)
        fails { SearchAdvancedActionImport.merge(current, rules) }
        assertEquals(SearchRuleLimits.COUNT, SearchAdvancedActionImport.merge(current, rules.take(remaining)).size)
    }
}
