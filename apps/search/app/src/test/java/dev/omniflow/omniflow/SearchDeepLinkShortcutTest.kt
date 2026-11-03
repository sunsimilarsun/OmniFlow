package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test

/** JVM policy regressions for user-configured SearchEVO-style quick entries. */
class SearchDeepLinkShortcutTest {
    private fun link(template: String = "obsidian://open?vault=Work") =
        NativeRouteStore.Rule(
            id = "vault", name = "打开工作笔记", alias = "vault",
            urlTemplate = template, mode = "specifiedApp",
            actionType = "deepLink", packageName = "md.obsidian", entryType = "browsable"
        )

    private fun accepted(rule: NativeRouteStore.Rule) =
        NativeRouteStore.validateAll(listOf(rule))

    @Test fun staticDeepLinkIsValidWithoutSearchTermsOrLauncherRole() {
        val rule = link()
        accepted(rule)
        val target = NativeRouteStore.resolve("", rule, listOf(rule), false)
        assertEquals(rule, target.rule)
        assertEquals("obsidian://open?vault=Work", target.url)
        assertEquals("md.obsidian", target.rule.packageName)
    }

    @Test fun templatedDeepLinkEncodesUnicodeAndDoesNotAllowInputToReplaceScheme() {
        val rule = link("obsidian://open?vault={query}")
        accepted(rule)
        val expected = "obsidian://open?vault=" +
            NativeRouteStore.encodeQueryComponent("工作 笔记")
        assertEquals(expected,
            NativeRouteStore.resolve("工作 笔记", rule, listOf(rule), false).url)
        assertTrue(NativeRouteStore.resolve("https://evil.example/a", rule,
            listOf(rule), false).url.startsWith("obsidian://open?vault="))
        assertThrows(IllegalArgumentException::class.java) {
            NativeRouteStore.resolve("", rule, listOf(rule), false)
        }
    }

    @Test fun customLinksRequireAnExplicitPackageAndNeverAnExplicitComponent() {
        val valid = link()
        accepted(valid)
        for (invalid in listOf(valid.copy(mode = "system"),
            valid.copy(mode = "internalBrowser"),
            valid.copy(packageName = null),
            valid.copy(targetClass = "md.obsidian.SomeInternalActivity"),
            valid.copy(actionType = "url"))) {
            assertThrows(IllegalArgumentException::class.java) { accepted(invalid) }
        }
    }

    @Test fun dangerousSchemesAndSensitiveParametersAreNotImportable() {
        for (template in listOf(
            "file:///sdcard/private", "content://contacts/people",
            "javascript:alert(1)", "intent://scan/#Intent;scheme=x;end",
            "data:text/plain,hello", "tel:110", "sms:123",
            "mailto:a@example.com", "geo:0,0", "market://details?id=example",
            "android-app://example", "blob:https://example.org/id",
            "obsidian://open?access_token=secret",
            "obsidian://open?vault={other}",
            "obsidian://open?vault=has space", "{query}://open?q=x",
            "https://{query}/search", "https://example.org/?q={query}&q2={query}"
        )) {
            assertThrows(template, IllegalArgumentException::class.java) {
                accepted(link(template))
            }
        }
    }

    @Test fun userConfiguredLinksAreSearchableWithoutShortcutHostPermission() {
        val rule = link()
        val results = NativeLocalSearch.configuredShortcuts("工作笔记", listOf(rule))
        assertEquals(listOf("vault"), results.map { it.routeRuleId })
        assertEquals("configured_shortcut", results.single().kind)
        assertEquals("deepLink", results.single().configuredRule?.actionType)
        assertEquals(rule.urlTemplate, results.single().configuredRule?.urlTemplate)
        val resolved = NativeLocalSearch.configuredRoute(listOf(rule), results.single())
        assertEquals("obsidian://open?vault=Work", resolved.url)
        assertTrue(NativeLocalSearch.configuredShortcuts(
            "工作笔记", listOf(rule.copy(enabled = false))).isEmpty())
    }

    @Test fun resultCannotFollowSameIdAfterLinkOrAppChanges() {
        val rule = link()
        val selected = NativeLocalSearch.configuredShortcuts("工作笔记",
            listOf(rule)).single()
        for (changed in listOf(rule.copy(urlTemplate = "obsidian://open?vault=Other"),
            rule.copy(packageName = "some.other.app"),
            rule.copy(mode = "system"),
            rule.copy(actionType = "activity", targetClass = "md.obsidian.OpenActivity"),
            rule.copy(enabled = false))) {
            assertThrows(IllegalArgumentException::class.java) {
                NativeLocalSearch.configuredRoute(listOf(changed), selected)
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            NativeLocalSearch.configuredRoute(listOf(rule), selected.copy())
        }
    }

    @Test fun templatedShortcutsRequireExplicitQueryFromSearchUi() {
        val rule = link("obsidian://open?vault={query}")
        assertEquals(1, NativeLocalSearch.configuredShortcuts(
            "工作笔记", listOf(rule)).size)
        val selected = NativeLocalSearch.configuredShortcuts(
            "工作笔记", listOf(rule)).single()
        assertThrows(IllegalArgumentException::class.java) {
            NativeLocalSearch.configuredRoute(listOf(rule), selected)
        }
        assertEquals("obsidian://open?vault=Test",
            NativeRouteStore.resolve("Test", rule, listOf(rule), false).url)
    }

    @Test fun webSearchAndActivityRulesRetainOriginalSemantics() {
        val google = NativeRouteStore.defaults().first()
        accepted(google)
        assertEquals("https://www.example.org/path?q=a%20b", NativeRouteStore.resolve(
            "www.example.org/path?q=a%20b",
            google, listOf(google), false).url)
        assertEquals("https://www.google.com/search?q=" +
            NativeRouteStore.encodeQueryComponent("高考 数学"),
            NativeRouteStore.resolve("g 高考 数学", google, listOf(google), true).url)
        val activity = NativeRouteStore.Rule("scan", "扫一扫", "scan", "",
            "specifiedApp", "activity", "example.scan", "example.scan.Scanner")
        accepted(activity)
        assertEquals("", NativeRouteStore.resolve("", activity,
            listOf(activity), false).url)
        val selected = NativeLocalSearch.configuredShortcuts("扫一扫",
            listOf(activity)).single()
        assertEquals("activity", selected.configuredRule?.actionType)
        assertEquals("", NativeLocalSearch.configuredRoute(
            listOf(activity), selected).url)
    }

    @Test fun olderParameterizedShortcutsUpgradeOnlyInMemoryAndStayOutOfDock() {
        val raw = """{"schemaVersion":1,"rules":[{"id":"vault","name":"笔记","mode":"specifiedApp",
            "actionType":"deepLink","packageName":"md.obsidian","urlTemplate":"obsidian://open?vault={query}"}]}"""
        val rule = NativeRouteStore.decode(raw).single()
        assertTrue(rule.browsableShortcut)
        assertFalse(rule.dockVisible)
        val selected = NativeLocalSearch.configuredShortcuts("笔记", listOf(rule)).single()
        assertEquals("obsidian://open?vault=a%20b", NativeLocalSearch.configuredRoute(listOf(rule), selected, "a b").url)
        val fixed = rule.copy(entryType = "", targetClass = "md.obsidian.Existing", urlTemplate = "obsidian://open?vault=Work")
        NativeRouteStore.validateAll(listOf(fixed))
        assertFalse(fixed.browsableShortcut)
    }

    @Test fun duplicatedAliasesAreRejectedAcrossShortcutKinds() {
        val r = link()
        val activity = NativeRouteStore.Rule("other", "快速启动", "vault", "",
            "specifiedApp", "activity", "example.app", "example.app.Open")
        assertThrows(IllegalArgumentException::class.java) {
            NativeRouteStore.validateAll(listOf(r, activity))
        }
    }
}
