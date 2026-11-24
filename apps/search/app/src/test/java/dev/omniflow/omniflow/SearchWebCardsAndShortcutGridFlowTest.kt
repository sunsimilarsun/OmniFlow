package dev.omniflow.omniflow

import android.Manifest
import android.app.SearchManager
import android.content.ComponentName
import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.TextView
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.util.ReflectionHelpers

/** Real Main bindings and Android handoffs. Public app-search declarations reuse the existing
 * fixture; tests never fetch a page or assert that a third-party app rendered its destination. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "zh-rCN-w360dp-h800dp-mdpi",
    shadows = [StandardAppSearchPackageManagerShadow::class, StandardAppSearchManagerShadow::class, MessagingWindowShadow::class])
@LooperMode(LooperMode.Mode.PAUSED)
class SearchWebCardsAndShortcutGridFlowTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val owner = StandardAppSearchPackageManagerShadow.owner
    private val source = NativeRouteStore.Rule("inside-search", "内部搜索", "inside", "", "specifiedApp",
        actionType = "app_search", packageName = owner,
        targetClass = StandardAppSearchPackageManagerShadow.searchClass,
        entryType = "public_activity", intentAction = Intent.ACTION_SEARCH)
    private val shortcuts = listOf("快捷甲", "快捷乙", "快捷丙").mapIndexed { index, name ->
        NativeRouteStore.Rule("fixed-$index", name, "fixed$index", "example-shortcuts://open/$index",
            "specifiedApp", actionType = "deepLink", packageName = owner, entryType = "browsable", showInDock = false)
    }
    private var currentPanel: FloatingSearchPanel? = null

    @Before fun prepare() {
        StandardAppSearchPackageManagerShadow.resetState()
        shadowOf(app).denyPermissions(Manifest.permission.READ_CONTACTS, Manifest.permission.READ_CALENDAR)
        NativeLocalSearch.invalidateCaches()
        OmniUiPreferences.write(app, SearchUiPreferences(defaultRuleId = source.id))
        NativeRouteStore.save(app, listOf(source) + shortcuts)
        background(30) { (shortcuts.map { it.name } + listOf("内部搜索", "咖啡地图")).forEach { NativeLocalSearch.reading(it) } }
    }
    @After fun cleanup() {
        StandardAppSearchPackageManagerShadow.resetState()
        NativeLocalSearch.invalidateCaches()
    }
    private fun views(view: View): List<View> = buildList {
        add(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) addAll(views(view.getChildAt(index)))
    }
    private fun text(view: View) = views(view).filterIsInstance<TextView>().map { it.text.toString() }
    private fun action(panel: FloatingSearchPanel, prefix: String) = views(panel.results).firstOrNull {
        it.isEnabled && it.isClickable && it.contentDescription?.toString()?.startsWith(prefix) == true
    }
    private fun links(panel: FloatingSearchPanel) = views(panel.results).filter {
        it.isEnabled && it.isClickable && it.contentDescription?.toString()?.startsWith("打开链接，") == true
    }
    private fun await(note: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12)
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS)
            if (condition()) return
            Thread.sleep(8)
        }
        fail("Timed out: $note; input=${currentPanel?.input?.text}; rows=${currentPanel?.let { text(it.results) }}")
    }
    private fun <T> background(seconds: Long = 5, block: () -> T): T {
        val task = FutureTask { block() }
        Thread(task, "test-web-card-setup").apply { isDaemon = true }.start()
        return task.get(seconds, TimeUnit.SECONDS)
    }
    private fun main(block: (ActivityController<SearchMainActivity>, FloatingSearchPanel) -> Unit) {
        val controller = Robolectric.buildActivity(SearchMainActivity::class.java).setup()
        try {
            val panel = views(controller.get().window.decorView).filterIsInstance<FloatingSearchPanel>().single()
            currentPanel = panel
            await("Main configuration and landing") { action(panel, "来源与快捷入口，") != null }
            block(controller, panel)
        } finally {
            StandardAppSearchPackageManagerShadow.gate?.release?.countDown()
            controller.pause().stop().destroy()
            currentPanel = null
        }
    }
    private fun launch(activity: SearchMainActivity): Intent {
        shadowOf(Looper.getMainLooper()).idle()
        val intent = requireNotNull(shadowOf(activity).nextStartedActivity)
        assertNull("A single click must not produce a second handoff", shadowOf(activity).nextStartedActivity)
        return intent
    }
    private fun assertWeb(intent: Intent, url: String) {
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals(url, intent.dataString)
        assertNull("The selected app-search source must not own a detected web link", intent.`package`)
        assertNull(intent.component)
        assertFalse(intent.hasExtra(SearchManager.QUERY))
        assertFalse(intent.hasExtra(SearchManager.USER_QUERY))
    }
    private fun assertSearch(intent: Intent, payload: String) {
        assertEquals(Intent.ACTION_SEARCH, intent.action)
        assertEquals(ComponentName(owner, StandardAppSearchPackageManagerShadow.searchClass), intent.component)
        assertEquals(payload, intent.getStringExtra(SearchManager.QUERY))
        assertEquals(payload, intent.getStringExtra(SearchManager.USER_QUERY))
        assertNull(intent.data)
    }
    private fun searchFooter(panel: FloatingSearchPanel) = action(panel, "使用 ${source.name} 搜索，")

    private val messagingPages = linkedMapOf(
        "QQ搜索" to ComponentName("com.tencent.mobileqq", "com.tencent.mobileqq.search.activity.UniteSearchActivity"),
        "微信" to ComponentName("com.tencent.mm", "com.tencent.mm.plugin.fts.ui.FTSMainUI"))

    private fun oldMessagingRules(version: Int): String {
        val rows = JSONArray()
        messagingPages.forEach { (name, component) ->
            rows.put(JSONObject().put("id", component.packageName).put("name", name)
                .put("mode", "specifiedApp").put("actionType", "app_search").put("entryType", "search_page")
                .put("packageName", component.packageName).put("targetClass", component.className)
                .put("enabled", true).put("showInDock", false))
        }
        return JSONObject().put("schemaVersion", version).put("rules", rows).toString()
    }

    @Test fun restoredMessagingSearchPagesAppearForAnUnrelatedKeywordAndOpenTheirOwnPages() {
        background {
            val bundle = SearchBackupStore.Bundle(mapOf("rules" to oldMessagingRules(3)))
            val restored = SearchBackupStore.decode(SearchBackupStore.encode(bundle))
            SearchBackupStore.apply(app, SearchBackupStore.preview(app, restored, "rules", SearchImportPolicy.Mode.REPLACE_CONFLICTS))
        }
        main { controller, panel ->
            val query = "周末天气"
            panel.input.setText(query)
            fun button(name: String) = views(panel.sources).singleOrNull {
                it.contentDescription == "打开搜索页，$name，在应用内输入关键词"
            }
            await("QQ and WeChat in the search bar after typing") {
                searchFooter(panel) != null && messagingPages.keys.all { button(it)?.isShown == true }
            }
            messagingPages.forEach { (name, component) ->
                assertTrue(requireNotNull(button(name)).performClick())
                val intent = launch(controller.get())
                assertEquals(component, intent.component)
                assertEquals(Intent.ACTION_MAIN, intent.action)
                assertNull(intent.data)
                assertNull(intent.extras)
                assertEquals(query, panel.input.text.toString())
            }
            assertTrue(requireNotNull(searchFooter(panel)).performClick())
            assertSearch(launch(controller.get()), query)
        }
    }

    @Test fun installedRulesGainPageVisibilityAndNewBackupPreservesIndividualChoices() {
        background {
            val raw = oldMessagingRules(2)
            assertTrue(app.getSharedPreferences("search_rules_v1", 0).edit().putString("rules", raw).commit())
            val pages = NativeRouteStore.loadAll(app)
            assertEquals(messagingPages.keys.toList(), pages.map { it.name })
            assertTrue(pages.all { it.dockVisible })
            val choices = listOf(pages[0].copy(showInDock = false), pages[1].copy(enabled = false))
            NativeRouteStore.save(app, choices)
            val backup = SearchBackupStore.decode(SearchBackupStore.export(app, setOf("rules")))
            assertEquals(4, JSONObject(backup.sections.getValue("rules")).getInt("schemaVersion"))
            NativeRouteStore.save(app, pages)
            SearchBackupStore.apply(app, SearchBackupStore.preview(app, backup, "rules", SearchImportPolicy.Mode.REPLACE_CONFLICTS))
            val afterRestore = NativeRouteStore.loadAll(app)
            assertEquals(choices, afterRestore)
            assertTrue(afterRestore.none { it.dockVisible })
        }
    }

    @Test fun tappingARestoredMessagingDockTileFillsItsSearchFieldOnce() {
        background {
            NativeRouteStore.save(app, NativeRouteStore.decode(oldMessagingRules(3)) + source)
        }
        val service = Robolectric.buildService(MessagingSearchAccessibilityService::class.java).create()
        try {
            MessagingTestWindow.connect(service.get())
            main { controller, panel ->
                val query = "周末 & 50% + 🙂"
                panel.input.setText(query)
                for ((name, component) in messagingPages) {
                    val target = requireNotNull(MessagingSearchTarget.forPage(component.packageName, component.className))
                    fun tile() = views(panel.sources).firstOrNull { it.contentDescription == "立即使用 $name 搜索" }
                    await("restored messaging dock") { tile()?.isShown == true }
                    val writes = mutableListOf<CharSequence>()
                    val field = MessagingTestWindow.control(target, 42, true)
                    shadowOf(field).setOnPerformActionListener { action, args ->
                        assertEquals(android.view.accessibility.AccessibilityNodeInfo.ACTION_SET_TEXT, action)
                        writes.add(requireNotNull(args.getCharSequence(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE)))
                        true
                    }
                    MessagingWindowShadow.root = null
                    assertTrue(requireNotNull(tile()).performClick())
                    assertEquals(component, launch(controller.get()).component)
                    assertTrue(writes.isEmpty())
                    MessagingWindowShadow.root = field
                    repeat(2) { MessagingTestWindow.event(service.get(), target, 42) }
                    assertEquals(listOf(query), writes)
                }
            }
        } finally {
            MessagingWindowShadow.root = null
            service.destroy()
        }
    }

    @Test fun customSearchPagesRetainTheirFieldAfterBackupAndFillFromTheDock() {
        // Component names from the migrated rules. The field ID is a synthetic device selection.
        val pages = listOf(
            NativeRouteStore.Rule("coolapk-page", "酷安", "", "", "specifiedApp", "app_search",
                "com.coolapk.market", "com.coolapk.market.view.search.SuperSearchActivity", entryType = "search_page"),
            NativeRouteStore.Rule("wandoujia-page", "豌豆荚", "", "", "specifiedApp", "app_search",
                "com.wandoujia.phoenix2", "com.pp.assistant.activity.PPSearchActivity", entryType = "search_page")
        )
        val configured = pages.map { it.copy(searchPageFill = SearchPageFillSpec(editorId = "keyword"), showInDock = true) }
        background {
            NativeRouteStore.save(app, configured + source)
            val backup = SearchBackupStore.decode(SearchBackupStore.export(app, setOf("rules")))
            NativeRouteStore.save(app, pages + source)
            assertTrue(NativeRouteStore.loadAll(app).none { it.usesSearchPageFill })
            SearchBackupStore.apply(app, SearchBackupStore.preview(app, backup, "rules", SearchImportPolicy.Mode.REPLACE_CONFLICTS))
            assertEquals(configured + source, NativeRouteStore.loadAll(app))
        }
        val service = Robolectric.buildService(MessagingSearchAccessibilityService::class.java).create()
        try {
            MessagingTestWindow.connect(service.get())
            main { controller, panel ->
                val query = "周末天气 ☀"
                panel.input.setText(query)
                for (rule in configured) {
                    val target = requireNotNull(rule.fillTarget)
                    fun tile() = views(panel.sources).firstOrNull { it.contentDescription == "立即使用 ${rule.name} 搜索" }
                    await("restored custom search source ${rule.name}") { tile()?.isShown == true }
                    val writes = mutableListOf<String>()
                    val field = MessagingTestWindow.control(target, 42, true).apply {
                        viewIdResourceName = "${rule.packageName}:id/keyword"
                    }
                    shadowOf(field).setOnPerformActionListener { action, args ->
                        assertEquals(android.view.accessibility.AccessibilityNodeInfo.ACTION_SET_TEXT, action)
                        writes += args.getCharSequence(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE).toString()
                        true
                    }
                    MessagingWindowShadow.root = null
                    assertTrue(requireNotNull(tile()).performClick())
                    assertEquals(ComponentName(target.pkg, target.page), launch(controller.get()).component)
                    MessagingWindowShadow.root = field
                    repeat(2) { MessagingTestWindow.event(service.get(), target, 42) }
                    assertEquals(listOf(query), writes)
                }
            }
        } finally {
            MessagingWindowShadow.root = null
            service.destroy()
        }
    }

    @Test fun paragraphLinksOpenExactAddressesEvenWhenDefaultSourceIsAppSearch() = main { controller, panel ->
        val urls = listOf("https://example.org/a?x=a+b&keep=%2F#part", "http://example.net/b?q=two%20words")
        val raw = "阅读 ${urls[0]} ，还有 ${urls[1]} 。"
        panel.input.setText(raw)
        await("two separate detected link cards") { links(panel).size == 2 && searchFooter(panel) != null }
        assertNull(shadowOf(controller.get()).nextStartedActivity)
        assertEquals(source.id, OmniUiPreferences.read(app).defaultRuleId)
        urls.forEach { url ->
            val card = links(panel).single { url in text(it) }
            assertSame("Detected links are full-width cards", panel.results, card.parent)
            assertTrue(card.performClick())
            assertWeb(launch(controller.get()), url)
        }
        assertEquals(raw, panel.input.text.toString())
        assertEquals(listOf(source) + shortcuts, background { NativeRouteStore.loadAll(app) })
    }

    @Test fun urlAtStartOfParagraphStillSearchesTheWholeOriginalText() = main { controller, panel ->
        val url = "https://example.org/article?keep=%2F"
        val raw = "$url  后续说明保持 + & % 原文"
        panel.input.setText(raw)
        await("link suggestion alongside original-text search") { links(panel).size == 1 && searchFooter(panel) != null }
        assertTrue(requireNotNull(searchFooter(panel)).performClick())
        assertSearch(launch(controller.get()), raw)
        assertEquals(raw, panel.input.text.toString())
    }

    @Test fun localTokenErrorsStillOfferExactLinksAndOriginalTextSearchWithoutDiscovery() = main { controller, panel ->
        val url = "https://example.org/read?keep=%2F&term=a+b"
        val paragraphs = listOf(
            (1..17).joinToString(" ") { "term$it" } + "  $url 原文",
            "\"未闭合短语 $url  仍保留 + & %"
        )
        paragraphs.forEach { raw ->
            val parsed = SearchQueryParser.parse(raw)
            assertEquals(SearchQueryParser.Kind.TEXT, parsed.kind)
            val error = requireNotNull(parsed.error)
            panel.input.setText(raw)
            await("link and original-text footer despite local token error") {
                links(panel).size == 1 && searchFooter(panel) != null && text(panel.results).any { error in it }
            }
            assertEquals("Invalid local tokens must not start standard app-search discovery", 0,
                StandardAppSearchPackageManagerShadow.discoveryCalls.get())
            assertNull(shadowOf(controller.get()).nextStartedActivity)
            assertTrue(links(panel).single().performClick())
            assertWeb(launch(controller.get()), url)
            assertTrue(requireNotNull(searchFooter(panel)).performClick())
            assertSearch(launch(controller.get()), raw)
            assertEquals(raw, panel.input.text.toString())
        }
    }

    @Test fun staleLinkCardsCannotExecuteAfterQueryChangeOrPause() = main { controller, panel ->
        panel.input.setText("旧段落 https://example.org/old 说明")
        await("old link") { links(panel).size == 1 }
        val stale = links(panel).single()
        panel.input.setText("新段落 https://example.net/new 说明")
        stale.performClick() // Invoke the old listener deliberately, independent of visual disabling.
        assertNull(shadowOf(controller.get()).nextStartedActivity)
        await("new link") { links(panel).singleOrNull()?.let { "https://example.net/new" in text(it) } == true }
        val paused = links(panel).single()
        controller.pause()
        paused.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(shadowOf(controller.get()).nextStartedActivity)
        controller.resume()
        await("fresh session link") { links(panel).singleOrNull()?.let { it !== paused } == true }
        assertTrue(links(panel).single().performClick())
        assertWeb(launch(controller.get()), "https://example.net/new")
    }

    @Test fun aliasesAndNamedCommandsKeepUrlPayloadAndDoNotAddLinkSuggestions() = main { controller, panel ->
        val payload = "完整段落 https://example.org/p?q=a+b&keep=%2F  原样 + & %"
        listOf("inside $payload", "@${source.name} $payload").forEachIndexed { index, command ->
            panel.input.setText(command)
            await("explicit source command footer") { searchFooter(panel) != null }
            assertTrue(links(panel).isEmpty())
            if (index == 0) assertTrue(requireNotNull(searchFooter(panel)).performClick())
            else panel.input.onEditorAction(EditorInfo.IME_ACTION_SEARCH)
            assertSearch(launch(controller.get()), payload)
            assertEquals(command, panel.input.text.toString())
        }
    }

    @Test fun oddShortcutGridIsWiredOnLandingAndQueryWhileProviderFooterUpdatesKeepCards() {
        val gate = StandardAppSearchPackageManagerShadow.Gate().also { StandardAppSearchPackageManagerShadow.gate = it }
        main { controller, panel ->
            fun cards(): List<View> = shortcuts.mapNotNull { action(panel, it.name + "，") }
            fun assertGrid(values: List<View>) {
                assertEquals(3, values.size)
                val rows = values.groupBy { it.parent }
                assertEquals(listOf(1, 2), rows.values.map { it.size }.sorted())
                rows.keys.forEach { row -> assertSame(panel.results, (row as View).parent) }
                values.forEach { assertNotSame(panel.results, it.parent) }
            }
            await("three saved shortcuts on landing") { cards().size == 3 }
            assertGrid(cards())
            assertSame(panel.results, requireNotNull(action(panel, "发现入口，")).parent)

            panel.input.setText(owner)
            await("first local cards before app-search discovery finishes") {
                cards().size == 3 && action(panel, "咖啡地图，") != null && gate.entered.count == 0L &&
                    ReflectionHelpers.getField<Boolean>(controller.get(), "presentationComplete")
            }
            val first = cards().associateBy { it.contentDescription.toString().substringBefore('，') }
            assertGrid(first.values.toList())
            assertTrue("A known app package is a local search, not a web-link suggestion", links(panel).isEmpty())
            assertSame(panel.results, requireNotNull(action(panel, "咖啡地图，")).parent)
            gate.release.countDown()
            await("late provider adds its footer") { action(panel, "在应用中搜索，") != null }
            assertGrid(cards())
            cards().forEach { assertSame("Footer-only updates must retain both nested columns",
                first.getValue(it.contentDescription.toString().substringBefore('，')), it) }
            assertEquals(1, views(panel.results).count {
                it.isClickable && it.contentDescription?.toString()?.startsWith("使用 ${source.name} 搜索，") == true
            })
            assertSame(panel.results, requireNotNull(searchFooter(panel)).parent)
            assertTrue(requireNotNull(searchFooter(panel)).performClick())
            assertSearch(launch(controller.get()), owner)
        }
    }

    @Test fun completeUrlClassificationAndParagraphWebRoutingRemainDistinct() {
        val url = "https://example.org/path?keep=%2F"
        val paragraph = "$url  后续文字 + & %"
        assertEquals(SearchQueryParser.Kind.URL, SearchQueryParser.parse(url).kind)
        assertEquals(SearchQueryParser.Kind.URL, SearchQueryParser.parse("www.example.org/path").kind)
        assertEquals(SearchQueryParser.Kind.TEXT, SearchQueryParser.parse(paragraph).kind)
        assertEquals("Bare package names must remain searchable", SearchQueryParser.Kind.TEXT,
            SearchQueryParser.parse(owner).kind)
        assertEquals(SearchQueryParser.Kind.COMMAND,
            SearchQueryParser.parse("inside $paragraph", mapOf("inside" to source.id)).kind)
        val web = NativeRouteStore.Rule("web", "网页", "w", "https://search.example/?q={query}", "system")
        assertEquals(url, NativeRouteStore.resolve(url, web, listOf(web), false).url)
        assertEquals("https://search.example/?q=$owner",
            NativeRouteStore.resolve(owner, web, listOf(web), false).url)
        val encoded = URLEncoder.encode(paragraph, "UTF-8").replace("+", "%20")
        val resolved = NativeRouteStore.resolve(paragraph, web, listOf(web), false).url
        assertEquals("https://search.example/?q=$encoded", resolved)
        assertEquals(paragraph, URLDecoder.decode(resolved.substringAfter("?q="), "UTF-8"))
    }
}
