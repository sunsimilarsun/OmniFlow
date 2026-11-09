package dev.omniflow.omniflow

import android.content.Context
import android.content.ContextWrapper
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SearchImportedShortcutRegistryTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val preferences get() = app.getSharedPreferences("search_app_shortcut_candidates_v1", Context.MODE_PRIVATE)
    private fun entry(id: String = "example-scan", uri: String = "example://scan?fixed=A%20B&value=%E4%B8%AD%E6%96%87") =
        SearchImportedShortcutRegistry.Entry(id, "示例扫一扫", "org.example.target", uri)
    private fun json(vararg entries: SearchImportedShortcutRegistry.Entry) = JSONObject()
        .put("schemaVersion", 1).put("shortcuts", JSONArray(entries.map {
            JSONObject().put("id", it.id).put("name", it.name).put("packageName", it.packageName).put("uri", it.uri)
        })).toString()

    @Before fun resetCandidates() {
        check(preferences.edit().clear().commit())
        SearchImportedShortcutRegistry.load(app)
    }

    @Test fun fixedLinksKeepTheirExactUriAndDoNotAcceptSearchInput() {
        val entry = SearchImportedShortcutRegistry.parse(json(entry())).single()
        val rule = SearchImportedShortcutRegistry.toRule(entry)
        assertEquals("specifiedApp", rule.mode)
        assertEquals("deepLink", rule.actionType)
        assertEquals(entry.packageName, rule.packageName)
        assertNull(rule.targetClass)
        assertFalse(rule.showInDock)
        assertFalse(rule.acceptsQuery)
        assertFalse(rule.needsShortcutInput)
        assertEquals(entry.uri, NativeRouteStore.resolve("different query", rule, listOf(rule), false).url)
        assertNotEquals(entry.id, rule.id)
        assertNotEquals(rule.id, SearchImportedShortcutRegistry.toRule(entry).id)
        assertTrue(SearchImportedShortcutRegistry.parse(json()).isEmpty())
    }

    @Test fun rejectsExtraAuthorityFieldsWrongTypesAndNonFixedUnsafeUris() {
        val valid = json(entry())
        val invalid = mutableListOf<String>()
        for (field in listOf("enabled", "verified", "targetClass", "intentAction", "extras", "alias")) {
            invalid += JSONObject(valid).apply { getJSONArray("shortcuts").getJSONObject(0).put(field, true) }.toString()
        }
        invalid += JSONObject(valid).put("schemaVersion", "1").toString()
        invalid += JSONObject(valid).put("schemaVersion", 2).toString()
        invalid += JSONObject(valid).put("rules", JSONArray()).toString()
        invalid += JSONObject(valid).apply { getJSONArray("shortcuts").getJSONObject(0).put("uri", 17) }.toString()
        invalid += JSONObject(valid).apply { getJSONArray("shortcuts").getJSONObject(0).remove("name") }.toString()
        for (uri in listOf("example://search?q={query}", "example://{target}", "example://scan?q=%7Bquery%7D",
            "javascript:alert(1)", "intent://scan#Intent;end", "file:///private/data", "content://private/data",
            "https://user:password@example.org/scan", "example://scan?access_token=secret")) invalid += json(entry(uri = uri))
        for (raw in invalid) assertThrows(Exception::class.java) { SearchImportedShortcutRegistry.parse(raw) }
    }

    @Test fun rejectsDuplicateIdentityOrTargetAndBoundsTheJsonBeforeParsing() {
        val first = entry()
        for (raw in listOf(json(first, first.copy(uri = "example://other")), json(first, first.copy(id = "another-id")),
            json(first.copy(packageName = "invalid")), json(first.copy(name = " ")),
            json(first.copy(id = "Bad ID")), json(first) + " {}", "{\"shortcuts\":" + "[".repeat(21) + "0" + "]".repeat(21) + "}",
            " ".repeat(128 * 1024 + 1), json(*(0..64).map { entry("entry-$it", "example://action/$it") }.toTypedArray()))) {
            assertThrows(Exception::class.java) { SearchImportedShortcutRegistry.parse(raw) }
        }
    }

    @Test fun importingCandidatesDoesNotCreateSavedRoutesOrChangeTheirPreferences() {
        val saved = NativeRouteStore.defaults().first().copy(name = "我的搜索", alias = "mine", showInDock = false)
        NativeRouteStore.save(app, listOf(saved))
        val routePrefs = app.getSharedPreferences("search_rules_v1", Context.MODE_PRIVATE)
        val before = routePrefs.all.toMap()
        val raw = " \n" + json(entry()) + "\n"
        val expected = SearchImportedShortcutRegistry.load(app)
        assertEquals(1, SearchImportedShortcutRegistry.replaceCustom(app, raw, expected))
        assertEquals(raw, SearchImportedShortcutRegistry.exportCustom(app))
        assertEquals(listOf(entry()), SearchImportedShortcutRegistry.load(app).entries)
        assertEquals(before, routePrefs.all)
        assertEquals(listOf(saved), NativeRouteStore.loadAll(app))
    }

    @Test fun replacementsInvalidateOldSnapshotsEvenWhenRawTextIsUnchanged() {
        val empty = SearchImportedShortcutRegistry.load(app)
        val raw = json(entry())
        SearchImportedShortcutRegistry.replaceCustom(app, raw, empty)
        val first = SearchImportedShortcutRegistry.load(app)
        assertFalse(SearchImportedShortcutRegistry.isCurrent(empty))
        assertTrue(SearchImportedShortcutRegistry.isCurrent(first))
        SearchImportedShortcutRegistry.replaceCustom(app, raw, first)
        val second = SearchImportedShortcutRegistry.load(app)
        assertNotEquals(first.revision, second.revision)
        assertFalse(SearchImportedShortcutRegistry.isCurrent(first))
        assertTrue(SearchImportedShortcutRegistry.isCurrent(second))
        assertThrows(Exception::class.java) { SearchImportedShortcutRegistry.replaceCustom(app, json(), first) }
        assertEquals(raw, SearchImportedShortcutRegistry.exportCustom(app))
        assertTrue(SearchImportedShortcutRegistry.isCurrent(second))
        SearchImportedShortcutRegistry.replaceCustom(app, json(), second)
        assertFalse(SearchImportedShortcutRegistry.isCurrent(second))
        assertTrue(SearchImportedShortcutRegistry.load(app).entries.isEmpty())
    }

    @Test fun exactCandidateIdentityIsRecheckedAfterReplacement() {
        val old = entry()
        SearchImportedShortcutRegistry.replaceCustom(app, json(old))
        val first = SearchImportedShortcutRegistry.requireCurrent(app, old)
        val updated = old.copy(uri = "example://changed", name = "新的名称")
        SearchImportedShortcutRegistry.replaceCustom(app, json(updated), first)
        assertThrows(Exception::class.java) { SearchImportedShortcutRegistry.requireCurrent(app, old) }
        assertEquals(listOf(updated), SearchImportedShortcutRegistry.requireCurrent(app, updated).entries)
        assertFalse(SearchImportedShortcutRegistry.isCurrent(first))
    }

    @Test fun invalidImportAndSelfTargetLeaveThePreviousLibraryUntouched() {
        val raw = json(entry())
        SearchImportedShortcutRegistry.replaceCustom(app, raw)
        val before = preferences.all.toMap()
        val snapshot = SearchImportedShortcutRegistry.load(app)
        assertThrows(Exception::class.java) { SearchImportedShortcutRegistry.replaceCustom(app, json(entry(uri = "file:///bad")), snapshot) }
        val self = entry().copy(packageName = app.packageName)
        assertEquals(self, SearchImportedShortcutRegistry.parse(json(self)).single()) // Pure parser has no app context.
        assertThrows(Exception::class.java) { SearchImportedShortcutRegistry.replaceCustom(app, json(self), snapshot) }
        assertEquals(before, preferences.all)
        assertTrue(SearchImportedShortcutRegistry.isCurrent(snapshot))
    }

    @Test fun corruptStoredJsonStaysExportableAndCannotBeSilentlyReplacedWithEmpty() {
        SearchImportedShortcutRegistry.replaceCustom(app, json(entry()))
        val snapshot = SearchImportedShortcutRegistry.load(app)
        val damaged = "{\"schemaVersion\":1,\"shortcuts\":["
        check(preferences.edit().putString("candidates", damaged).commit())
        assertThrows(Exception::class.java) { SearchImportedShortcutRegistry.load(app) }
        assertFalse(SearchImportedShortcutRegistry.isCurrent(snapshot))
        assertEquals(damaged, SearchImportedShortcutRegistry.exportCustom(app))
        assertThrows(Exception::class.java) { SearchImportedShortcutRegistry.replaceCustom(app, json()) }
        assertEquals(damaged, SearchImportedShortcutRegistry.exportCustom(app))
    }

    @Test fun storedSelfTargetIsRejectedAndSnapshotsDoNotCrossStorageIdentity() {
        SearchImportedShortcutRegistry.replaceCustom(app, json(entry()))
        val original = SearchImportedShortcutRegistry.load(app)
        val other = object : ContextWrapper(app) { override fun getPackageName() = "org.example.otherhost" }
        val changedIdentity = SearchImportedShortcutRegistry.load(other)
        assertNotEquals(original.identity, changedIdentity.identity)
        assertFalse(SearchImportedShortcutRegistry.isCurrent(original))
        assertTrue(SearchImportedShortcutRegistry.isCurrent(changedIdentity))
        val selfRaw = json(entry().copy(packageName = app.packageName))
        check(preferences.edit().putString("candidates", selfRaw).commit())
        assertThrows(Exception::class.java) { SearchImportedShortcutRegistry.load(app) }
        assertFalse(SearchImportedShortcutRegistry.isCurrent(changedIdentity))
        assertEquals(selfRaw, SearchImportedShortcutRegistry.exportCustom(app))
    }
}
