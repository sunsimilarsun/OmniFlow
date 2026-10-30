package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test

class NativeSearchUtilitiesTest {
    @Test fun decimalArithmeticHasPrecedenceParenthesesAndPercent() {
        val cases = mapOf("1+2*3" to "7", "(1+2)*3" to "9", "0.1+0.2" to "0.3",
            "200*10%" to "20", "8÷2=" to "4", "－2×（3＋4）" to "-14", "-2*-3" to "6")
        for ((input, expected) in cases) assertEquals(input, expected, NativeSearchUtilities.calculate(input))
    }

    @Test fun invalidOrExpensiveExpressionsDoNotExecuteAnything() {
        for (input in listOf("1/0", "1++", "(1+2", "2(3+4)", "1e9+2", "2^50",
            "https://example.org/2", "Runtime.exec(1)", "1+".repeat(50),
            "(".repeat(13) + "1+2" + ")".repeat(13), "9".repeat(33) + "+1", "3.5"))
            assertNull(input, NativeSearchUtilities.calculate(input))
    }

    @Test fun fixedSettingsAreBoundedAndSearchableWithoutDeviceData() {
        assertEquals("wifi", NativeSearchUtilities.settings("wifi").single().id)
        assertEquals("display", NativeSearchUtilities.settings("亮度").single().id)
        assertTrue(NativeSearchUtilities.settings("设置").size <= 4)
        assertTrue(NativeSearchUtilities.settings("电").isEmpty())
        assertTrue(NativeSearchUtilities.settings("intent://arbitrary").isEmpty())
    }

    @Test fun configuredActivityRulesSearchNamesAliasesAndRetireOnChange() {
        val valid = NativeRouteStore.Rule("scan", "扫一扫", "scan", "", "specifiedApp",
            "activity", "example.scan", "example.scan.Scanner")
        val disabled = valid.copy(id = "off", enabled = false)
        val url = valid.copy(id = "url", actionType = "url", urlTemplate = "https://example.org")
        assertEquals(listOf("scan"), NativeLocalSearch.configuredShortcuts("scan", listOf(valid, disabled, url))
            .map { it.routeRuleId })
        val selected = NativeLocalSearch.configuredShortcuts("scan", listOf(valid)).single()
        assertEquals("scan", NativeLocalSearch.configuredRoute(listOf(valid), selected).rule.id)
        for (rules in listOf(emptyList(), listOf(disabled), listOf(valid.copy(actionType = "url")))) {
            assertThrows(IllegalArgumentException::class.java) { NativeLocalSearch.configuredRoute(rules, selected) }
        }
    }

    @Test fun oldConfiguredCardCannotFollowSameIdToANewActivityOrMode() {
        val original = NativeRouteStore.Rule("scan", "扫一扫", "scan", "", "specifiedApp",
            "activity", "example.scan", "example.scan.Scanner")
        val selected = NativeLocalSearch.configuredShortcuts("scan", listOf(original)).single()
        for (changed in listOf(original.copy(packageName = "example.other"),
            original.copy(targetClass = "example.scan.Other"), original.copy(mode = "system"))) {
            assertThrows(IllegalArgumentException::class.java) {
                NativeLocalSearch.configuredRoute(listOf(changed), selected)
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            NativeLocalSearch.configuredRoute(listOf(original), selected.copy())
        }
    }

    @Test fun configuredAppDeepLinksAreSearchableAndStaleResultsCannotSwitchTargets() {
        val link = NativeRouteStore.Rule("scan", "扫一扫", "scan",
            "demoapp://open/scan", "specifiedApp", "deepLink", "example.scan")
        NativeRouteStore.validateAll(listOf(link))
        val item = NativeLocalSearch.configuredShortcuts("扫一扫", listOf(link)).single()
        assertEquals("configured_shortcut", item.kind)
        assertEquals("demoapp://open/scan",
            NativeLocalSearch.configuredRoute(listOf(link), item).url)
        for (changed in listOf(
            link.copy(urlTemplate = "demoapp://open/payment"),
            link.copy(packageName = "example.other"),
            link.copy(actionType = "activity", urlTemplate = "",
                targetClass = "example.scan.Other"))) {
            assertThrows(IllegalArgumentException::class.java) {
                NativeLocalSearch.configuredRoute(listOf(changed), item)
            }
        }
    }

    @Test fun unsafeAppDeepLinksAreNotAcceptedFromImportedRules() {
        val base = NativeRouteStore.Rule("scan", "扫一扫", "scan",
            "demoapp://open/scan", "specifiedApp", "deepLink", "example.scan")
        val rejected = listOf(
            base.copy(mode = "system"),
            base.copy(packageName = null),
            base.copy(targetClass = "example.scan.Hidden"),
            base.copy(urlTemplate = "intent://scan"),
            base.copy(urlTemplate = "file:///private/file"),
            base.copy(urlTemplate = "https://host/path?access_token=private"),
            base.copy(urlTemplate = "demoapp://open/{query}"))
        for (rule in rejected) {
            assertThrows(IllegalArgumentException::class.java) {
                NativeRouteStore.validateAll(listOf(rule))
            }
        }
    }

    @Test fun routerInputGateAdmitsDivisionButStillRejectsUrlsAndFilePaths() {
        for (formula in listOf("1/2", "8/2+1", "(1+2)/3", "1/0"))
            assertTrue(formula, NativeLocalSearch.shouldSearchLocal(formula))
        assertEquals("0.5", NativeSearchUtilities.calculate("1/2"))
        for (path in listOf("https://example.org/1/2", "file:///tmp/private", "/tmp/1", "folder/file"))
            assertFalse(path, NativeLocalSearch.shouldSearchLocal(path))
    }

    @Test fun permissionAndQueryGatesAreIndependentAndSqlWildcardsAreLiteral() {
        assertEquals("disabled", NativeLocalSearch.providerState(false, false, "小王"))
        assertEquals("permission_denied", NativeLocalSearch.providerState(true, false, "小王"))
        assertEquals("short_query", NativeLocalSearch.providerState(true, true, "王"))
        assertEquals("available", NativeLocalSearch.providerState(true, true, "小王"))
        assertEquals("a\\%b\\_c\\\\", NativeLocalSearch.escapedLike("a%b_c\\"))
    }
}
