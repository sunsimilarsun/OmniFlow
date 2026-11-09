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
    @Test fun repeatedManualMediaChecksShareOnePendingDomInspection() {
        val gate = BrowserDomScanGate()
        val first = gate.request(false)!!
        repeat(20) { assertNull(gate.request(true)) }
        assertEquals(true, gate.complete(first))
        assertNull(gate.complete(first))
        val next = gate.request(false)!!
        assertNotEquals(first, next)
        assertEquals(false, gate.complete(next))
    }
    @Test fun navigationCannotLetOldDomCompletionReleaseTheNewInspection() {
        val gate = BrowserDomScanGate()
        val old = gate.request(true)!!
        gate.invalidate()
        val current = gate.request(false)!!
        assertNull(gate.complete(old))
        assertNull(gate.request(true))
        assertEquals(true, gate.complete(current))
    }
    @Test fun backgroundingCancelsPanelPresentationWithoutQueueingAnotherDomScan() {
        val gate = BrowserDomScanGate()
        val current = gate.request(true)!!
        gate.cancelPanelRequest()
        assertNull(gate.request(false))
        assertEquals(false, gate.complete(current))
        assertNotNull(gate.request(true))
    }
    @Test fun middlePageAndDisabledContentGesturesNeedNoDomRoundTrip() {
        val normal = BrowserGestureSettings()
        assertFalse(BrowserGesturePolicy.needsDomInspection(false, false, false, normal))
        assertTrue(BrowserGesturePolicy.needsDomInspection(true, false, false, normal))
        assertTrue(BrowserGesturePolicy.needsDomInspection(false, true, false, normal))
        assertFalse(BrowserGesturePolicy.needsDomInspection(true, true, true,
            normal.copy(down = "none", right = "none", left = "none")))
        // The up gesture starts on the native footer and never asks the page to classify a DOM node.
        assertEquals("bar_menu", BrowserGesturePolicy.classify(0f, -100f, true, false, false, false, false, normal))
    }
    @Test fun addressBarDirectionsUseClearAxesAndIgnorePageGestureChoices() {
        val disabledPageGestures = BrowserGestureSettings(down="none",left="none",right="none",up="none")
        assertEquals("bar_back", BrowserGesturePolicy.classify(90f, 8f, true, false, false, false, false, disabledPageGestures))
        assertEquals("bar_forward", BrowserGesturePolicy.addressBarDirection(-90f, 8f, 64))
        assertEquals("bar_menu", BrowserGesturePolicy.addressBarDirection(8f, -90f, 64))
        assertNull(BrowserGesturePolicy.addressBarDirection(40f, 0f, 64))
        assertNull(BrowserGesturePolicy.addressBarDirection(70f, 65f, 64))
        assertNull(BrowserGesturePolicy.addressBarDirection(0f, 90f, 64))
    }
    @Test fun rendererRecoveryRestoresHiddenNavigationWithoutDismissingTypedSearch() {
        val hidden = BrowserUiState().scrolled(25, false)
        assertTrue(hidden.chromeHidden)
        assertFalse(hidden.revealChrome().chromeHidden)
        val searching = hidden.openSearch(false)
        assertTrue(searching.revealChrome().search)
        assertFalse(searching.revealChrome().chromeHidden)
    }
}
