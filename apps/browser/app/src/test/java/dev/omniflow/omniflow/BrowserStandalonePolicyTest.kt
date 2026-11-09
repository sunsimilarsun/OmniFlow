package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test

class BrowserStandalonePolicyTest {
    @Test fun addressAndChineseSearchAreIndependentOfSearchApk() {
        assertEquals("https://example.com/path?a=1&b=2", BrowserSearchPolicy.resolve("example.com/path?a=1&b=2"))
        assertEquals("http://127.0.0.1:8765/", BrowserSearchPolicy.resolve("http://127.0.0.1:8765/"))
        val url = BrowserSearchPolicy.resolve("函数 单调性", "baidu")!!
        assertTrue(url.startsWith("https://www.baidu.com/s?wd="))
        assertTrue(url.contains("+"))
        assertEquals("about:blank", BrowserSearchPolicy.resolve("about:blank"))
    }
    @Test fun hostileSchemesAndCredentialsDoNotBecomeNetworkSearch() {
        for (value in listOf("javascript:alert(1)", "file:///sdcard/secret", "content://private/item",
            "intent://target", "data:text/html,hello", "https://user:password@example.org/x",
            "https://example.org:99999/", "https://bad host/", "hello\u0000world")) {
            assertNull(value, BrowserSearchPolicy.resolve(value))
        }
        assertNull(BrowserSearchPolicy.resolve("plain search", "missing-engine"))
    }
    @Test fun permissionsBindSecureTopLevelOriginAndPort() {
        assertTrue(BrowserSitePolicy.canRequest("https://EXAMPLE.org:443/", "https://example.org/a?q=1"))
        assertFalse(BrowserSitePolicy.canRequest("https://example.org", "https://other.example.org"))
        assertFalse(BrowserSitePolicy.canRequest("https://example.org:444", "https://example.org"))
        assertFalse(BrowserSitePolicy.canRequest("http://example.org", "http://example.org"))
        assertFalse(BrowserSitePolicy.canRequest("https://user:secret@example.org", "https://example.org"))
        assertFalse(BrowserSitePolicy.canRequest("https://example.org", null))
    }
    @Test fun drmAndUnknownWebPermissionsAreNeverGranted() {
        assertEquals(listOf(BrowserSitePolicy.VIDEO), BrowserSitePolicy.allowedResources(arrayOf(
            BrowserSitePolicy.VIDEO, "android.webkit.resource.PROTECTED_MEDIA_ID", "future.privileged.resource")))
    }
    @Test fun userscriptMetadataAndExcludesDriveActualMatching() {
        val code = """
            // ==UserScript==
            // @name Local test
            // @match https://*.example.org/*
            // @exclude https://private.example.org/*
            // @run-at document-idle
            // @grant none
            // ==/UserScript==
            document.title = 'test';
        """.trimIndent()
        val imported = BrowserUserScriptRules.importSource(code)
        assertEquals("document-idle", imported.runAt)
        val entry = BrowserUserScriptRules.Entry(name = imported.name, matches = imported.matches,
            excludes = imported.excludes, runAt = imported.runAt, source = code)
        assertNull(BrowserUserScriptRules.validate(entry))
        assertFalse(BrowserUserScriptRules.applies(entry, "https://news.example.org/story", emptySet()))
        val enabled = entry.copy(enabled = true)
        assertTrue(BrowserUserScriptRules.applies(enabled, "https://news.example.org/story", emptySet()))
        assertFalse(BrowserUserScriptRules.applies(enabled, "https://private.example.org/story", emptySet()))
        assertFalse(BrowserUserScriptRules.applies(enabled, "http://news.example.org/story", emptySet()))
        assertFalse(BrowserUserScriptRules.applies(enabled, "https://news.example.org/story", setOf("news.example.org")))
        assertTrue(BrowserUserScriptRules.documentStartOrigins(enabled).isEmpty())
    }
    @Test fun userscriptsRejectPrivilegedMetadataAndInvalidRunAt() {
        val code = "// ==UserScript==\n// @require https://evil.example/a.js\n// @grant GM_xmlhttpRequest\n// ==/UserScript==\n1;"
        assertEquals(2, BrowserUserScriptRules.compatibilityIssues(code).size)
        val entry = BrowserUserScriptRules.Entry(name = "bad", matches = listOf("https://example.org/*"),
            runAt = "background", source = code, enabled = true)
        assertNotNull(BrowserUserScriptRules.validate(entry))
        assertFalse(BrowserUserScriptRules.applies(entry, "https://example.org/a", emptySet()))
        assertEquals(setOf("https://example.org"), BrowserUserScriptRules.documentStartOrigins(entry.copy(runAt = "document-start")))
    }
    @Test fun browserChromeBackAndGesturesPreserveWebInteraction() {
        val state = BrowserUiState().openSearch(true)
        assertTrue(state.back()!!.search)
        assertFalse(state.back()!!.back()!!.search)
        assertNull(BrowserUiState().back())
        assertNull(BrowserGesturePolicy.classify(100f, 0f, false, true, true, false, false, BrowserGestureSettings()))
        assertEquals("right", BrowserGesturePolicy.classify(100f, 0f, false, true, true, false, true, BrowserGestureSettings()))
    }
}
