package dev.omniflow.omniflow

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** SharedPreferences and persistence tests, not real WebView restoration. */
@RunWith(org.robolectric.RobolectricTestRunner::class)
@Config(sdk = [33])
class BrowserSessionStoreTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val prefs get() = context.getSharedPreferences(BrowserSessionStore.PREFERENCES, Context.MODE_PRIVATE)
    private fun store() = BrowserSessionStore(context)
    private fun page(index: Int = 0) = BrowserSessionStore.Tab("https://example.org/$index?signature=a%2Bb&x=1", "Page $index")

    @Before fun reset() { prefs.edit().clear().commit() }

    @Test fun coldStartRestoresAllTabsActiveIndexAndExactSignedAddress() {
        val original = listOf(page(), BrowserSessionStore.Tab(BrowserUrlPolicy.BLANK, "首页"), page(2))
        store().save(original, 2)
        val restored = store().load()!!
        assertEquals(original, restored.tabs)
        assertEquals(2, restored.activeIndex)
        assertFalse(restored.wasActive)
        assertEquals("https://example.org/0?signature=a%2Bb&x=1", restored.tabs.first().url)
        val raw = JSONObject(prefs.getString(BrowserSessionStore.SESSION, null)!!)
        assertEquals(setOf("version", "activeIndex", "tabs"), raw.keys().asSequence().toSet())
        assertEquals(setOf("url", "title"), raw.getJSONArray("tabs").getJSONObject(0).keys().asSequence().toSet())
    }

    @Test fun markerSurvivesPageSavesAndOnlyExplicitNormalExitClearsIt() {
        val first = store()
        first.save(listOf(page()), 0)
        first.markActive(true)
        first.save(listOf(page(), page(1)), 1)
        repeat(3) { assertTrue(store().load()!!.wasActive) }
        val next = store()
        next.markActive(false)
        assertFalse(store().load()!!.wasActive)
        assertEquals(1, store().load()!!.activeIndex)
    }

    @Test fun firstForegroundMarkerBeforeInitialSaveIsPreserved() {
        val session = store()
        assertNull(session.load())
        assertNull(session.loadError)
        session.markActive(true)
        assertNull(session.load())
        session.save(listOf(page()), 0)
        assertTrue(store().load()!!.wasActive)
    }

    @Test fun eighthTabAndLongestAddressArePreservedWithoutTruncation() {
        val prefix = "https://example.org/?signature="
        val longest = prefix + "a".repeat(BrowserUrlPolicy.MAX_URL_LENGTH - prefix.length)
        val original = (0..7).map { index -> if (index == 7) BrowserSessionStore.Tab(longest, "x".repeat(350)) else page(index) }
        store().save(original, 7)
        val loaded = store().load()!!
        assertEquals(8, loaded.tabs.size)
        assertEquals(longest, loaded.tabs.last().url)
        assertEquals(300, loaded.tabs.last().title.length)
    }

    @Test fun invalidNewSessionNeverReplacesPreviousValidData() {
        val session = store()
        session.save(listOf(page()), 0)
        session.markActive(true)
        val previous = prefs.all.toMap()
        val invalid = listOf("", "example.org", "javascript:alert(1)", "file:///private/data",
            "https://user:secret@example.org/", "https://example.org:99999/", "https://example.org/a b",
            " https://example.org/", "https://example.org/\u0000", "https://example.org/" + "x".repeat(16384))
        for (url in invalid) {
            assertTrue(url, runCatching { session.save(listOf(BrowserSessionStore.Tab(url, "Bad")), 0) }.isFailure)
            assertEquals(previous, prefs.all)
        }
        assertTrue(runCatching { session.save(emptyList(), 0) }.isFailure)
        assertTrue(runCatching { session.save((0..8).map(::page), 0) }.isFailure)
        assertTrue(runCatching { session.save(listOf(page()), -1) }.isFailure)
        assertTrue(runCatching { session.save(listOf(page()), 1) }.isFailure)
        assertEquals(previous, prefs.all)
    }

    @Test fun corruptOrFutureDataCannotBeOverwrittenBySaveOrMarker() {
        val valid = JSONObject().put("version", 1).put("activeIndex", 0)
            .put("tabs", JSONArray().put(JSONObject().put("url", page().url).put("title", "Page"))).toString()
        val badValues = listOf("{broken", JSONObject(valid).put("version", 2).toString(),
            JSONObject(valid).put("activeIndex", 1).toString(), JSONObject(valid).put("activeIndex", "0").toString(),
            JSONObject(valid).put("tabs", JSONArray()).toString(), "x".repeat(BrowserSessionStore.MAX_JSON_CHARS + 1))
        for (raw in badValues) {
            prefs.edit().putString(BrowserSessionStore.SESSION, raw).putBoolean(BrowserSessionStore.ACTIVE, true).commit()
            val session = store()
            assertNull(session.load())
            assertNotNull(session.loadError)
            assertTrue(runCatching { session.save(listOf(page()), 0) }.isFailure)
            assertTrue(runCatching { session.markActive(false) }.isFailure)
            assertEquals(raw, prefs.getString(BrowserSessionStore.SESSION, null))
            assertTrue(prefs.getBoolean(BrowserSessionStore.ACTIVE, false))
        }
    }

    @Test fun malformedTabAndPreferenceTypesAreProtected() {
        val session = store()
        session.save(listOf(page()), 0)
        val root = JSONObject(prefs.getString(BrowserSessionStore.SESSION, null)!!)
        root.getJSONArray("tabs").getJSONObject(0).put("url", "content://private/file")
        prefs.edit().putString(BrowserSessionStore.SESSION, root.toString()).commit()
        assertNull(session.load())
        assertNotNull(session.loadError)
        assertTrue(runCatching { session.save(listOf(page(1)), 0) }.isFailure)
        session.clear()
        session.save(listOf(page()), 0)
        val original = prefs.getString(BrowserSessionStore.SESSION, null)
        prefs.edit().putString(BrowserSessionStore.ACTIVE, "not a Boolean").commit()
        assertNull(session.load())
        assertTrue(runCatching { session.markActive(false) }.isFailure)
        assertEquals(original, prefs.getString(BrowserSessionStore.SESSION, null))
        prefs.edit().putInt(BrowserSessionStore.SESSION, 42).remove(BrowserSessionStore.ACTIVE).commit()
        assertNull(session.load())
        assertTrue(runCatching { session.save(listOf(page()), 0) }.isFailure)
        assertEquals(42, prefs.getInt(BrowserSessionStore.SESSION, -1))
    }

    @Test fun explicitClearDiscardsBrokenSessionAndCrashMarkerThenAllowsSaving() {
        prefs.edit().putString(BrowserSessionStore.SESSION, "broken").putBoolean(BrowserSessionStore.ACTIVE, true).commit()
        val session = store()
        assertNull(session.load())
        assertNotNull(session.loadError)
        session.clear()
        assertNull(session.load())
        assertNull(session.loadError)
        assertFalse(prefs.contains(BrowserSessionStore.SESSION))
        assertFalse(prefs.contains(BrowserSessionStore.ACTIVE))
        session.save(listOf(page(1)), 0)
        assertEquals(page(1), store().load()!!.tabs.single())
        assertFalse(store().load()!!.wasActive)
    }

    @Test fun snapshotsAreImmutableAndExternalRepairInvalidatesCachedError() {
        val session = store()
        session.save(listOf(page()), 0)
        val raw = prefs.getString(BrowserSessionStore.SESSION, null)
        val snapshot = session.load()!!
        assertTrue(runCatching { (snapshot.tabs as MutableList<BrowserSessionStore.Tab>).clear() }.isFailure)
        prefs.edit().putString(BrowserSessionStore.SESSION, "bad").commit()
        assertNull(session.load())
        assertNotNull(session.loadError)
        prefs.edit().putString(BrowserSessionStore.SESSION, raw).commit()
        assertEquals(snapshot, session.load())
        assertNull(session.loadError)
    }
}
