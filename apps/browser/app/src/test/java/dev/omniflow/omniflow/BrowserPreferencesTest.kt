package dev.omniflow.omniflow

import android.content.Context
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(org.robolectric.RobolectricTestRunner::class)
@Config(sdk = [33])
class BrowserPreferencesTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Before fun clear() {
        context.getSharedPreferences(BrowserPreferences.PREFS, Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test fun valuesSurviveNewOwnerAndResetDoesNotClearOtherStores() {
        val bookmarks = context.getSharedPreferences("omniflow_browser_bookmarks_v1", Context.MODE_PRIVATE)
        bookmarks.edit().putString("items", "preserved").commit()
        val values = BrowserPreferences.Values(defaultEngine = "duckduckgo", homepageUrl = "example.org/start?a=1",
            restoreSession = false, showRecent = false, recordHistory = false, theme = "dark")
        BrowserPreferences(context).save(values)
        val reloaded = BrowserPreferences(context)
        assertEquals(values.copy(homepageUrl = "https://example.org/start?a=1"), reloaded.read())
        reloaded.reset()
        assertEquals(BrowserPreferences.Values(), BrowserPreferences(context).read())
        assertEquals("preserved", bookmarks.getString("items", null))
        bookmarks.edit().clear().commit()
    }

    @Test fun invalidPreferencesNeverPartiallyOverwriteExistingSettings() {
        val store = BrowserPreferences(context)
        val original = BrowserPreferences.Values(defaultEngine = "baidu", theme = "light")
        store.save(original)
        for (invalid in listOf(
            original.copy(defaultEngine = "untrusted", showRecent = false),
            original.copy(theme = "sepia", restoreSession = false),
            original.copy(homepageUrl = "javascript:alert(1)", recordHistory = false),
            original.copy(homepageUrl = "https://user:password@example.org/"),
            original.copy(homepageUrl = "https://example.org:99999/"),
            original.copy(homepageUrl = "https://example.org/" + "x".repeat(16_384)),
        )) {
            assertThrows(IllegalArgumentException::class.java) { store.save(invalid) }
            assertEquals(original, BrowserPreferences(context).read())
        }
    }

    @Test fun homepageNormalizationDoesNotTreatKeywordsAsSearchOrStripQueries() {
        assertEquals(BrowserUrlPolicy.BLANK, BrowserPreferences.normalizeHomepage("  "))
        assertEquals(BrowserUrlPolicy.BLANK, BrowserPreferences.normalizeHomepage("about:blank"))
        assertEquals("https://example.org/?token=a%2Fb", BrowserPreferences.normalizeHomepage("example.org/?token=a%2Fb"))
        assertNull(BrowserPreferences.normalizeHomepage("hello world"))
        assertNull(BrowserPreferences.normalizeHomepage("file:///secret"))
        assertNull(BrowserPreferences.normalizeHomepage("https://example.org/\nnext"))
    }

    @Test fun paletteUsesExplicitPreferenceAndCanReturnToSystem() {
        val store = BrowserPreferences(context)
        store.save(store.read().copy(theme = "dark"))
        assertTrue(OmniPalette.current(context).dark)
        store.save(store.read().copy(theme = "light"))
        assertFalse(OmniPalette.current(context).dark)
        store.reset()
        val system = context.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        assertEquals(system, OmniPalette.current(context).dark)
    }

    @Test fun unknownOrMalformedSavedValuesFallBackWithoutCrashingOrRewriting() {
        val prefs = context.getSharedPreferences(BrowserPreferences.PREFS, Context.MODE_PRIVATE)
        prefs.edit().putString("defaultEngine", "removed").putString("theme", "invalid")
            .putString("homepageUrl", "content://provider/private").putString("restoreSession", "wrong-type").commit()
        assertEquals(BrowserPreferences.Values(), BrowserPreferences(context).read())
        assertEquals("removed", prefs.getString("defaultEngine", null))
    }
}
