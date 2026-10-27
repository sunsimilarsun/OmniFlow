#!/usr/bin/env python3
"""B08 host/bootstrap and safety regression guard.

Pattern semantics are tested by BrowserUserScriptsTest (JUnit) in the existing
BrowserAbpRulesTest.kt source copied by both bootstrap scripts.
"""
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[1]
NATIVE = ROOT / "native" / "android"


class UserScriptHostChecks(unittest.TestCase):
    def text(self, name):
        return (NATIVE / name).read_text(encoding="utf-8")

    def test_no_shared_bootstrap_or_router_changes_needed(self):
        for file in ("scripts/bootstrap.sh", "scripts/bootstrap.ps1"):
            source = (ROOT / file).read_text(encoding="utf-8")
            for existing in ("BrowserContentScripts.kt", "BrowserSitePreferences.kt",
                             "BrowserActivity.kt", "BrowserAbpRulesTest.kt"):
                self.assertIn(existing, source)
        for name in ("MainActivity.kt", "RouterEntryActivity.kt"):
            self.assertNotIn("BrowserUserScriptStore", self.text(name))
            self.assertNotIn("BrowserUserScriptInjection", self.text(name))

    def test_no_native_js_privileges_and_remote_installer_is_bounded(self):
        for source in ("BrowserActivity.kt", "BrowserContentScripts.kt",
                       "BrowserSitePreferences.kt"):
            data = self.text(source)
            self.assertNotIn("addJavascriptInterface(", data)
            self.assertNotIn("loadDataWithBaseURL(", data)
        rules = self.text("BrowserContentScripts.kt")
        for unsupported in ("no @require", "GM_*", "DOCUMENT_START_SCRIPT"):
            self.assertIn(unsupported, rules)
        self.assertIn("return 'skip';", rules)
        self.assertIn("window !== window.top", rules)
        self.assertIn("window.location.href", rules)
        for token in ("BrowserUserScriptRemotePolicy", "MAX_REDIRECTS = 3",
                      'scheme.equals("https"', 'endsWith(".user.js")',
                      "acceptsContentType"):
            self.assertIn(token, rules)

        browser = self.text("BrowserActivity.kt")
        for token in ("request.isForMainFrame", "request.hasGesture()",
                      'request.method.equals("GET"', "requestRemoteUserScriptInstall",
                      "instanceFollowRedirects = false", 'setRequestProperty("Cookie", "")',
                      "Accept-Encoding", "userScriptFetchTask?.cancel(true)"):
            self.assertIn(token, browser)
        self.assertNotIn("CookieManager.getInstance().getCookie", browser)

    def test_persistence_is_bounded_atomic_and_failure_safe(self):
        store = self.text("BrowserSitePreferences.kt")
        for token in ("BrowserUserScriptStore", "state_v1", "loadError",
                      "MAX_TOTAL_BYTES", "MAX_SCRIPTS", ".commit()",
                      "disabledHosts", "source.toByteArray"):
            self.assertIn(token, store)

    def test_lifecycle_and_tab_generations(self):
        browser = self.text("BrowserActivity.kt")
        for token in ("navigationGeneration++", "stillCurrentDocument()",
                      "tab.browser === view", "view.url == loadedUrl",
                      "currentTab() !== tab", "clearDocumentStart(tab)",
                      "installDocumentStart(tab)", "browser.reload()",
                      "BrowserUserScriptRules.applies(",
                      "BrowserUserScriptRules.compatibilityIssues(script.source).isNotEmpty()"):
            self.assertIn(token, browser)
        self.assertIn("PICK_USER_SCRIPT", browser)
        self.assertIn("ACTION_OPEN_DOCUMENT", browser)
        self.assertIn("showUserScriptInstallPreview", browser)
        self.assertIn("安装并启用", browser)
        self.assertIn('endsWith(".js")', browser)
        self.assertIn("userScriptResults", browser)
        self.assertIn("本页脚本", browser)
        self.assertIn("setSiteEnabled(", browser)
        self.assertIn("setEnabled(", browser)
        self.assertIn("确认删除", browser)
        rules = self.text("BrowserContentScripts.kt")
        self.assertIn("compatibilityIssues", rules)
        self.assertIn("supportsDocumentStart", rules)
        self.assertIn("暂不支持 @require", rules)
        self.assertIn("暂不支持 @grant", rules)

    def test_duplicate_export_and_rollback_use_existing_store(self):
        store = self.text("BrowserSitePreferences.kt")
        for token in ("previousVersion(", "restorePrevious(", "duplicate(",
                      '"backups"', "totalSourceBytes(", ".commit()",
                      "BrowserUserScriptRevisionPolicy.beforeEdit(",
                      "backups = state.backups - id"):
            self.assertIn(token, store)
        self.assertIn("getJSONArray(\"backups\")", store)
        self.assertIn("if (backup == null) backups.remove(id)", store)

        code = self.text("BrowserContentScripts.kt")
        for token in ("BrowserUserScriptRevisionPolicy", "sameContent(",
                      "isRecoverable(", "BrowserUserScriptExport", "fun source(",
                      "fun fileName("):
            self.assertIn(token, code)

        activity = self.text("BrowserActivity.kt")
        for token in ("ACTION_CREATE_DOCUMENT", "EXPORT_USER_SCRIPT",
                      "pendingUserScriptExportId", "pendingUserScriptExportHash",
                      "openOutputStream(uri, \"wt\")", "userScriptExportHash(exported)",
                      "ContentResolver.SCHEME_CONTENT",
                      "showUserScriptMore(", "userScripts.restorePrevious(",
                      "userScripts.duplicate(", "currentRevision != userScripts.revision"):
            self.assertIn(token, activity)
        self.assertNotIn("FileOutputStream(", activity)

    def test_gm_grants_are_bounded_and_reuse_the_existing_execution_paths(self):
        rules = self.text("BrowserContentScripts.kt")
        self.assertIn('setOf("GM_addStyle", "GM_info")', rules)
        self.assertIn('grant !in supportedGrants', rules)
        self.assertIn('if ("none" in grants && grants.any { it != "none" })', rules)
        self.assertIn('val grantedApi = buildString', rules)
        self.assertIn('function GM_addStyle(css)', rules)
        self.assertIn('var GM_info = Object.freeze(', rules)
        self.assertIn('$grantedApi', rules)
        self.assertIn('error:unsupported @grant or metadata', rules)
        self.assertIn('metadata.grants.distinct().filter { it != "none" }', rules)
        self.assertIn('if (url?.startsWith("https://", ignoreCase = true) != true)', rules)
        self.assertIn("if (!/^https:", rules)
        self.assertNotIn("window.GM_addStyle =", rules)
        self.assertNotIn("window.GM_info =", rules)

        browser = self.text("BrowserActivity.kt")
        self.assertIn("BrowserUserScriptInjection.wrap(script, paused)", browser)
        self.assertIn("BrowserUserScriptInjection.wrap(script, paused, loadedUrl)", browser)
        self.assertIn("GM_addStyle / GM_info 仅作用于当前网页", browser)
        cases = self.text("test/BrowserAbpRulesTest.kt")
        for test in ("gmGrantSubsetIsExplicitAndFailClosed",
                     "gmApisAreLexicalAndOnlyInjectedOnGrant",
                     "exportingPreservesExplicitGmGrants"):
            self.assertIn(test, cases)

    def test_kotlin_semantics_tests_are_compiled_via_existing_source(self):
        cases = self.text("test/BrowserAbpRulesTest.kt")
        self.assertIn("class BrowserUserScriptsTest", cases)
        for name in ("metadataImportIsExplicitAndBounded",
                     "unsupportedCapabilitiesAreVisibleAndCannotExecute",
                     "exactHostPathAndExcludeOverrideMatch",
                     "wildcardSubdomainsDoNotCrossSuffix",
                     "invalidOrOverbroadMetadataIsRejected",
                     "onlyExactOriginsRegisterAtDocumentStart",
                     "remoteInstallPolicyRequiresExplicitHttpsUserScript",
                     "remoteResponsePolicyRejectsHtmlAndNonUtf8",
                     "documentStartCapabilityProbeIsFailureSafe",
                     "oneStepRevisionKeepsPreviousValidContentOnly",
                     "exportingPreservesEffectiveRulesAndIsRoundTrippable",
                     "nonHttpContextsAndInvalidUrlCannotExecute"):
            self.assertIn(name, cases)


if __name__ == "__main__":
    unittest.main()
