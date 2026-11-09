package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test

/** No Android device, network or installed apps needed for deterministic policy. */
class SearchEntryCatalogTest {
    @Test fun savedCommunityFunctionKeepsItsOriginAndExistingSearchRoute() {
        val candidate = SearchEntryCatalog.appFunctions.single { it.key == "alipay-scan" }
        assertTrue(candidate.detail.contains("社区"))
        assertTrue(candidate.requiresTest)
        val rule = SearchEntryCatalog.toRule(candidate)
        val saved = SearchEntryCatalog.savedFunctions(listOf(rule), emptyList(), emptyList(), emptyList()).single()
        assertTrue(saved.saved)
        assertTrue(saved.entry.detail.contains("社区"))
        assertEquals(candidate.urlTemplate, saved.entry.urlTemplate)
        assertTrue(SearchEntryCatalog.matches(saved.entry, "支付宝 扫一扫"))
        val item = (saved.action as SearchEntryCatalog.FunctionAction.Open).item
        assertEquals("configured_shortcut", item.kind)
        assertEquals(rule, item.configuredRule)
        assertEquals("com.eg.android.AlipayGphone", item.packageName)
        assertTrue(SearchEntryCatalog.savedFunctions(listOf(rule.copy(enabled = false)),
            emptyList(), emptyList(), emptyList()).isEmpty())
    }

    @Test fun savedReferencesRemainAvailableWithoutEnumeratingLaunchersOrSystemShortcuts() {
        val owner = "org.example.app"
        val static = StaticShortcutPolicy.Ref(owner, "$owner.Main", "compose", "a".repeat(64), "写作", "应用")
        val picked = NativePickedShortcutStore.Entry("home", "回家", owner, "private-data")
        val system = NativeSystemShortcutStore.Ref(owner, "alarm", "闹钟")
        val rows = SearchEntryCatalog.savedFunctions(emptyList(), listOf(picked), listOf(static), listOf(system))
        assertEquals(3, rows.size)
        assertTrue(rows.all { it.saved })
        assertEquals("static_shortcut", (rows.single { it.entry.staticRef != null }.action as
            SearchEntryCatalog.FunctionAction.Open).item.kind)
        assertEquals(system, (rows.single { it.action is SearchEntryCatalog.FunctionAction.System }.action as
            SearchEntryCatalog.FunctionAction.System).ref)
    }

    @Test fun refreshDoesNotReviveRemovedSavedActionsFromAnOldScan() {
        val rule = SearchEntryCatalog.toRule(SearchEntryCatalog.appFunctions.first())
        val stale = SearchEntryCatalog.savedFunctions(listOf(rule), emptyList(), emptyList(), emptyList())
        assertTrue(SearchEntryCatalog.mergeCurated(emptyList(), stale).isEmpty())
        val community = SearchEntryCatalog.Candidate(SearchEntryCatalog.appFunctions.first(), false, "候选", true)
        assertEquals(listOf(community), SearchEntryCatalog.mergeCurated(listOf(community), stale))
        assertFalse(SearchEntryCatalog.mergeCurated(listOf(community), stale).single().saved)
    }

    @Test fun pendingStaticTrialKeepsNewFingerprintWhileSavedReferenceIsStillOld() {
        val owner = "org.example.app"
        val old = StaticShortcutPolicy.Ref(owner, "$owner.Main", "compose", "a".repeat(64), "写作", "应用")
        val saved = SearchEntryCatalog.savedFunctions(emptyList(), emptyList(), listOf(old), emptyList())
        val trial = saved.single().entry.copy(staticRef = old.copy(fingerprint = "b".repeat(64)))
        val merged = SearchEntryCatalog.mergeCurated(saved, emptyList(), trial)
        assertEquals(1, merged.size)
        assertEquals(trial.staticRef, merged.single().entry.staticRef)
        assertNull(merged.single().action)
        assertFalse(merged.single().saved)
        assertTrue(merged.single().entry.requiresTest)
    }

    @Test fun matchingSystemAndStaticEntriesShareOneRowAndRetainBothOpenMethods() {
        val owner = "org.example.app"
        val staticRef = StaticShortcutPolicy.Ref(owner, "$owner.Main", "compose", "a".repeat(64), "写作", "应用")
        val staticRow = SearchEntryCatalog.Candidate(SearchEntryCatalog.Entry("static:" + staticRef.key,
            "写作", "", "", SearchEntryCatalog.Kind.APP_FUNCTION, packageName = owner, staticRef = staticRef),
            true, "静态声明")
        val system = NativeShortcutSearch.Entry(owner, "compose", "写作", false, false, manifest = true)
        val dynamic = system.copy(id = "dynamic", label = "导航", dynamic = true, manifest = false)
        val device = SearchEntryCatalog.deviceFunctions(emptyMap(), emptyList(), listOf(system, dynamic),
            emptyList(), emptyList(), emptyList(), emptyList())
        val combined = SearchEntryCatalog.combineDeviceEntries(listOf(staticRow), device)
        assertEquals(2, combined.size)
        val hybrid = combined.single { it.entry.staticRef != null }
        assertEquals(staticRef, hybrid.entry.staticRef)
        assertEquals("compose", (hybrid.action as SearchEntryCatalog.FunctionAction.System).ref.id)
        assertEquals("dynamic", (combined.last().action as SearchEntryCatalog.FunctionAction.System).ref.id)
        assertEquals(listOf(staticRow), SearchEntryCatalog.combineDeviceEntries(listOf(staticRow), emptyList()))
    }

    @Test fun webTemplatesValidateAgainstTheRealRouteStore() {
        val items = SearchEntryCatalog.web
        assertTrue(items.size >= 8)
        assertEquals(items.size, items.map { it.key }.toSet().size)
        for (entry in items) {
            assertEquals(SearchEntryCatalog.Kind.WEB, entry.kind)
            assertTrue(entry.urlTemplate.startsWith("https://"))
            assertTrue(entry.urlTemplate.contains("{query}"))
            val rule = SearchEntryCatalog.toRule(entry)
            assertEquals("url", rule.actionType)
            assertEquals("system", rule.mode)
            assertTrue(rule.alias.isBlank())
        }
    }

    @Test fun originalSearchSourcesAreNotAddedAgain() {
        val defaults = NativeRouteStore.defaults()
        for (key in listOf("google", "bing", "bilibili", "zhihu")) {
            val item = SearchEntryCatalog.web.single { it.key == key }
            assertTrue(key, SearchEntryCatalog.alreadyAdded(item, defaults))
        }
        val newItem = SearchEntryCatalog.web.single { it.key == "baidu" }
        assertFalse(SearchEntryCatalog.alreadyAdded(newItem, defaults))
        val once = defaults + SearchEntryCatalog.toRule(newItem)
        assertTrue(SearchEntryCatalog.alreadyAdded(newItem, once))
        // Disabling a source does not silently add a duplicate.
        assertTrue(SearchEntryCatalog.alreadyAdded(newItem,
            once.map { if (it.name == newItem.title) it.copy(enabled = false) else it }))
    }

    @Test fun builtInCommunityLinksAreTestFirstAndPackageBound() {
        assertEquals(3, SearchEntryCatalog.appFunctions.size)
        for (entry in SearchEntryCatalog.appFunctions) {
            assertTrue(entry.requiresTest)
            assertEquals(SearchEntryCatalog.Kind.APP_FUNCTION, entry.kind)
            assertNotNull(entry.packageName)
            val rule = SearchEntryCatalog.toRule(entry)
            assertEquals("deepLink", rule.actionType)
            assertEquals("specifiedApp", rule.mode)
            assertEquals(entry.packageName, rule.packageName)
            assertEquals(entry.urlTemplate, rule.urlTemplate)
        }
    }

    @Test fun deviceFunctionsKeepDistinctRealActionsAndExcludePlainLaunches() {
        val owner = "org.example.maps"
        val launcher = SearchEntryCatalog.Entry("installed:maps", "浦江地图", "", "",
            SearchEntryCatalog.Kind.APP_LAUNCH, packageName = owner, targetClass = owner + ".Main")
        val launchRule = SearchEntryCatalog.toRule(launcher)
        val actionRule = launchRule.copy(id = "navigate", name = "路线规划", alias = "导航",
            targetClass = owner + ".Route")
        val picker = NativeShortcutPicker.Provider(owner, owner + ".Pick", "选择常用地点")
        val shortcut = NativeShortcutSearch.Entry(owner, "work", "通勤", true, false)
        val saved = NativePickedShortcutStore.Entry("home", "回家", owner, "private-target-data")
        val camera = SearchPublicAppActions.Entry("android.media.action.STILL_IMAGE_CAMERA",
            "org.example.camera", "org.example.camera.Camera", "相机", "拍照")
        val device = SearchEntryCatalog.deviceFunctions(mapOf(owner to "浦江地图"),
            listOf(picker, picker), listOf(shortcut), listOf(saved),
            listOf(launchRule, actionRule, actionRule.copy(id = "off", enabled = false)),
            listOf(launcher), listOf(camera))
        assertEquals(5, device.size)
        assertTrue(device.all { it.entry.kind == SearchEntryCatalog.Kind.APP_FUNCTION && it.detected })
        assertEquals(picker, (device.single { it.entry.title == picker.label }.action as
            SearchEntryCatalog.FunctionAction.Choose).provider)
        assertEquals(camera, (device.single { it.entry.title == camera.label }.action as
            SearchEntryCatalog.FunctionAction.Public).target)
        val system = device.single { SearchEntryCatalog.matches(it.entry, "浦江地图 通勤") }
        assertEquals("work", (system.action as SearchEntryCatalog.FunctionAction.System).ref.id)
        val owned = device.single { SearchEntryCatalog.matches(it.entry, "回家 地图") }
        assertEquals("picked_shortcut", (owned.action as SearchEntryCatalog.FunctionAction.Open).item.kind)
        assertFalse(SearchEntryCatalog.matches(owned.entry, "通勤 回家"))
        assertFalse(SearchEntryCatalog.matches(owned.entry, saved.intentUri))
        val configured = device.single { SearchEntryCatalog.matches(it.entry, "地图 导航") }
        assertEquals(actionRule, (configured.action as SearchEntryCatalog.FunctionAction.Open).item.configuredRule)
        assertThrows(IllegalArgumentException::class.java) { SearchEntryCatalog.toRule(owned.entry) }
    }

    @Test fun missingLauncherRoleStillLeavesOwnedAndPublicActionsSearchable() {
        val owner = "org.example.alarm"
        val picked = NativePickedShortcutStore.Entry("morning", "早班闹钟", owner, "private-data")
        val public = SearchPublicAppActions.Entry("android.intent.action.SHOW_ALARMS", owner,
            owner + ".AlarmList", "时钟", "查看闹钟")
        val functions = SearchEntryCatalog.deviceFunctions(mapOf(owner to "时钟"), emptyList(),
            emptyList(), listOf(picked), emptyList(), emptyList(), listOf(public))
        assertEquals(2, functions.size)
        assertEquals(2, functions.count { SearchEntryCatalog.matches(it.entry, "时钟 闹钟") })
        assertFalse(functions.any { it.entry.key.startsWith("system:") })
    }

    @Test fun publicLauncherEntryUsesExportedComponentWithoutGuessedUri() {
        val entry = SearchEntryCatalog.Entry(
            "installed:org.example.app:org.example.app.Launcher",
            "示例应用", "已安装应用", "org.example.app",
            SearchEntryCatalog.Kind.APP_LAUNCH, packageName = "org.example.app",
            targetClass = "org.example.app.Launcher")
        val route = SearchEntryCatalog.toRule(entry)
        assertEquals("activity", route.actionType)
        assertEquals("", route.urlTemplate)
        assertEquals("org.example.app", route.packageName)
        assertEquals("org.example.app.Launcher", route.targetClass)
        assertFalse(SearchEntryCatalog.alreadyAdded(entry, emptyList()))
        assertTrue(SearchEntryCatalog.alreadyAdded(entry, listOf(route)))
        assertFalse(SearchEntryCatalog.alreadyAdded(
            entry.copy(targetClass = "org.example.app.Other"), listOf(route)))
    }

    @Test fun catalogSearchMatchesChineseNamesAndFunctionKeywords() {
        val scan = SearchEntryCatalog.appFunctions.single { it.key == "wechat-scan" }
        assertTrue(SearchEntryCatalog.matches(scan, "微信"))
        assertTrue(SearchEntryCatalog.matches(scan, "扫一扫"))
        assertTrue(SearchEntryCatalog.matches(scan, "WECHAT"))
        assertFalse(SearchEntryCatalog.matches(scan, "不相关"))
        val baidu = SearchEntryCatalog.web.single { it.key == "baidu" }
        assertTrue(SearchEntryCatalog.matches(baidu, "百度"))
        assertTrue(SearchEntryCatalog.matches(baidu, "baidu"))
        assertTrue(SearchEntryCatalog.matches(baidu, "中文"))
    }

    @Test fun androidSearchEndpointCreatesDistinctQueryAwareRoute() {
        val base = SearchEntryCatalog.Entry(
            "app-search:org.example.search:org.example.search.Find",
            "示例应用搜索", "应用内部搜索", "示例 搜索",
            SearchEntryCatalog.Kind.APP_SEARCH,
            packageName = "org.example.search",
            targetClass = "org.example.search.Find",
            protocolEvidence = NativeAppSearchDiscovery.Evidence.SEARCHABLE_INFO)
        assertTrue(base.requiresTest)
        val rule = SearchEntryCatalog.toRule(base)
        assertEquals("app_search", rule.actionType)
        assertEquals("public_activity", rule.entryType)
        assertTrue(rule.acceptsQuery)
        assertTrue(rule.dockVisible)
        assertEquals("", rule.urlTemplate)
        assertEquals("org.example.search.Find", rule.targetClass)
        assertTrue(SearchEntryCatalog.alreadyAdded(base, listOf(rule)))
        assertTrue(SearchEntryCatalog.alreadyAdded(base, listOf(rule.copy(intentAction = ""))))
        assertFalse(SearchEntryCatalog.alreadyAdded(base, listOf(rule.copy(queryKey = "custom"))))
        assertTrue(base.copy(protocolEvidence =
            NativeAppSearchDiscovery.Evidence.ACTION_SEARCH).requiresTest)
        assertFalse(SearchEntryCatalog.alreadyAdded(
            base.copy(targetClass = "org.example.search.Other"), listOf(rule)))
    }

    @Test fun unsafeCustomDataIsStillRejectedBySharedRuleValidator() {
        val invalid = SearchEntryCatalog.Entry(
            "bad", "危险入口", "bad", "bad", SearchEntryCatalog.Kind.APP_FUNCTION,
            "file:///etc/secret", "com.example.app")
        assertThrows(IllegalArgumentException::class.java) {
            SearchEntryCatalog.toRule(invalid)
        }
    }
}
