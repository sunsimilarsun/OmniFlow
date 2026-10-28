package dev.omniflow.omniflow

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.json.JSONObject
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * B1 regression SOURCE. This test file is not evidence of executed JUnit.
 * S06 Host registration is owned by B10's shared bootstrap update.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class BrowserOpenDataTest {
    private val bookmarks = BrowserOpenDataBookmarks
    private val scripts = BrowserOpenDataScripts

    @Test fun bookmarksHtmlRoundtripEscapesMarkupAndPreservesFolderOrder() {
        val original = listOf(
            bookmarks.fromLegacy("https://example.com/?q=math&lang=zh",
                "函数 <图像> \"解析\" & 解答", 7)
                .copy(folder = listOf("数学 & 科学"), tags = listOf("课程", "练习|复盘")),
            bookmarks.fromLegacy("https://else.example.net/path", "第二条", 8),
            bookmarks.fromLegacy("https://example.org/three", "第三条", 9)
                .copy(folder = listOf("数学 & 科学", "考前"))
        )
        val html = bookmarks.encode(original)
        assertTrue(html.contains("&lt;图像&gt;"))
        assertTrue(html.contains("&amp;lang=zh"))
        assertFalse(html.contains("<图像>"))
        val preview = bookmarks.preview(html)
        assertTrue(preview.canApply)
        assertEquals(original, preview.ready)
        assertEquals(0, preview.unchanged)
    }

    @Test fun maliciousMarkupIsNeverEmittedAsActiveHtml() {
        val raw = """<!DOCTYPE NETSCAPE-Bookmark-file-1>
            <DL><p><DT><A HREF="https://example.com/">&#60;img src=x onerror=alert(1)&#62;</A>
            </DL><p>""".trimIndent()
        val preview = bookmarks.preview(raw)
        assertTrue(preview.canApply)
        val encoded = bookmarks.encode(preview.ready)
        assertTrue(encoded.contains("&lt;img src=x onerror=alert(1)&gt;"))
        assertFalse(encoded.contains("<img src=x"))
    }

    @Test fun maliciousUrlSchemeAndSignedTokensAreRejectedWithoutOverwriting() {
        val html = """<DL><p>
          <DT><A HREF="javascript:alert(1)">attack</A>
          <DT><A HREF="https://safe.test/?access_token=secret">leak</A>
          <DT><A HREF="file:///sdcard/key.txt">local</A>
          </DL><p>""".trimIndent()
        val preview = bookmarks.preview(html)
        assertFalse(preview.canApply)
        assertTrue(preview.ready.isEmpty())
        assertEquals(3, preview.issues.size)
        assertTrue(preview.issues.any { it.code == "SENSITIVE_URL" })
        assertTrue(preview.issues.any { it.code == "UNSAFE_SCHEME" })
    }

    @Test fun unicodeDomainsRemainPortableButActiveHtmlIsRejected() {
        val unicode = """<DL><p><DT><A HREF="https://数学.example/知识">中文域名</A></DL><p>"""
        val inspected = bookmarks.preview(unicode)
        assertTrue(inspected.canApply)
        assertEquals("https://数学.example/知识", inspected.ready.single().url)
        assertTrue(bookmarks.preview(bookmarks.encode(inspected.ready)).canApply)
        val active = """<DL><p><script><A HREF="https://attacker.example/">X</A></script></DL><p>"""
        assertNotNull(bookmarks.preview(active).fatalError)
    }

    @Test fun importedSameUrlDifferentTitleIsNotMergedByName() {
        val existing = listOf(bookmarks.fromLegacy("https://example.org/doc", "旧标题", 0))
        val html = """<DL><p><DT><A HREF="https://example.org/doc">新标题</A></DL><p>"""
        val preview = bookmarks.preview(html, existing)
        assertFalse(preview.canApply)
        assertEquals("EXISTING_CONFLICT", preview.issues.single().code)
        assertEquals("旧标题", existing.single().title)
        assertTrue(preview.ready.isEmpty())
    }

    @Test fun duplicateUrlAndIdDoNotSilentlyOverwrite() {
        val id = bookmarks.stableId("https://example.org/")
        val html = """<DL><p>
          <DT><A HREF="https://example.org/" DATA-OMNIFLOW-ID="$id">A</A>
          <DT><A HREF="https://example.org/" DATA-OMNIFLOW-ID="$id">B</A>
          </DL><p>"""
        val preview = bookmarks.preview(html)
        assertFalse(preview.canApply)
        assertEquals(1, preview.ready.size)
        assertTrue(preview.issues.any { it.code == "DUPLICATE_IMPORT" })
    }

    @Test fun malformedHtmlAndSizeLimitsFailWithoutPartialCommit() {
        val incomplete = bookmarks.preview("<DL><DT><A HREF='https://test.org/'>X")
        assertNotNull(incomplete.fatalError)
        assertTrue(incomplete.ready.isEmpty())
        val tooBig = bookmarks.preview("x".repeat(2 * 1024 * 1024 + 1))
        assertEquals("FILE_TOO_LARGE", tooBig.fatalError)
    }

    @Test fun staleRevisionNeverAuthorizesOverwrite() {
        val first = "<DL><p></DL>"
        val sha = bookmarks.sha256(first)
        assertTrue(bookmarks.revisionMatches(sha, first))
        assertFalse(bookmarks.revisionMatches(sha, first + " external edit"))
        assertFalse(bookmarks.revisionMatches("invalid", first))
    }

    private fun header(
        grants: String = "// @grant none",
        extra: String = "",
        match: String = "https://example.com/*"
    ): String = """// ==UserScript==
        // @name Quick Tool
        // @namespace https://omniflow.test/tool
        // @version 2.1
        // @match $match
        // @exclude https://example.com/private/*
        // @run-at document-end
        // @noframes
        $grants
        $extra
        // ==/UserScript==
        document.body.dataset.demo = "yes";
    """.trimIndent()

    @Test fun supportedUserscriptMetadataRoundtripsButImportIsDisabled() {
        val raw = header("// @grant GM_addStyle\n// @grant GM_info")
        val preview = scripts.preview(raw)
        assertEquals(BrowserOpenDataScripts.ReviewState.PENDING_REVIEW, preview.state)
        val candidate = preview.candidate ?: error("no candidate")
        assertFalse(candidate.enabled)
        assertFalse(preview.canAutoEnable)
        assertEquals(listOf("GM_addStyle", "GM_info"), preview.requestedGrants)
        val entry = candidate.copy(
            id = "10203040-1020-4020-8020-102030405060",
            enabled = true
        )
        val exported = scripts.export(entry)
        assertNull(exported.blockedReason)
        val exportedText = exported.source ?: error("missing export")
        assertTrue(exportedText.contains("// @namespace https://omniflow.test/tool"))
        assertTrue(exportedText.contains("// @noframes"))
        val restored = scripts.preview(exportedText)
        assertEquals(BrowserOpenDataScripts.ReviewState.PENDING_REVIEW, restored.state)
        val restoredCandidate = restored.candidate ?: error("restore missing")
        assertEquals(entry.matches, restoredCandidate.matches)
        assertEquals(entry.excludes, restoredCandidate.excludes)
        assertEquals(entry.runAt, restoredCandidate.runAt)
        assertFalse(restoredCandidate.enabled)
    }

    @Test fun manuallyEnteredPlainJavaScriptCanBeExportedAsReviewOnly() {
        val entry = BrowserUserScriptRules.Entry(
            id = "10203040-1020-4020-8020-102030405060",
            name = "手工脚本", version = "1.0",
            matches = listOf("https://example.com/*"),
            source = "document.body.dataset.enabled = 'true';",
            enabled = true
        )
        val exported = scripts.export(entry)
        assertNull(exported.blockedReason)
        val exportedText = exported.source ?: error("missing script")
        assertEquals(BrowserOpenDataScripts.ReviewState.PENDING_REVIEW,
            scripts.preview(exportedText).state)
        assertFalse(scripts.preview(exportedText).canAutoEnable)
    }

    @Test fun unknownGrantAndRemoteDependencyCannotBeActivated() {
        val cases = listOf(
            header("// @grant GM_xmlhttpRequest"),
            header(extra = "// @require https://remote.example/test.js"),
            header(extra = "// @connect *"),
            header(extra = "// @inject-into content")
        )
        cases.forEach {
            val preview = scripts.preview(it)
            assertEquals(BrowserOpenDataScripts.ReviewState.BLOCKED, preview.state)
            assertNull(preview.candidate)
        }
    }

    @Test fun embeddedCredentialBlocksUserscriptExportAndImport() {
        val raw = header() + "\nconst api_key = \"abcdefghijklmnopqrstuvwxyz\";"
        assertEquals(BrowserOpenDataScripts.ReviewState.BLOCKED, scripts.preview(raw).state)
        val entry = BrowserUserScriptRules.Entry(
            id = "10203040-1020-4020-8020-102030405060",
            name = "Quick Tool",
            matches = listOf("https://example.com/*"),
            source = raw
        )
        assertNotNull(scripts.export(entry).blockedReason)
    }

    @Test fun existingScriptIdConflictDoesNotElevatePrivileges() {
        val id = "10203040-1020-4020-8020-102030405060"
        val raw = header()
        val existing = listOf(BrowserUserScriptRules.Entry(
            id = id, name = "Quick Tool", version = "2.1",
            matches = listOf("https://example.com/*"),
            excludes = listOf("https://example.com/private/*"),
            source = raw, enabled = true
        ))
        val unchanged = scripts.preview(raw, existing, id)
        assertEquals(BrowserOpenDataScripts.ReviewState.UNCHANGED, unchanged.state)
        assertFalse(unchanged.canAutoEnable)
        val changed = scripts.preview(raw.replace("demo", "changed"), existing, id)
        assertEquals(BrowserOpenDataScripts.ReviewState.EXISTING_CONFLICT, changed.state)
        assertFalse(changed.candidate!!.enabled)
        assertTrue(existing.single().enabled)
    }

    @Test fun runtimeMatchesHttpsButNotHttpOrOtherHosts() {
        val entry = BrowserUserScriptRules.Entry(
            name = "Tool", matches = listOf("*://example.com/*"),
            source = header(match = "*://example.com/*"), enabled = true
        )
        assertTrue(BrowserUserScriptRules.applies(entry, "https://example.com/page",
            emptySet()))
        assertFalse(BrowserUserScriptRules.applies(entry, "http://example.com/page",
            emptySet()))
        assertFalse(BrowserUserScriptRules.applies(entry, "https://other.test/page",
            emptySet()))
        assertFalse(BrowserUserScriptRules.applies(entry, "https://example.com/private/x",
            setOf("example.com")))
    }

    @Test fun filterPortableMetadataExcludesCacheAndRejectsSignedSubscriptionUrls() {
        val filters = BrowserOpenDataFilters
        val config = BrowserOpenDataFilters.Config(
            subscriptions = listOf(BrowserOpenDataFilters.Subscription(
                "10203040-1020-4020-8020-102030405060",
                "公开规则", "https://filters.example.org/abp.txt", true
            )),
            filteringDisabledHosts = setOf("news.example.org"),
            scriptsDisabledHosts = setOf("untrusted.example.org")
        )
        val encoded = filters.encode(config)
        assertFalse(encoded.contains("checkedAt"))
        assertFalse(encoded.contains("supported"))
        assertTrue(filters.preview(encoded).canApply)
        assertEquals(config, filters.preview(encoded).config)
        val signed = JSONObject(encoded).apply {
            getJSONArray("subscriptions").getJSONObject(0).put("url",
                "https://filters.example.org/abp.txt?token=signed")
        }.toString()
        assertFalse("The tampered URL fixture must differ from the safe export", encoded == signed)
        assertFalse(filters.preview(signed).canApply)
    }

    @Test fun revokedPermissionIsNotDeletionAndExternalEditsCauseConflict() {
        val store = BrowserOpenDataChanges
        val hash = bookmarks.sha256("snapshot")
        val original = BrowserOpenDataChanges.FileEvidence(
            logicalPath = "Browser/bookmarks.html",
            expectedSha256 = hash,
            currentSha256 = hash,
            grantValid = true,
            exists = true
        )
        assertEquals(BrowserOpenDataChanges.State.VERIFIED,
            store.inspect(original).state)
        assertFalse(store.inspect(original).canWrite)
        assertEquals(BrowserOpenDataChanges.State.CONFLICT,
            store.inspect(original.copy(currentSha256 = bookmarks.sha256("edited"))).state)
        assertEquals(BrowserOpenDataChanges.State.PERMISSION_LOST,
            store.inspect(original.copy(grantValid = false)).state)
        assertEquals(BrowserOpenDataChanges.State.MISSING,
            store.inspect(original.copy(exists = false)).state)
        assertEquals("UNSAFE_LOGICAL_PATH",
            store.inspect(original.copy(logicalPath = "Browser/../private")).errorCode)
    }

    @Test fun deletePreflightReturnsOnlyNonDestructiveConfirmedTombstoneIntent() {
        val hash = bookmarks.sha256("snapshot")
        val evidence = BrowserOpenDataChanges.FileEvidence(
            "Browser/bookmarks.html", hash, hash, true, true)
        val pending = BrowserOpenDataChanges.proposeDelete("bookmark-1", evidence, false)
        assertNull(pending.first)
        assertFalse(pending.second.canWrite)
        val confirmed = BrowserOpenDataChanges.proposeDelete("bookmark-1", evidence, true)
        assertNotNull(confirmed.first)
        assertFalse(confirmed.first!!.removeOriginalBytes)
        assertEquals(BrowserOpenDataChanges.State.TOMBSTONED, confirmed.second.state)
    }

    @Test fun filterRevisionAndUserRulesPreflightAreReadOnly() {
        val original = "! local rules\n||ads.example.org^\n"
        val audit = BrowserOpenDataFilters.inspectUserRules(original)
        assertNull(audit.error)
        assertEquals(original, audit.safeText)
        assertTrue(audit.supportedCount > 0)
        assertFalse(BrowserOpenDataFilters.revisionMatches(audit.sourceSha256,
            original + "! edited"))
    }
}
