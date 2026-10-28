package dev.omniflow.omniflow

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

class BrowserAbpRulesTest {
    private fun parsed(vararg rules: String): BrowserAbpRules.Compiled {
        val result = BrowserAbpRules.compile(rules.joinToString("\n"))
        assertEquals(null, result.fatalError)
        return result.compiled
    }

    @Test fun hostBoundaryAndMainDocument() {
        val rules = parsed("||ads.example.com^")
        assertEquals(BrowserAbpRules.Decision.BLOCK,
            rules.decide("https://news.example.net", "https://ads.example.com/slot.js", false))
        assertEquals(BrowserAbpRules.Decision.BLOCK,
            rules.decide("https://news.example.net", "https://sub.ads.example.com/slot.js", false))
        assertEquals(BrowserAbpRules.Decision.NONE,
            rules.decide("https://news.example.net", "https://notads.example.com/slot.js", false))
        assertEquals(BrowserAbpRules.Decision.NONE,
            rules.decide("https://news.example.net", "https://ads.example.com/", true))
    }

    @Test fun exceptionsOutrankBlockingIndependentOfOrdering() {
        val list = parsed("@@||ads.example.com/needed.js", "||ads.example.com^")
        assertEquals(BrowserAbpRules.Decision.ALLOW,
            list.decide("https://example.org", "https://ads.example.com/needed.js", false))
        assertEquals(BrowserAbpRules.Decision.BLOCK,
            list.decide("https://example.org", "https://ads.example.com/other.js", false))
    }

    @Test fun siteDomainIncludeAndExclude() {
        val list = parsed("||ads.example.com^\$domain=news.site|~shop.news.site")
        assertEquals(BrowserAbpRules.Decision.BLOCK,
            list.decide("https://news.site/article", "https://ads.example.com/ad", false))
        assertEquals(BrowserAbpRules.Decision.NONE,
            list.decide("https://shop.news.site", "https://ads.example.com/ad", false))
        assertEquals(BrowserAbpRules.Decision.NONE,
            list.decide("https://different.site", "https://ads.example.com/ad", false))
    }

    @Test fun thirdPartyAndOwnDomain() {
        val list = parsed("||ads.third.test^\$third-party")
        assertEquals(BrowserAbpRules.Decision.BLOCK,
            list.decide("https://portal.other.test", "https://ads.third.test/ad.js", false))
        assertEquals(BrowserAbpRules.Decision.NONE,
            list.decide("https://ads.third.test", "https://ads.third.test/ad.js", false))
    }

    @Test fun unrelatedCoUkDomainsAreThirdParty() {
        val rules = parsed("||ads.shop.co.uk^\$third-party")
        assertEquals(BrowserAbpRules.Decision.BLOCK,
            rules.decide("https://news.co.uk/article",
                "https://ads.shop.co.uk/track.js", false))
        assertEquals(BrowserAbpRules.Decision.NONE,
            rules.decide("https://shop.co.uk",
                "https://ads.shop.co.uk/track.js", false))
        assertEquals(BrowserAbpRules.Decision.BLOCK,
            rules.decide("https://reader.example.com.cn",
                "https://ads.shop.co.uk/track.js", false))
    }

    @Test fun pathPrefixAndWildcards() {
        val list = parsed("||cdn.example.org/banner*", "||cdn.example.org/tracker.js")
        assertEquals(BrowserAbpRules.Decision.BLOCK,
            list.decide("https://news.site", "https://cdn.example.org/banner/a.jpg", false))
        assertEquals(BrowserAbpRules.Decision.NONE,
            list.decide("https://news.site", "https://cdn.example.org/normal.png", false))
    }

    @Test fun cosmeticExceptionsAndSafeSyntax() {
        val list = parsed(
            "##.sponsored", "news.site##div.ad-banner",
            "news.site#@#div.ad-banner",
            "news.site##body", "news.site##div:has(.advert)"
        )
        val selectors = list.selectors("https://news.site/article")
        assertTrue(selectors.contains(".sponsored"))
        assertFalse(selectors.contains("div.ad-banner"))
        assertFalse(selectors.contains("body"))
        assertEquals(3, list.supported)
        assertEquals(2, list.skipped)
        assertTrue(list.cosmeticExceptions("https://news.site").contains("div.ad-banner"))
    }

    @Test fun unknownModifiersNeverApproximate() {
        val list = parsed(
            "||ads.example.com^\$script",
            "||ads.example.com^\$redirect=empty",
            "||ads.example.com^\$important",
            "/regex/",
            "example.org##+js(noopFunc)",
            "||safe.example.com^"
        )
        assertEquals(1, list.supported)
        assertEquals(5, list.skipped)
        assertEquals(BrowserAbpRules.Decision.NONE,
            list.decide("https://news.site", "https://ads.example.com/ad.js", false))
    }

    @Test fun malformedEmptyModifiersAreSkipped() {
        val list = parsed(
            "||ads.bad.example^\$",
            "||ads.bad.example^\$domain=",
            "||cdn.good.example^"
        )
        assertEquals(1, list.supported)
        assertEquals(2, list.skipped)
        assertEquals(BrowserAbpRules.Decision.NONE,
            list.decide("https://news.example.com",
                "https://ads.bad.example/pixel", false))
        assertEquals(BrowserAbpRules.Decision.BLOCK,
            list.decide("https://news.example.com",
                "https://cdn.good.example/file", false))
    }

    @Test fun acceptsLargeRuleListsBeyondOldCaps() {
        // Real parser + domain/cosmetic indexes: previously the parser
        // rejected > 40,000 network entries or silently skipped > 10,000 CSS.
        val fixture = buildString {
            repeat(45_100) { index ->
                append("||ads.biglist.example.com/path")
                append(index)
                append('\n')
            }
            repeat(12_100) { index ->
                append("news.example.org##.slot")
                append(index)
                append('\n')
            }
        }
        val result = BrowserAbpRules.compile(fixture)
        assertEquals(null, result.fatalError)
        assertEquals(45_100, result.compiled.supportedNetworkCount())
        assertEquals(12_100, result.compiled.supportedCosmeticCount())
        assertEquals(57_200, result.compiled.supported)
        assertEquals(0, result.compiled.skipped)
        assertEquals(BrowserAbpRules.Decision.BLOCK,
            result.compiled.decide("https://news.example.org",
                "https://ads.biglist.example.com/path45099", false))
        assertTrue(result.compiled.selectors("https://news.example.org")
            .contains(".slot0"))
        assertTrue(result.compiled.selectors("https://unrelated.example.com").isEmpty())
    }

    @Test fun expandedBudgetsRemainFinite() {
        assertEquals(32 * 1024 * 1024, BrowserAbpRules.MAX_BYTES)
        assertEquals(600_000, BrowserAbpRules.MAX_LINES)
        assertEquals(200_000, BrowserAbpRules.MAX_RULES)
        assertEquals(50_000, BrowserAbpRules.MAX_COSMETIC)
    }

    @Test fun emptyAndFileSizeLimit() {
        assertEquals(0, parsed("! comment", "[Adblock Plus 2.0]").supported)
        val oversize = "!".repeat(BrowserAbpRules.MAX_BYTES + 1)
        assertTrue(BrowserAbpRules.compile(oversize).fatalError != null)
    }
}


/** B08 userscript grammar and navigation policy tests live in an existing
 * compiled Kotlin test source to avoid any shared Host bootstrap edits. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class BrowserUserScriptsTest {
    private fun script(
        matches: List<String> = listOf("https://example.org/*"),
        excludes: List<String> = emptyList(),
        runAt: String = "document-end",
        enabled: Boolean = true
    ) = BrowserUserScriptRules.Entry(
        id = "test-id", name = "test-script", matches = matches,
        excludes = excludes, runAt = runAt, source = "window.test = true;",
        enabled = enabled
    )

    @Test fun metadataImportIsExplicitAndBounded() {
        val source = """
            // ==UserScript==
            // @name Page Test
            // @namespace https://example.org/scripts
            // @author Tester
            // @description Expand article cards
            // @version 2.1
            // @match https://example.org/*
            // @exclude https://example.org/private/*
            // @run-at document-idle
            // @noframes
            // @grant none
            // ==/UserScript==
            document.body.dataset.test = 'yes';
        """.trimIndent()
        val result = BrowserUserScriptRules.importSource(source)
        assertEquals("Page Test", result.name)
        assertEquals("https://example.org/scripts", result.namespace)
        assertEquals("Tester", result.author)
        assertEquals("Expand article cards", result.description)
        assertEquals("2.1", result.version)
        assertEquals(listOf("https://example.org/*"), result.matches)
        assertEquals(listOf("https://example.org/private/*"), result.excludes)
        assertEquals("document-idle", result.runAt)
        assertEquals(listOf("none"), result.grants)
        assertTrue(result.noframes)
        assertTrue(result.compatibilityIssues.isEmpty())
    }

    @Test fun unsupportedCapabilitiesAreVisibleAndCannotExecute() {
        val source = """
            // ==UserScript==
            // @name Privileged
            // @match https://example.org/*
            // @grant GM_getValue
            // @require https://cdn.example.org/library.js
            // @include https://example.org/*
            // ==/UserScript==
            window.test = true;
        """.trimIndent()
        val issues = BrowserUserScriptRules.compatibilityIssues(source)
        assertTrue(issues.any { it.contains("@grant GM_getValue") })
        assertTrue(issues.any { it.contains("@require") })
        assertTrue(issues.any { it.contains("@include") })
        assertFalse(BrowserUserScriptRules.applies(
            script().copy(source = source), "https://example.org/read", emptySet()))
    }

    @Test fun gmGrantSubsetIsExplicitAndFailClosed() {
        fun withGrants(vararg grants: String): String = buildString {
            append("// ==UserScript==\n// @name GM test\n// @match https://example.org/*\n")
            grants.forEach { append("// @grant ").append(it).append('\n') }
            append("// ==/UserScript==\nwindow.gmTest = true;")
        }
        val allowed = BrowserUserScriptRules.importSource(
            withGrants("GM_addStyle", "GM_info"))
        assertEquals(listOf("GM_addStyle", "GM_info"), allowed.grants)
        assertTrue(allowed.compatibilityIssues.isEmpty())
        assertTrue(BrowserUserScriptRules.compatibilityIssues(withGrants("none")).isEmpty())
        assertTrue(BrowserUserScriptRules.compatibilityIssues(withGrants()).isEmpty())
        assertTrue(BrowserUserScriptRules.compatibilityIssues(
            withGrants("none", "GM_info")).any { it.contains("@grant none") })
        for (unsupported in listOf("GM_getValue", "GM_xmlhttpRequest", "GM.addStyle", "")) {
            val source = withGrants(unsupported)
            assertTrue(BrowserUserScriptRules.compatibilityIssues(source).isNotEmpty())
            assertFalse(BrowserUserScriptRules.applies(script().copy(source = source),
                "https://example.org/article", emptySet()))
        }
    }

    @Test fun gmApisAreLexicalAndOnlyInjectedOnGrant() {
        fun wrapped(grant: String?): String {
            val header = if (grant == null) "" else "// @grant " + grant + "\n"
            val body = "// ==UserScript==\n// @match https://example.org/*\n" +
                header + "// ==/UserScript==\nwindow.ran = true;"
            return BrowserUserScriptInjection.wrap(script().copy(source = body), emptySet())
        }
        assertFalse(wrapped(null).contains("function GM_addStyle(css)"))
        assertFalse(wrapped(null).contains("var GM_info ="))
        assertFalse(wrapped("none").contains("function GM_addStyle(css)"))
        assertFalse(wrapped("none").contains("var GM_info ="))
        assertTrue(wrapped("GM_addStyle").contains("function GM_addStyle(css)"))
        assertFalse(wrapped("GM_addStyle").contains("var GM_info ="))
        assertTrue(wrapped("GM_info").contains("var GM_info = Object.freeze("))
        assertFalse(wrapped("GM_info").contains("function GM_addStyle(css)"))
        assertTrue(wrapped("GM_getValue").contains("error:unsupported @grant"))
        val metadata = "// ==UserScript==\n// @grant GM_info\n// ==/UserScript==\n" +
            "window.ran = true;"
        val escaped = BrowserUserScriptInjection.wrap(script().copy(
            name = "quoted \" name", version = "2.0", source = metadata), emptySet())
        assertTrue(escaped.contains("quoted"))
        assertTrue(escaped.contains("2.0"))
        assertTrue(escaped.contains("scriptHandler: 'OmniFlow'"))
        assertTrue(escaped.contains("window !== window.top"))
        assertTrue(escaped.contains("https:"))
    }

    @Test fun exportingPreservesExplicitGmGrants() {
        val source = """
            // ==UserScript==
            // @name Style Helper
            // @match https://old.example.org/*
            // @grant GM_addStyle
            // @grant GM_info
            // ==/UserScript==
            GM_addStyle('body{outline:0}');
        """.trimIndent()
        val entry = script().copy(source = source)
        val exported = BrowserUserScriptExport.source(entry)
        val imported = BrowserUserScriptRules.importSource(exported)
        assertEquals(listOf("GM_addStyle", "GM_info"), imported.grants)
        assertTrue(imported.compatibilityIssues.isEmpty())
        assertFalse(exported.contains("// @grant none"))
        assertEquals(entry.matches, imported.matches)
        assertTrue(exported.contains("GM_addStyle('body{outline:0}')"))
    }

    @Test fun exactHostPathAndExcludeOverrideMatch() {
        val item = script(excludes = listOf("https://example.org/private/*"))
        assertTrue(BrowserUserScriptRules.applies(item, "https://example.org/read", emptySet()))
        assertFalse(BrowserUserScriptRules.applies(item, "https://example.org/private/card", emptySet()))
        assertFalse(BrowserUserScriptRules.applies(item, "https://evil-example.org/read", emptySet()))
        assertFalse(BrowserUserScriptRules.applies(item, "http://example.org/read", emptySet()))
        assertFalse(BrowserUserScriptRules.applies(
            item.copy(matches = listOf("*://example.org/*")),
            "http://example.org/read", emptySet()))
        assertFalse(BrowserUserScriptRules.applies(item, "https://example.org/read",
            setOf("example.org")))
        assertFalse(BrowserUserScriptRules.applies(item.copy(enabled = false),
            "https://example.org/read", emptySet()))
    }

    @Test fun wildcardSubdomainsDoNotCrossSuffix() {
        val pattern = BrowserUserScriptRules.compile("*://*.example.org/path*")!!
        assertTrue(pattern.matches("https://example.org/path"))
        assertTrue(pattern.matches("http://a.b.example.org/path?q=1"))
        assertFalse(pattern.matches("https://fakeexample.org/path"))
        assertFalse(pattern.matches("https://example.org.attacker.net/path"))
        assertFalse(pattern.matches("file:///example.org/path"))
    }

    @Test fun invalidOrOverbroadMetadataIsRejected() {
        for (pattern in listOf(
            "<all_urls>", "file://example.org/*", "javascript://example.org/*",
            "https://example.org", "https://example.org:8080/*",
            "https://user:pass@example.org/*", "https://example..org/*",
            "https://example.org/a\nb"
        )) {
            val item = script(matches = listOf(pattern))
            assertTrue("must reject " + pattern, BrowserUserScriptRules.validate(item) != null)
        }
        assertTrue(BrowserUserScriptRules.validate(script(matches = emptyList())) != null)
        assertTrue(BrowserUserScriptRules.validate(script(runAt = "document-body")) != null)
        assertTrue(BrowserUserScriptRules.validate(script().copy(source = "x".repeat(65537))) != null)
    }

    @Test fun onlyExactOriginsRegisterAtDocumentStart() {
        assertEquals(setOf("https://example.org"),
            BrowserUserScriptRules.documentStartOrigins(script()))
        assertEquals(setOf("https://example.org"),
            BrowserUserScriptRules.documentStartOrigins(script(matches = listOf("*://example.org/*"))))
        assertEquals(emptySet<String>(),
            BrowserUserScriptRules.documentStartOrigins(script(matches = listOf("http://example.org/*"))))
        assertEquals(emptySet<String>(),
            BrowserUserScriptRules.documentStartOrigins(script(matches = listOf("https://*.example.org/*"))))
        assertEquals(emptySet<String>(),
            BrowserUserScriptRules.documentStartOrigins(script(matches = listOf("*://*/*"))))
    }

    @Test fun oneStepRevisionKeepsPreviousValidContentOnly() {
        val first = script().copy(name = "Original", version = "1.0",
            source = "document.body.dataset.original = 'yes';")
        val updated = first.copy(name = "Updated", version = "2.0",
            matches = listOf("https://example.org/article/*"),
            source = "document.body.dataset.updated = 'yes';")
        assertFalse(BrowserUserScriptRevisionPolicy.sameContent(first, updated))
        assertEquals(first.copy(enabled = false),
            BrowserUserScriptRevisionPolicy.beforeEdit(first, null, updated))
        val backup = BrowserUserScriptRevisionPolicy.beforeEdit(first, null, updated)
        assertEquals(backup,
            BrowserUserScriptRevisionPolicy.beforeEdit(
                updated, backup, updated.copy(enabled = false)))
        val restored = BrowserUserScriptRevisionPolicy.restore(
            updated.copy(enabled = false), first)
        assertEquals(first.copy(enabled = false), restored)

        val legacy = first.copy(source = """
            // ==UserScript==
            // @grant GM_getValue
            // ==/UserScript==
            window.x = true;
        """.trimIndent())
        assertFalse(BrowserUserScriptRevisionPolicy.isRecoverable(legacy))
        assertEquals(backup,
            BrowserUserScriptRevisionPolicy.beforeEdit(legacy, backup, updated))
    }

    @Test fun exportingPreservesEffectiveRulesAndIsRoundTrippable() {
        val originalSource = """
            // ==UserScript==
            // @name Old Name
            // @version 1.0
            // @match https://old.example.org/*
            // @run-at document-start
            // ==/UserScript==
            document.documentElement.dataset.demo = 'on';
        """.trimIndent()
        val entry = script().copy(name = "New Name", version = "2.0",
            matches = listOf("https://example.org/article/*"),
            excludes = listOf("https://example.org/article/private/*"),
            runAt = "document-idle", source = originalSource)
        val exported = BrowserUserScriptExport.source(entry)
        val imported = BrowserUserScriptRules.importSource(exported)
        assertEquals(entry.name, imported.name)
        assertEquals(entry.version, imported.version)
        assertEquals(entry.matches, imported.matches)
        assertEquals(entry.excludes, imported.excludes)
        assertEquals(entry.runAt, imported.runAt)
        assertEquals(listOf("none"), imported.grants)
        assertTrue(imported.compatibilityIssues.isEmpty())
        assertFalse(exported.contains("@match https://old.example.org/*"))
        assertEquals(1, Regex("// ==UserScript==").findAll(exported).count())
        assertTrue(exported.contains("dataset.demo = 'on'"))
        assertTrue(BrowserUserScriptExport.fileName("a/b:c").endsWith(".user.js"))
        assertFalse(BrowserUserScriptExport.fileName("a/b:c").contains('/'))
    }

    @Test fun remoteInstallPolicyRequiresExplicitHttpsUserScript() {
        assertEquals(
            "https://example.org/tools/demo.user.js?version=2",
            BrowserUserScriptRemotePolicy.installUrl(
                "https://example.org/tools/demo.user.js?version=2"
            )
        )
        for (url in listOf(
            "http://example.org/demo.user.js",
            "https://example.org/demo.js",
            "https://user@example.org/demo.user.js",
            "https://example.org:8443/demo.user.js",
            "https://example.org/demo.user.js#fragment",
            "file:///demo.user.js"
        )) {
            assertEquals("must reject " + url, null, BrowserUserScriptRemotePolicy.installUrl(url))
        }
        assertEquals(
            "https://cdn.example.org/releases/demo.user.js",
            BrowserUserScriptRemotePolicy.redirectUrl(
                "https://example.org/demo.user.js",
                "https://cdn.example.org/releases/demo.user.js"
            )
        )
        assertEquals(null, BrowserUserScriptRemotePolicy.redirectUrl(
            "https://example.org/demo.user.js", "http://example.org/demo.user.js"
        ))
        assertEquals(3, BrowserUserScriptRemotePolicy.MAX_REDIRECTS)
    }

    @Test fun remoteResponsePolicyRejectsHtmlAndNonUtf8() {
        assertFalse(BrowserUserScriptRemotePolicy.acceptsContentType(null))
        assertTrue(BrowserUserScriptRemotePolicy.acceptsContentType("text/plain"))
        assertTrue(BrowserUserScriptRemotePolicy.acceptsContentType(
            "application/javascript; charset=UTF-8"
        ))
        assertFalse(BrowserUserScriptRemotePolicy.acceptsContentType("text/html; charset=utf-8"))
        assertFalse(BrowserUserScriptRemotePolicy.acceptsContentType("text/plain; charset=gbk"))
    }

    @Test fun documentStartCapabilityProbeIsFailureSafe() {
        // The test JVM may not include AndroidX WebKit; capability detection must
        // return false rather than throwing and must never widen injection scope.
        BrowserUserScriptInjection.supportsDocumentStart()
    }

    @Test fun nonHttpContextsAndInvalidUrlCannotExecute() {
        val item = script(matches = listOf("*://*/*"))
        for (url in listOf("about:blank", "file:///tmp/secret", "data:text/html,abc",
            "javascript:alert(1)", "https://user:pass@example.org/")) {
            assertFalse(BrowserUserScriptRules.applies(item, url, emptySet()))
        }
        assertTrue(BrowserUserScriptRules.applies(item, "https://news.example.org/", emptySet()))
    }
}
