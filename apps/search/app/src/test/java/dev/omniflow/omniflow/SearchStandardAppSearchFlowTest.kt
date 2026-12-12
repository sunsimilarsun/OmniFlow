package dev.omniflow.omniflow

import android.Manifest
import android.app.AlertDialog
import android.app.SearchManager
import android.app.SearchableInfo
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.TextView
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.Resetter
import org.robolectric.shadows.ShadowAlertDialog
import org.robolectric.shadows.ShadowApplicationPackageManager

/** Real Main UI and Android search dispatch with synthetic public PM declarations.
 * No query is sent to a real application and no third-party search results are asserted.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "zh-rCN-w360dp-h800dp-mdpi",
    shadows = [StandardAppSearchPackageManagerShadow::class, StandardAppSearchManagerShadow::class])
@LooperMode(LooperMode.Mode.PAUSED)
class SearchStandardAppSearchFlowTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val fixture get() = StandardAppSearchPackageManagerShadow

    @Before fun prepare() {
        fixture.resetState()
        shadowOf(app).denyPermissions(Manifest.permission.READ_CONTACTS, Manifest.permission.READ_CALENDAR)
        NativeLocalSearch.invalidateCaches()
        OmniUiPreferences.write(app, SearchUiPreferences())
        NativeRouteStore.save(app, NativeRouteStore.defaults())
    }

    @After fun releaseReaders() {
        fixture.gate?.release?.countDown()
        NativeLocalSearch.invalidateCaches()
        fixture.resetState()
    }

    private fun views(view: View): List<View> = buildList {
        add(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) addAll(views(view.getChildAt(index)))
    }
    private fun texts(view: View) = views(view).filterIsInstance<TextView>().map { it.text.toString() }
    private fun action(panel: FloatingSearchPanel, prefix: String) = views(panel.results).firstOrNull {
        it.isClickable && it.isEnabled && it.contentDescription?.toString()?.startsWith(prefix) == true
    }
    private fun await(note: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12)
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS)
            if (condition()) return
            Thread.sleep(8)
        }
        fail("Timed out: $note")
    }
    private fun <T> background(action: () -> T): T {
        val task = FutureTask { action() }
        Thread(task, "test-standard-search-setup").apply { isDaemon = true }.start()
        return task.get(5, TimeUnit.SECONDS)
    }
    private fun actionsFinished() {
        // The single action worker queues this after selected-target verification. Main remains
        // paused, so tests can revoke access before the pending UI dispatch is delivered.
        requireNotNull(SearchAsyncWorker.submit {}).get(5, TimeUnit.SECONDS)
    }
    private fun main(block: (ActivityController<SearchMainActivity>, FloatingSearchPanel) -> Unit) {
        val controller = Robolectric.buildActivity(SearchMainActivity::class.java).setup()
        try {
            val panel = views(controller.get().window.decorView).filterIsInstance<FloatingSearchPanel>().single()
            await("Main configuration ready") { action(panel, "来源与快捷入口") != null }
            block(controller, panel)
        } finally {
            fixture.gate?.release?.countDown()
            controller.pause().stop().destroy()
        }
    }
    private fun chooseDialog(panel: FloatingSearchPanel): AlertDialog {
        await("one standard search action") { action(panel, "在应用中搜索，") != null }
        assertEquals(1, views(panel.results).count {
            it.isClickable && it.contentDescription?.toString()?.startsWith("在应用中搜索，") == true
        })
        assertTrue(requireNotNull(action(panel, "在应用中搜索，")).performClick())
        val dialog = requireNotNull(ShadowAlertDialog.getLatestAlertDialog())
        assertTrue(dialog.isShowing)
        assertEquals(1, dialog.listView.adapter.count)
        assertEquals("地图内搜", dialog.listView.adapter.getItem(0).toString())
        return dialog
    }
    private fun select(dialog: AlertDialog) {
        val list = dialog.listView
        list.performItemClick(list.adapter.getView(0, null, list), 0, list.adapter.getItemId(0))
    }
    private fun assertNoDispatch(activity: SearchMainActivity) {
        actionsFinished()
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(shadowOf(activity).nextStartedActivity)
    }

    private val unavailable = NativeRouteStore.Rule("lost", "示例书库", "lib", "", "specifiedApp",
        actionType = "app_search", packageName = "org.example.absent", entryType = "public_intent",
        intentAction = Intent.ACTION_SEARCH)
    private val alternative = NativeRouteStore.defaults().first { it.id == "bing" }

    private fun retryDialog(reason: String): AlertDialog {
        val failure = requireNotNull(ShadowAlertDialog.getLatestAlertDialog())
        assertTrue(failure.isShowing)
        val messages = texts(failure.window!!.decorView)
        assertTrue("Expected '$reason' in $messages", messages.any { reason in it })
        val button = failure.getButton(AlertDialog.BUTTON_POSITIVE)
        assertEquals("改用其他来源", button.text.toString())
        assertTrue(button.performClick())
        shadowOf(Looper.getMainLooper()).idle()
        return requireNotNull(ShadowAlertDialog.getLatestAlertDialog()).also {
            assertTrue(it.isShowing)
            assertNotSame(failure, it)
        }
    }

    private fun assertRetry(activity: SearchMainActivity, panel: FloatingSearchPanel,
                            dialog: AlertDialog, raw: String, payload: String) {
        assertEquals(raw, panel.input.text.toString())
        assertNull(shadowOf(activity).nextStartedActivity)
        val list = dialog.listView
        assertEquals(1, list.adapter.count)
        assertEquals("Bing", list.adapter.getItem(0).toString())
        select(dialog)
        shadowOf(Looper.getMainLooper()).idle()
        val launch = requireNotNull(shadowOf(activity).nextStartedActivity)
        assertEquals(Intent.ACTION_VIEW, launch.action)
        assertEquals("www.bing.com", launch.data?.host)
        assertEquals(setOf("q"), launch.data?.queryParameterNames)
        assertEquals(payload, launch.data?.getQueryParameter("q"))
        assertFalse(texts(panel).any { "无法打开所选来源" in it })
        assertEquals(raw, panel.input.text.toString())
        assertNull(shadowOf(activity).nextStartedActivity)
    }

    private val pageOnly = NativeRouteStore.Rule("page", "Bing 搜索", "page", "", "specifiedApp",
        actionType = "app_search", packageName = "org.example.books", targetClass = "org.example.books.Search",
        entryType = "search_page")

    @Test fun longerPageNameNeverDispatchesToShorterKeywordSourceOrTriggersFilling() {
        val configured = pageOnly.copy(searchPageFill = SearchPageFillSpec())
        NativeRouteStore.save(app, listOf(alternative, configured))
        main { controller, panel ->
            val raw = "@Bing 搜索 公园"
            panel.input.setText(raw)
            panel.input.onEditorAction(EditorInfo.IME_ACTION_SEARCH)
            assertNoDispatch(controller.get())
            assertEquals(raw, panel.input.text.toString())
            assertRetry(controller.get(), panel, retryDialog("请点选"), raw, "公园")
            assertEquals(listOf(alternative, configured), NativeRouteStore.loadAll(app))
        }
    }

    @Test fun pageOnlyTargetsStayOutOfRetryAndExplicitManualDockStillOpensWithoutQuery() {
        val fillPage = pageOnly.copy(id = "fill", name = "填词页", alias = "fill", searchPageFill = SearchPageFillSpec())
        val rules = listOf(unavailable, alternative, pageOnly, fillPage)
        NativeRouteStore.save(app, rules)
        main { controller, panel ->
            val raw = "@lib 纸飞机"
            panel.input.setText(raw)
            fun manualDock() = views(panel.sources).firstOrNull {
                it.contentDescription?.toString() == "打开搜索页，Bing 搜索，在应用内输入关键词" && it.isEnabled
            }
            await("manual search page in dock") { manualDock() != null }
            assertTrue(requireNotNull(manualDock()).performClick())
            shadowOf(Looper.getMainLooper()).idle()
            val launched = requireNotNull(shadowOf(controller.get()).nextStartedActivity)
            assertEquals(Intent.ACTION_MAIN, launched.action)
            assertEquals(ComponentName("org.example.books", "org.example.books.Search"), launched.component)
            assertNull(launched.data)
            assertNull(launched.extras)
            assertEquals(raw, panel.input.text.toString())
            panel.input.onEditorAction(EditorInfo.IME_ACTION_SEARCH)
            assertRetry(controller.get(), panel, retryDialog(unavailable.name), raw, "纸飞机")
            assertEquals(rules, NativeRouteStore.loadAll(app))
        }
    }

    @Test fun renamingASelectedLongSourceDoesNotRedirectUneditedTextToTheShorterOne() {
        val long = unavailable.copy(name = "Bing 搜索")
        NativeRouteStore.save(app, listOf(alternative, long))
        OmniUiPreferences.write(app, SearchUiPreferences(defaultRuleId = long.id))
        main { controller, panel ->
            val raw = "@Bing 搜索 公园"
            panel.input.setText(raw)
            controller.pause()
            val renamed = long.copy(name = "馆藏")
            NativeRouteStore.save(app, listOf(alternative, renamed))
            controller.resume()
            await("renamed source in dock") { views(panel.sources).any {
                it.contentDescription?.toString() == "立即使用 馆藏 搜索" && it.isEnabled
            } }
            panel.input.onEditorAction(EditorInfo.IME_ACTION_SEARCH)
            assertNoDispatch(controller.get())
            assertEquals(raw, panel.input.text.toString())
            assertRetry(controller.get(), panel, retryDialog("已变化"), raw, "公园")
            assertEquals(renamed.id, OmniUiPreferences.read(app).defaultRuleId)
            assertEquals(listOf(alternative, renamed), NativeRouteStore.loadAll(app))
        }
    }

    @Test fun disabledLongerNameNeverFallsThroughToAnEnabledPrefix() {
        val short = alternative.copy(name = "地图", alias = "maps")
        val disabled = unavailable.copy(name = "地图 搜索", enabled = false)
        NativeRouteStore.save(app, listOf(short, disabled))
        main { controller, panel ->
            val raw = "@地图 搜索 公园"
            panel.input.setText(raw)
            panel.input.onEditorAction(EditorInfo.IME_ACTION_SEARCH)
            assertNull("Disabled longer name must not dispatch to 地图", shadowOf(controller.get()).nextStartedActivity)
            assertEquals(raw, panel.input.text.toString())
            val failure = requireNotNull(ShadowAlertDialog.getLatestAlertDialog())
            assertTrue(texts(failure.window!!.decorView).any { "地图 搜索" in it && "已停用" in it })
            failure.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(failure.isShowing)
            assertEquals(raw, panel.input.text.toString())
            assertNull(shadowOf(controller.get()).nextStartedActivity)
        }
    }

    @Test fun disablingTheDisplayedTargetBeforeSubmitDoesNotDispatchTheStaleRule() {
        val first = alternative.copy(name = "地图", alias = "map")
        val second = NativeRouteStore.defaults().first { it.id == "google" }
        NativeRouteStore.save(app, listOf(first, second))
        main { controller, panel ->
            val raw = "@地图 公园"
            panel.input.setText(raw)
            NativeRouteStore.save(app, listOf(first.copy(enabled = false), second))
            panel.input.onEditorAction(EditorInfo.IME_ACTION_SEARCH)
            assertNoDispatch(controller.get())
            assertEquals(raw, panel.input.text.toString())
            assertTrue(texts(panel).any { "来源已变化" in it })
            await("disabled target after source refresh") { texts(panel).any { "已停用" in it } }
            assertTrue(texts(panel).any { "来源已变化" in it })
            panel.input.setText("新关键词")
            assertFalse(texts(panel).any { "来源已变化" in it })
            assertNoDispatch(controller.get())
        }
    }

    @Test fun anAliasRemovedInSettingsRemainsBlockedAcrossActivityRecreation() {
        NativeRouteStore.save(app, listOf(unavailable, alternative))
        main { controller, panel ->
            val raw = "lib 公园"
            panel.input.setText(raw)
            controller.pause()
            NativeRouteStore.save(app, listOf(alternative))
            controller.resume()
            await("removed alias") { texts(panel.results).any { "已移除" in it } }
            controller.recreate()
            val restored = views(controller.get().window.decorView).filterIsInstance<FloatingSearchPanel>().single()
            await("removed alias after recreation") { texts(restored.results).any { "已移除" in it } }
            assertEquals(raw, restored.input.text.toString())
            restored.input.onEditorAction(EditorInfo.IME_ACTION_SEARCH)
            assertNoDispatch(controller.get())
            assertRetry(controller.get(), restored, retryDialog("已移除"), raw, "公园")
        }
    }

    @Test fun removingALongNamedTargetInSettingsDoesNotReinterpretTheRetainedInput() {
        val short = alternative.copy(name = "地图", alias = "map")
        val long = unavailable.copy(name = "地图 搜索")
        NativeRouteStore.save(app, listOf(short, long))
        OmniUiPreferences.write(app, SearchUiPreferences(defaultRuleId = long.id))
        main { controller, panel ->
            val raw = "@地图 搜索 公园"
            panel.input.setText(raw)
            panel.input.onEditorAction(EditorInfo.IME_ACTION_SEARCH)
            val failure = requireNotNull(ShadowAlertDialog.getLatestAlertDialog())
            assertTrue(failure.getButton(AlertDialog.BUTTON_NEUTRAL).performClick())
            shadowOf(Looper.getMainLooper()).idle()
            val navigation = requireNotNull(shadowOf(controller.get()).nextStartedActivity)
            assertEquals("sources", navigation.getStringExtra("page"))
            controller.pause()
            NativeRouteStore.save(app, listOf(short))
            controller.resume()
            await("settings change loaded") {
                texts(panel.results).isNotEmpty() && texts(panel.results).none { "正在读取" in it || "正在检索" in it }
            }
            assertEquals(raw, panel.input.text.toString())
            panel.input.onEditorAction(EditorInfo.IME_ACTION_SEARCH)
            assertNoDispatch(controller.get())
            assertNull(action(panel, "使用 地图 搜索"))
            val picker = retryDialog("已移除")
            assertEquals(1, picker.listView.adapter.count)
            assertEquals("地图", picker.listView.adapter.getItem(0))
            select(picker)
            shadowOf(Looper.getMainLooper()).idle()
            val explicit = requireNotNull(shadowOf(controller.get()).nextStartedActivity)
            assertEquals("公园", explicit.data?.getQueryParameter("q"))
            assertEquals(raw, panel.input.text.toString())
            assertEquals(long.id, OmniUiPreferences.read(app).defaultRuleId)
            panel.input.setText("@地图 新词")
            panel.input.onEditorAction(EditorInfo.IME_ACTION_SEARCH)
            val edited = requireNotNull(shadowOf(controller.get()).nextStartedActivity)
            assertEquals("新词", edited.data?.getQueryParameter("q"))
            assertNull(shadowOf(controller.get()).nextStartedActivity)
        }
    }

    @Test fun disabledAliasIsNotExecutableAndMissingPayloadDoesNotOfferRetry() {
        NativeRouteStore.save(app, listOf(unavailable.copy(enabled = false), alternative))
        main { controller, panel ->
            panel.input.setText("@lib")
            panel.input.onEditorAction(EditorInfo.IME_ACTION_SEARCH)
            assertTrue(texts(panel).any { "已停用" in it })
            assertFalse(ShadowAlertDialog.getLatestAlertDialog()?.isShowing == true)
            assertNoDispatch(controller.get())
            val raw = "@lib 纸飞机"
            panel.input.setText(raw)
            panel.input.onEditorAction(EditorInfo.IME_ACTION_SEARCH)
            assertRetry(controller.get(), panel, retryDialog("已停用"), raw, "纸飞机")
        }
    }

    @Test fun twoEnabledLongNamesRequireAnExplicitChoiceAndCancelSendsNothing() {
        val left = alternative.copy(name = "地图 搜索", alias = "left")
        val right = NativeRouteStore.defaults().first { it.id == "google" }.copy(name = left.name, alias = "right")
        val short = alternative.copy(id = "short", name = "地图", alias = "map")
        val disabled = alternative.copy(id = "off", name = "已停用", alias = "off", enabled = false)
        NativeRouteStore.save(app, listOf(short, left, right, disabled))
        OmniUiPreferences.write(app, SearchUiPreferences(defaultRuleId = short.id))
        main { controller, panel ->
            val raw = "@地图 搜索 公园"
            panel.input.setText(raw)
            panel.input.onEditorAction(EditorInfo.IME_ACTION_SEARCH)
            val failure = requireNotNull(ShadowAlertDialog.getLatestAlertDialog())
            assertTrue(texts(failure.window!!.decorView).any { it.endsWith("\n公园") })
            val picker = retryDialog("名称不唯一")
            val options = picker.listView.adapter
            assertEquals(listOf("地图", "地图 搜索 · @left", "地图 搜索 · @right"),
                (0 until options.count).map { options.getItem(it).toString() })
            assertNull(shadowOf(controller.get()).nextStartedActivity)
            assertTrue(picker.getButton(AlertDialog.BUTTON_NEGATIVE).performClick())
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(picker.isShowing)
            select(picker)
            assertNoDispatch(controller.get())
            assertEquals(raw, panel.input.text.toString())
            assertEquals(short.id, OmniUiPreferences.read(app).defaultRuleId)
        }
    }

    @Test fun leftIconWithAMissingDefaultRetriesOnlyOnceAndKeepsTheWholeText() {
        NativeRouteStore.save(app, listOf(alternative))
        OmniUiPreferences.write(app, SearchUiPreferences(defaultRuleId = "removed"))
        main { controller, panel ->
            val raw = "@removed 全文"
            panel.input.setText(raw)
            assertTrue(panel.selectedIconView.performClick())
            assertRetry(controller.get(), panel, retryDialog("默认搜索来源不可用"), raw, raw)
            assertEquals("removed", OmniUiPreferences.read(app).defaultRuleId)
        }
    }

    @Test fun namedAppFailureOffersOnlySearchRulesAndRetriesThePayloadWithoutChangingDefault() {
        val rules = listOf(unavailable, alternative, unavailable.copy(id = "disabled", alias = "ds", enabled = false),
            unavailable.copy(id = "open", alias = "open", entryType = "open_only", intentAction = ""))
        NativeRouteStore.save(app, rules)
        OmniUiPreferences.write(app, SearchUiPreferences(defaultRuleId = unavailable.id))
        main { controller, panel ->
            val payload = "lib 蓝色纸飞机 A+B & 50%#? 🌟"
            for (prefix in listOf("@示例书库", "@lib", "lib")) {
                val raw = "$prefix   $payload"
                panel.input.setText(raw)
                panel.input.onEditorAction(EditorInfo.IME_ACTION_SEARCH)
                val dialog = retryDialog(unavailable.name)
                assertRetry(controller.get(), panel, dialog, raw, payload)
                assertEquals(unavailable.id, OmniUiPreferences.read(app).defaultRuleId)
                assertEquals(rules, NativeRouteStore.loadAll(app))
            }
        }
    }

    @Test fun explicitDockFailureKeepsTheLiteralAtPrefixWhenManuallyRetried() {
        NativeRouteStore.save(app, listOf(unavailable, alternative))
        main { controller, panel ->
            val raw = "@bing 原文 & 关键词"
            panel.input.setText(raw)
            fun dock() = views(panel.sources).firstOrNull {
                it.contentDescription?.toString() == "立即使用 示例书库 搜索" && it.isEnabled
            }
            await("source dock") { dock() != null }
            assertTrue(requireNotNull(dock()).performClick())
            assertRetry(controller.get(), panel, retryDialog(unavailable.name), raw, raw)
        }
    }

    @Test fun staleRetryIsInertAfterTextChangePauseOrSourceReplacement() {
        NativeRouteStore.save(app, listOf(unavailable, alternative))
        main { controller, panel ->
            val activity = controller.get()
            fun failOnce(): AlertDialog {
                panel.input.setText("@lib 公园")
                panel.input.onEditorAction(EditorInfo.IME_ACTION_SEARCH)
                return retryDialog(unavailable.name)
            }
            val edited = failOnce()
            panel.input.setText("书店")
            assertFalse(edited.isShowing)
            select(edited)
            assertNoDispatch(activity)
            val replaced = failOnce()
            NativeRouteStore.save(app, listOf(unavailable, alternative.copy(urlTemplate = "https://example.org/?q={query}")))
            select(replaced)
            assertNoDispatch(activity)
            assertEquals("@lib 公园", panel.input.text.toString())
            panel.input.setText("")
            await("source configuration refreshed") { action(panel, "来源与快捷入口") != null }
            val paused = failOnce()
            controller.pause()
            assertFalse(paused.isShowing)
            select(paused)
            assertNoDispatch(activity)
            controller.resume()
        }
    }

    @Test fun noAlternativeShowsRecoveryWithoutOfferingAnUnusableAction() {
        NativeRouteStore.save(app, listOf(unavailable))
        main { controller, panel ->
            panel.input.setText("@lib 原文")
            panel.input.onEditorAction(EditorInfo.IME_ACTION_SEARCH)
            val dialog = requireNotNull(ShadowAlertDialog.getLatestAlertDialog())
            assertTrue(texts(dialog.window!!.decorView).any { "没有其他已启用的搜索来源" in it })
            assertFalse(dialog.getButton(AlertDialog.BUTTON_POSITIVE).isShown)
            assertEquals("管理来源", dialog.getButton(AlertDialog.BUTTON_NEUTRAL).text.toString())
            assertNull(shadowOf(controller.get()).nextStartedActivity)
            assertTrue(dialog.getButton(AlertDialog.BUTTON_NEUTRAL).performClick())
            shadowOf(Looper.getMainLooper()).idle()
            val navigation = requireNotNull(shadowOf(controller.get()).nextStartedActivity)
            assertEquals(SearchProductActivity::class.java.name, navigation.component?.className)
            assertEquals(setOf("page"), navigation.extras?.keySet())
            assertEquals("sources", navigation.getStringExtra("page"))
            assertEquals("@lib 原文", panel.input.text.toString())
            assertNull(shadowOf(controller.get()).nextStartedActivity)
        }
    }

    @Test fun missingDefaultAndUnknownAliasRequireManualChoiceAndKeepInput() {
        NativeRouteStore.save(app, listOf(alternative))
        OmniUiPreferences.write(app, SearchUiPreferences(defaultRuleId = "removed"))
        main { controller, panel ->
            for ((raw, reason) in listOf("公园" to "默认搜索来源不可用", "@missing 公园" to "来源不存在")) {
                panel.input.setText(raw)
                panel.input.onEditorAction(EditorInfo.IME_ACTION_SEARCH)
                assertRetry(controller.get(), panel, retryDialog(reason), raw, "公园")
                assertEquals("removed", OmniUiPreferences.read(app).defaultRuleId)
            }
        }
    }

    @Test fun withdrawnPublicReceiverCanOnlyRetryAfterExplicitChoice() {
        NativeRouteStore.save(app, listOf(alternative))
        main { controller, panel ->
            val query = "蓝色纸飞机"
            panel.input.setText(query)
            select(chooseDialog(panel))
            actionsFinished()
            fixture.permission = Manifest.permission.READ_CONTACTS
            shadowOf(Looper.getMainLooper()).idle()
            assertRetry(controller.get(), panel, retryDialog("地图内搜"), query, query)
        }
    }

    @Test fun slowDiscoveryDoesNotBlockLocalAppsAndOnlyExplicitChoiceSendsTheCurrentQuery() {
        val gate = StandardAppSearchPackageManagerShadow.Gate().also { fixture.gate = it }
        main { controller, panel ->
            val activity = controller.get()
            val original = NativeRouteStore.loadAll(app)
            assertEquals(0, fixture.discoveryCalls.get())
            panel.input.setText("咖啡")
            await("FAST local app before standard discovery returns") {
                action(panel, "咖啡地图，") != null && gate.entered.count == 0L
            }
            assertNull(action(panel, "在应用中搜索，"))
            assertNull(shadowOf(activity).nextStartedActivity)
            gate.release.countDown()
            await("public endpoints arrive asynchronously") { action(panel, "在应用中搜索，") != null }
            val query = "手冲 咖啡 + & 50%#? 🎵"
            panel.input.setText(query)
            val dialog = chooseDialog(panel)
            assertNull(shadowOf(activity).nextStartedActivity)
            select(dialog)
            actionsFinished()
            shadowOf(Looper.getMainLooper()).idle()
            val launch = requireNotNull(shadowOf(activity).nextStartedActivity)
            assertEquals(Intent.ACTION_SEARCH, launch.action)
            assertEquals(ComponentName(fixture.owner, fixture.searchClass), launch.component)
            assertEquals(query, launch.getStringExtra(SearchManager.QUERY))
            assertEquals(query, launch.getStringExtra(SearchManager.USER_QUERY))
            assertNull(launch.data)
            assertNull(shadowOf(activity).nextStartedActivity)
            assertEquals(original, NativeRouteStore.loadAll(app))
            assertFalse("discovery must never receive the user's query", fixture.queryWasSentDuringDiscovery)
        }
    }

    @Test fun timedOutDiscoveryKeepsFastResultsAndDoesNotClaimNoSearchableApps() {
        fixture.gate = StandardAppSearchPackageManagerShadow.Gate()
        main { controller, panel ->
            panel.input.setText("咖啡")
            await("standard discovery timeout") {
                texts(panel.results).any { it.contains("应用搜索入口") && it.contains("超时") }
            }
            assertNotNull(action(panel, "咖啡地图，"))
            assertNull(action(panel, "在应用中搜索，"))
            assertFalse(texts(panel.results).any { it.contains("没有可搜索应用") })
            assertNull(shadowOf(controller.get()).nextStartedActivity)
        }
    }

    @Test fun changingTheQueryDismissesThePickerAndItsOldSelectionCannotExecute() {
        main { controller, panel ->
            panel.input.setText("咖啡")
            val old = chooseDialog(panel)
            panel.input.setText("书店")
            assertFalse(old.isShowing)
            select(old) // Deliberately invoke the stale listener after dismissal.
            assertNoDispatch(controller.get())
            val current = chooseDialog(panel)
            select(current)
            actionsFinished()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("书店", requireNotNull(shadowOf(controller.get()).nextStartedActivity)
                .getStringExtra(SearchManager.QUERY))
        }
    }

    @Test fun pausedSessionCannotExecuteASelectionWhoseBackgroundValidationAlreadyCompleted() {
        main { controller, panel ->
            panel.input.setText("咖啡")
            select(chooseDialog(panel))
            actionsFinished()
            controller.pause()
            shadowOf(Looper.getMainLooper()).idle()
            assertNull(shadowOf(controller.get()).nextStartedActivity)
            controller.resume()
            await("new session is ready") { action(panel, "在应用中搜索，") != null }
            assertNull(shadowOf(controller.get()).nextStartedActivity)
        }
    }

    @Test fun hiddenPreferenceChangedAfterVerificationRevokesTheQueuedSelection() {
        main { controller, panel ->
            panel.input.setText("咖啡")
            select(chooseDialog(panel))
            actionsFinished()
            background { SearchAppChoices.update(app, null,
                SearchPersonalPolicy.AppChoice(fixture.owner, "地图", hidden = true, hideShortcuts = true)) }
            shadowOf(Looper.getMainLooper()).idle()
            assertNull(shadowOf(controller.get()).nextStartedActivity)
            assertTrue(texts(panel).any { it.contains("应用偏好已改变") })
            controller.pause().resume()
            await("hidden preferences reloaded") {
                action(panel, "使用 ") != null && texts(panel.results).none { it.contains("正在补充") }
            }
            assertNull(action(panel, "在应用中搜索，"))
        }
    }

    @Test fun revokedTargetPermissionIsRecheckedAtDispatchAfterBackgroundVerification() {
        fixture.permission = Manifest.permission.READ_CONTACTS
        shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)
        main { controller, panel ->
            panel.input.setText("咖啡")
            select(chooseDialog(panel))
            actionsFinished()
            shadowOf(app).denyPermissions(Manifest.permission.READ_CONTACTS)
            shadowOf(Looper.getMainLooper()).idle()
            assertNull(shadowOf(controller.get()).nextStartedActivity)
            assertTrue(texts(panel).any { it.contains("无法打开此应用搜索") })
        }
    }

    @Test fun disabledAppScopeAndExplicitSourceCommandsNeverStartStandardDiscovery() {
        OmniUiPreferences.write(app, SearchUiPreferences(scopes = SearchScopes(apps = false)))
        main { controller, panel ->
            panel.input.setText("咖啡")
            await("disabled app scope query") { action(panel, "使用 ") != null }
            assertNull(action(panel, "在应用中搜索，"))
            assertEquals(0, fixture.discoveryCalls.get())
            assertNull(shadowOf(controller.get()).nextStartedActivity)
        }
        OmniUiPreferences.write(app, SearchUiPreferences())
        main { controller, panel ->
            panel.input.setText("g 咖啡")
            await("explicit configured source query") { action(panel, "使用 Google 搜索，") != null }
            assertNull(action(panel, "在应用中搜索，"))
            assertEquals(0, fixture.discoveryCalls.get())
            assertNull(shadowOf(controller.get()).nextStartedActivity)
        }
    }
}

@Implements(SearchManager::class)
class StandardAppSearchManagerShadow {
    @Implementation fun getSearchablesInGlobalSearch(): List<SearchableInfo> = emptyList()
    @Implementation fun getSearchableInfo(component: ComponentName): SearchableInfo? = null
}

/** Only the public ACTION_SEARCH metadata lane can be delayed; launcher reads stay independent. */
@Implements(className = "android.app.ApplicationPackageManager", isInAndroidSdk = false)
class StandardAppSearchPackageManagerShadow : ShadowApplicationPackageManager() {
    class Gate {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        fun awaitRelease() {
            entered.countDown()
            while (release.count != 0L) {
                try { release.await(50, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) { /* Simulated uncooperative PM. */ }
            }
        }
    }
    @Implementation override fun queryIntentActivities(intent: Intent, flags: Int): MutableList<ResolveInfo> {
        if (intent.action == Intent.ACTION_SEARCH) {
            queryWasSentDuringDiscovery = queryWasSentDuringDiscovery || intent.extras?.isEmpty == false || intent.data != null
            if (intent.`package` == null) {
                discoveryCalls.incrementAndGet()
                gate?.awaitRelease()
            }
            return if (intent.`package` == null || intent.`package` == owner)
                mutableListOf(row(searchClass, "地图内搜")) else mutableListOf()
        }
        if (intent.action == Intent.ACTION_MAIN && intent.categories?.contains(Intent.CATEGORY_LAUNCHER) == true)
            return mutableListOf(row("$owner.Main", "咖啡地图"))
        return super.queryIntentActivities(intent, flags)
    }

    @Implementation fun queryIntentActivities(intent: Intent, flags: PackageManager.ResolveInfoFlags): MutableList<ResolveInfo> =
        queryIntentActivities(intent, flags.value.toInt())

    @Implementation override fun getActivityInfo(component: ComponentName, flags: Int): ActivityInfo =
        if (component.packageName == owner) row(component.className,
            if (component.className == searchClass) "地图内搜" else "咖啡地图").activityInfo
        else super.getActivityInfo(component, flags)

    companion object {
        const val owner = "org.example.standardsearch"
        const val searchClass = "$owner.Search"
        @Volatile var permission: String? = null
        @Volatile var gate: Gate? = null
        @Volatile var queryWasSentDuringDiscovery = false
        val discoveryCalls = AtomicInteger()
        private fun row(className: String, label: String) = ResolveInfo().apply {
            nonLocalizedLabel = label
            activityInfo = ActivityInfo().apply {
                packageName = owner; name = className; exported = true; enabled = true
                nonLocalizedLabel = label
                permission = if (className == searchClass) Companion.permission else null
                applicationInfo = ApplicationInfo().apply { packageName = owner; enabled = true; nonLocalizedLabel = label }
            }
        }
        @JvmStatic @Resetter fun resetState() {
            gate?.release?.countDown(); gate = null; permission = null
            queryWasSentDuringDiscovery = false; discoveryCalls.set(0)
        }
    }
}
