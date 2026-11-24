package dev.omniflow.omniflow

import android.Manifest
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.ImageView
import android.widget.Space
import android.widget.TextView
import java.util.concurrent.Future
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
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

/** Delivers completed Provider batches through real Main/presentBatch and Android views.
 * Background discovery is stopped after setup so batch ordering is controlled, not timing-based. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "zh-rCN-w320dp-h480dp-mdpi",
    shadows = [StandardAppSearchPackageManagerShadow::class, StandardAppSearchManagerShadow::class])
@LooperMode(LooperMode.Mode.PAUSED)
class SearchIncrementalResultFlowTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val owner = StandardAppSearchPackageManagerShadow.owner
    private lateinit var controller: ActivityController<SearchMainActivity>
    private val activity get() = controller.get()
    private lateinit var panel: FloatingSearchPanel
    private var suppliedGeneration = 0L
    private val defaultRule = NativeRouteStore.Rule("web", "网页搜索", "web",
        "https://example.org/search?q={query}", "system")

    private fun descendants(view: View): List<View> = buildList {
        add(view)
        if (view is ViewGroup) for (i in 0 until view.childCount) addAll(descendants(view.getChildAt(i)))
    }
    private fun card(title: String): View? = descendants(panel.results).firstOrNull {
        it.tag == "glass_result" && it.contentDescription?.toString()?.startsWith("$title，") == true
    }
    private fun invoke(name: String, vararg args: Any?): Any? = SearchMainActivity::class.java.declaredMethods
        .single { it.name == name }.apply { isAccessible = true }.invoke(activity, *args)
    private fun await(note: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12)
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS)
            if (condition()) return
            Thread.sleep(8)
        }
        fail("Timed out: $note; rows=" + descendants(panel.results).filterIsInstance<TextView>().map { it.text })
    }
    private fun assertSuppliedQueryCurrent() {
        assertEquals("The manual-batch fixture must not let background discovery replace its query",
            suppliedGeneration, ReflectionHelpers.getField<Long>(activity, "requestGeneration").toLong())
    }
    private fun finishPresentation() {
        await("presentation finished") { ReflectionHelpers.getField<Boolean>(activity, "presentationComplete") }
        assertSuppliedQueryCurrent()
    }
    private fun icons(): List<Future<*>> = ReflectionHelpers.getField(activity, "resultIconJobs")
    private fun finishIcons() {
        await("icon jobs finished") { icons().all { it.isDone } }
        shadowOf(Looper.getMainLooper()).idle()
        assertSuppliedQueryCurrent()
    }
    private fun newQuery(raw: String) {
        panel.input.setText(raw) // Exercises the real immediate action revocation.
        // scheduleSearch now starts an independent directory preparation on every cache miss.
        // cancelSearch deliberately leaves that task alive in production, so a manual-batch
        // fixture must cancel both; otherwise its completion starts an unrelated real query.
        invoke("cancelAppDirectory")
        invoke("cancelSearch") // Cancel discovery; only completed batches below are delivered.
        suppliedGeneration = ReflectionHelpers.getField(activity, "requestGeneration")
    }
    private fun deliver(items: List<NativeLocalSearch.Item>, pending: List<String> = emptyList(),
        contacts: Boolean = false, calendar: Boolean = false) {
        val batchClass = Class.forName("dev.omniflow.omniflow.SearchMainActivity\$QueryBatch")
        val constructor = batchClass.declaredConstructors.single { it.parameterCount == 8 }
            .apply { isAccessible = true }
        val raw = panel.input.text.toString()
        val status = NativeLocalSearch.Result(items, contacts, calendar,
            appDiscoveryStatus = "available", contactsStatus = "not_searched", calendarStatus = "not_searched")
        val batch = constructor.newInstance(SearchQueryParser.parse(raw), items, status, false,
            emptyList<String>(), null, pending, NativeLocalSearch.appDirectoryToken(app))
        invoke("presentBatch", raw, batch)
    }
    private fun compact(title: String, id: String = title) = NativeLocalSearch.Item("static_shortcut",
        title, "应用静态入口", shortcutId = id, contentId = "fingerprint-$id")
    private fun appResult(title: String = "示例应用") = NativeLocalSearch.Item("app", title,
        "应用 · $owner", packageName = owner, componentName = "$owner.MainActivity")
    private fun measure() {
        val decor = activity.window.decorView
        decor.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY))
        decor.layout(0, 0, 320, 480)
    }

    /** A real frame runs animation callbacks before traversal. Explicit layout/preDraw also makes
     * this contract deterministic when Robolectric has not scheduled a window traversal itself. */
    private fun finishPresentationAndLayout() {
        await("presentation and layout finished") {
            measure()
            activity.window.decorView.viewTreeObserver.dispatchOnPreDraw()
            ReflectionHelpers.getField<Boolean>(activity, "presentationComplete")
        }
        assertSuppliedQueryCurrent()
        measure()
    }
    private fun viewportOffset(view: View): Int {
        val child = IntArray(2); val viewport = IntArray(2)
        view.getLocationInWindow(child)
        panel.resultScroll.getLocationInWindow(viewport)
        return child[1] - viewport[1]
    }
    private fun firstVisible(items: List<NativeLocalSearch.Item>): View? = items.asSequence()
        .mapNotNull { card(it.title) }.firstOrNull { view ->
            val top = viewportOffset(view)
            top + view.height > panel.resultScroll.paddingTop &&
                top < panel.resultScroll.height - panel.resultScroll.paddingBottom
        }
    private fun scrolledRows(): List<NativeLocalSearch.Item> {
        newQuery("锚点")
        val rows = (1..20).map { index ->
            NativeLocalSearch.Item("setting", "锚点条目" + index.toString().padStart(2, '0'),
                "系统设置", settingId = "anchor-$index")
        }
        deliver(rows)
        finishPresentationAndLayout()
        assertTrue("Fixture must have a real visible viewport", panel.resultScroll.height > 0)
        assertTrue("Fixture must have enough content to scroll to its middle",
            panel.results.height > panel.resultScroll.height * 2)
        val middle = requireNotNull(card(rows[8].title))
        panel.resultScroll.scrollTo(0, panel.resultScroll.scrollY + viewportOffset(middle) +
            13 - panel.resultScroll.paddingTop)
        measure()
        assertTrue(panel.resultScroll.scrollY > 0)
        assertSame("The anchor is a partially visible middle result", middle, firstVisible(rows))
        assertEquals(panel.resultScroll.paddingTop - 13, viewportOffset(middle))
        return rows
    }

    @Before fun prepare() {
        StandardAppSearchPackageManagerShadow.resetState()
        shadowOf(app).denyPermissions(Manifest.permission.READ_CONTACTS, Manifest.permission.READ_CALENDAR)
        NativeLocalSearch.invalidateCaches()
        NativeRouteStore.save(app, listOf(defaultRule))
        OmniUiPreferences.write(app, SearchUiPreferences(defaultRuleId = defaultRule.id))
        controller = Robolectric.buildActivity(SearchMainActivity::class.java).setup().visible()
        panel = descendants(activity.window.decorView).filterIsInstance<FloatingSearchPanel>().single()
        await("configuration loaded") { ReflectionHelpers.getField<Boolean>(activity, "configurationReady") &&
            card("来源与快捷入口") != null }
        (invoke("getPermissionMonitor") as SearchPermissionStateMonitor).stop()
        ReflectionHelpers.getField<SearchLoadCoordinator>(activity, "personalLoader").cancel()
        invoke("cancelAppDirectory") // This fixture supplies batches; a warmup must not restart its query.
        invoke("cancelSearch")
        measure()
    }
    @After fun cleanup() {
        if (::controller.isInitialized) controller.pause().stop().destroy()
        StandardAppSearchPackageManagerShadow.resetState()
        NativeLocalSearch.invalidateCaches()
    }

    @Test fun slowProviderAddsRowsWithoutRecreatingExistingCardsOrRebindingTheirIcons() {
        newQuery("示例")
        val appItem = appResult()
        val first = compact("扫一扫")
        val second = compact("付款码")
        deliver(listOf(appItem, first, second), pending = listOf("联系人"))
        finishPresentation(); finishIcons()
        val appCard = requireNotNull(card(appItem.title))
        val icon = descendants(appCard).filterIsInstance<ImageView>().first()
        val marker = ColorDrawable(Color.MAGENTA)
        icon.setImageDrawable(marker)
        val oldFirst = requireNotNull(card(first.title))
        val oldSecond = requireNotNull(card(second.title))
        val pair = oldFirst.parent
        val jobs = icons().size

        deliver(listOf(appItem.copy(rank = 2, matchType = "alias"), first, second,
            compact("乘车码"), NativeLocalSearch.Item("setting", "系统设置", "设置", settingId = "settings")))
        finishPresentation(); measure()

        assertSame(appCard, card(appItem.title))
        assertSame(icon, descendants(appCard).filterIsInstance<ImageView>().first())
        assertSame("Retained card did not rebind its icon", marker, icon.drawable)
        assertEquals(jobs, icons().size)
        assertSame(oldFirst, card(first.title)); assertSame(oldSecond, card(second.title))
        assertSame(pair, oldFirst.parent); assertSame(pair, oldSecond.parent)
        assertEquals(oldFirst.width, oldSecond.width)
        assertSame(panel.results, appCard.parent)
        val odd = requireNotNull(card("乘车码"))
        assertTrue((odd.parent as ViewGroup).getChildAt(1) is Space)
        assertNotNull(card("使用 网页搜索 搜索"))
        assertFalse(descendants(panel.results).filterIsInstance<TextView>().any { "正在补充" in it.text })
    }

    @Test fun removalAndReorderingReuseLeafViewsAndRebuildOnlyTheirTwoColumnGrouping() {
        newQuery("入口")
        val a = compact("入口甲"); val b = compact("入口乙"); val c = compact("入口丙")
        val d = compact("入口丁"); val appItem = appResult()
        deliver(listOf(a, b, c, appItem, d)); finishPresentation(); finishIcons()
        val original = listOf(a, b, c, appItem, d).associate { it.title to requireNotNull(card(it.title)) }
        deliver(listOf(c, a, appItem)); finishPresentation(); measure()
        assertSame(original[c.title], card(c.title)); assertSame(original[a.title], card(a.title))
        assertSame(original[appItem.title], card(appItem.title))
        assertNull(card(b.title)); assertNull(card(d.title))
        val pair = requireNotNull(card(c.title)).parent as ViewGroup
        assertSame(original[c.title], pair.getChildAt(0)); assertSame(original[a.title], pair.getChildAt(1))
        assertTrue(requireNotNull(card(appItem.title)).width > requireNotNull(card(a.title)).width)
        original.getValue(b.title).performClick()
        original.getValue(d.title).performClick()
        assertNull(shadowOf(activity).nextStartedActivity)
        val surfaces = panel.glassSurfaces()
        assertFalse(pair in surfaces)
        assertEquals(surfaces.size, surfaces.distinct().size)
    }

    @Test fun queryChangeImmediatelyRevokesOldActionsThenRetainedCardUsesTheNewQueryGuard() {
        newQuery("旧查询")
        val item = appResult()
        deliver(listOf(item)); finishPresentation(); finishIcons()
        val original = requireNotNull(card(item.title))
        newQuery("新查询")
        assertFalse(original.isEnabled)
        original.performLongClick()
        assertNull("Even forcing the disabled old listener cannot launch", shadowOf(activity).nextStartedActivity)

        deliver(listOf(item)); finishPresentation()
        assertSame("Completed icon and unchanged content can survive a new query", original, card(item.title))
        assertTrue(original.isEnabled)
        assertTrue(original.performLongClick())
        val handoff = requireNotNull(shadowOf(activity).nextStartedActivity)
        assertEquals(SearchAppearanceEditorActivity::class.java.name, handoff.component?.className)
        assertEquals("app:$owner", handoff.getStringExtra("target_key"))
        assertNull(shadowOf(activity).nextStartedActivity)
    }

    @Test fun inputConnectionEnqueuesWithinItsEventAndSupersededRowsStayInert() {
        newQuery("旧查询")
        val previous = appResult("旧查询命中")
        deliver(listOf(previous)); finishPresentation(); finishIcons()
        val oldCard = requireNotNull(card(previous.title))
        val oldListeners: Any = ReflectionHelpers.getField(oldCard, "mListenerInfo")
        val oldClick: View.OnClickListener = ReflectionHelpers.getField(oldListeners, "mOnClickListener")
        val oldLongClick: View.OnLongClickListener = ReflectionHelpers.getField(oldListeners, "mOnLongClickListener")
        val priorListener = SearchQueryTelemetry.listener
        val events = CopyOnWriteArrayList<SearchQueryTelemetry.Event>()
        try {
            SearchQueryTelemetry.listener = { events += it }
            SearchQueryTelemetry.arm("input-connection-immediate-dispatch")
            panel.input.requestFocus()
            val connection = requireNotNull(panel.input.onCreateInputConnection(EditorInfo()))
            assertTrue(connection.setSelection(0, panel.input.length()))
            assertTrue(connection.commitText("中间输入", 1))
            val intermediate = ReflectionHelpers.getField<Long>(activity, "requestGeneration")
            // Deliberately no main-Looper drain: this observes the real TextWatcher/submit
            // boundary inside InputConnection dispatch, without a wall-clock assertion.
            assertTrue("The input event must enqueue its worker before returning",
                events.any { it.generation == intermediate && it.stage == "query_enqueued" })
            assertFalse(oldCard.isEnabled)

            assertTrue(connection.setSelection(0, panel.input.length()))
            assertTrue(connection.commitText("当前输入", 1))
            val current = ReflectionHelpers.getField<Long>(activity, "requestGeneration")
            assertTrue(current > intermediate)
            assertTrue("Replacement input must also enqueue before any UI queue drain",
                events.any { it.generation == current && it.stage == "query_enqueued" })
            assertTrue(events.any { it.generation == intermediate && it.stage == "superseded" })
            assertFalse(oldCard.isEnabled)
            oldCard.performClick(); oldCard.performLongClick()
            assertNull("Old actions remain revoked during immediate replacement", shadowOf(activity).nextStartedActivity)

            // Reuse this fixture's controlled completed-batch boundary. Stop both independent
            // discovery and query work before draining; their obsolete UI posts must not win.
            invoke("cancelAppDirectory"); invoke("cancelSearch")
            suppliedGeneration = ReflectionHelpers.getField(activity, "requestGeneration")
            val latest = appResult("当前输入命中")
            deliver(listOf(latest)); finishPresentation(); finishIcons()
            assertEquals("当前输入", panel.input.text.toString())
            assertNull("Superseded rows must not reappear after the UI queue drains", card(previous.title))
            assertFalse(oldCard.isAttachedToWindow)
            // Invoke the captured stale handlers directly. Framework performLongClick would
            // try a default context menu after the guard returns false on this detached View.
            oldClick.onClick(oldCard)
            assertFalse(oldLongClick.onLongClick(oldCard))
            assertNull("Detached old listeners cannot execute either", shadowOf(activity).nextStartedActivity)
            assertTrue(requireNotNull(card(latest.title)).isEnabled)
            assertTrue(requireNotNull(card(latest.title)).performLongClick())
            val handoff = requireNotNull(shadowOf(activity).nextStartedActivity)
            assertEquals(SearchAppearanceEditorActivity::class.java.name, handoff.component?.className)
            assertEquals("app:$owner", handoff.getStringExtra("target_key"))
            assertNull(shadowOf(activity).nextStartedActivity)
        } finally {
            SearchQueryTelemetry.cancel()
            SearchQueryTelemetry.listener = priorListener
        }
    }

    @Test fun permissionWithdrawalRemovesSensitiveRowsBeforeNewCardsAreBoundInLaterFrames() {
        shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS, Manifest.permission.READ_CALENDAR)
        newQuery("人物")
        val contact = NativeLocalSearch.Item("contact", "联系人甲", "联系人", id = 71, lookupKey = "lookup-71")
        val event = NativeLocalSearch.Item("calendar", "日程甲", "日程", id = 72)
        val retained = compact("保留入口")
        deliver(listOf(contact, event, retained), contacts = true, calendar = true); finishPresentation()
        val oldContact = requireNotNull(card(contact.title)); val oldEvent = requireNotNull(card(event.title))
        val retainedCard = requireNotNull(card(retained.title))

        shadowOf(app).denyPermissions(Manifest.permission.READ_CONTACTS, Manifest.permission.READ_CALENDAR)
        val additions = (1..16).map { compact("新入口$it") }
        // Deliberately stale Provider grants: presentBatch must re-read the actual permission.
        deliver(listOf(contact, event, retained) + additions, contacts = true, calendar = true)
        assertNull(card(contact.title)); assertNull(card(event.title))
        assertSame(retainedCard, card(retained.title))
        assertTrue(additions.count { card(it.title) != null } <= SearchPerformancePolicy.MAX_BINDS_PER_FRAME)
        oldContact.performClick(); oldEvent.performClick()
        assertNull(shadowOf(activity).nextStartedActivity)
        finishPresentation()
        assertTrue(additions.all { card(it.title) != null })
        assertNull(card(contact.title)); assertNull(card(event.title))
    }

    @Test fun changedBoundTargetAndDifferentShortcutSourceNeverReuseTheOldAction() {
        newQuery("扫一扫")
        val oldRule = NativeRouteStore.Rule("custom", "扫一扫", "", "example-shortcuts://scan/one",
            "specifiedApp", actionType = "deepLink", packageName = owner, showInDock = false)
        fun configured(rule: NativeRouteStore.Rule) = NativeLocalSearch.Item("configured_shortcut",
            rule.name, "已保存入口", routeRuleId = rule.id).bindConfiguredRoute(rule)
        deliver(listOf(configured(oldRule))); finishPresentation()
        val old = requireNotNull(card(oldRule.name))
        deliver(listOf(configured(oldRule.copy(urlTemplate = "example-shortcuts://scan/two")))); finishPresentation()
        assertNotSame(old, card(oldRule.name))
        old.performClick()
        assertNull(shadowOf(activity).nextStartedActivity)

        val static = compact("共享名称", "shared")
        deliver(listOf(static)); finishPresentation()
        val staticCard = requireNotNull(card(static.title))
        deliver(listOf(static.copy(kind = "shortcut"))); finishPresentation()
        assertNotSame(staticCard, card(static.title))
        staticCard.performClick()
        assertNull(shadowOf(activity).nextStartedActivity)
    }

    @Test fun gestureKeepsOrderWhileRemovingRevokedCardsAndAppliesRanksAfterRelease() {
        newQuery("入口")
        val a = compact("入口甲"); val b = compact("入口乙"); val removed = compact("移除入口")
        deliver(listOf(a, b, removed)); finishPresentation(); measure()
        val first = requireNotNull(card(a.title)); val second = requireNotNull(card(b.title))
        val down = android.view.MotionEvent.obtain(0, 0, android.view.MotionEvent.ACTION_DOWN, 20f, 20f, 0)
        panel.resultScroll.dispatchTouchEvent(down); down.recycle()
        deliver(listOf(b, a)); finishPresentation(); measure()
        assertNull(card(removed.title))
        assertSame(first, (first.parent as ViewGroup).getChildAt(0))
        assertSame(second, (second.parent as ViewGroup).getChildAt(1))
        val cancel = android.view.MotionEvent.obtain(0, 10, android.view.MotionEvent.ACTION_CANCEL, 20f, 20f, 0)
        panel.resultScroll.dispatchTouchEvent(cancel); cancel.recycle()
        shadowOf(Looper.getMainLooper()).idleFor(160, TimeUnit.MILLISECONDS)
        finishPresentation(); measure()
        assertSame(second, (second.parent as ViewGroup).getChildAt(0))
        assertSame(first, (first.parent as ViewGroup).getChildAt(1))
    }

    @Test fun sameQueryReorderWithoutNewCardsKeepsScrolledIdentityAndViewportOffsetAfterLayout() {
        val rows = scrolledRows()
        val anchor = requireNotNull(firstVisible(rows))
        val offset = viewportOffset(anchor)
        val before = rows.associate { it.title to requireNotNull(card(it.title)) }
        val reordered = rows.drop(3) + rows.take(3)

        // All identities/signatures already exist: SearchFrameBatcher completes synchronously.
        // Moving child views requests a future layout; their old top cannot be used as the new top.
        deliver(reordered)
        assertTrue(panel.results.isLayoutRequested)
        finishPresentationAndLayout()

        before.forEach { (title, view) -> assertSame("No new card should mask the zero-addition path", view, card(title)) }
        assertSame("Reordering must keep the same first visible result", anchor, firstVisible(reordered))
        assertEquals("The anchor's pixel offset within the viewport must survive layout", offset, viewportOffset(anchor))
        assertSuppliedQueryCurrent()
    }

    @Test fun sameQueryPrependKeepsScrolledIdentityAndViewportOffsetAfterLayout() {
        val rows = scrolledRows()
        val anchor = requireNotNull(firstVisible(rows))
        val offset = viewportOffset(anchor)
        val extra = (1..4).map { index ->
            NativeLocalSearch.Item("setting", "锚点新增$index", "系统设置", settingId = "prepend-$index")
        }
        val enlarged = extra + rows

        deliver(enlarged)
        finishPresentationAndLayout()

        assertTrue(extra.all { card(it.title) != null })
        assertSame("New rows above the viewport must not displace its visible identity", anchor, firstVisible(enlarged))
        assertEquals("Prepending must preserve the partial card's viewport offset", offset, viewportOffset(anchor))
        assertSuppliedQueryCurrent()
    }

    @Test fun detectedLinkAndFooterRemainFullWidthDuringPartialResultUpdates() {
        newQuery("参考 https://example.org/read?x=1 后续说明")
        deliver(listOf(compact("入口甲")), pending = listOf("联系人")); finishPresentation()
        deliver(listOf(compact("入口乙"), compact("入口甲"), compact("入口丙"))); finishPresentation(); measure()
        val link = requireNotNull(card("打开链接"))
        val footer = requireNotNull(card("使用 网页搜索 搜索"))
        assertSame(panel.results, link.parent); assertSame(panel.results, footer.parent)
        assertTrue(link.width > requireNotNull(card("入口甲")).width)
        assertEquals(1, descendants(panel.results).count { it.contentDescription?.toString()?.startsWith("打开链接，") == true })
        assertEquals(1, descendants(panel.results).count { it.contentDescription?.toString()?.startsWith("使用 网页搜索 搜索，") == true })
        val odd = requireNotNull(card("入口丙")).parent as ViewGroup
        assertTrue(odd.getChildAt(1) is Space)
    }
}
