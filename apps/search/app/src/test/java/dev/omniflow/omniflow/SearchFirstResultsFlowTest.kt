package dev.omniflow.omniflow

import android.Manifest
import android.app.AlertDialog
import android.content.ComponentName
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.content.pm.ShortcutInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.CancellationSignal
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.ListView
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONArray
import org.json.JSONObject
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
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowAlertDialog
import org.robolectric.shadows.ShadowApplicationPackageManager
import org.robolectric.shadows.ShadowContentResolver
import org.robolectric.shadows.ShadowLauncherApps
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.util.ReflectionHelpers

/** Real Main scheduling, provider merging and card delivery with controlled Android boundaries.
 * Gates assert ordering, never a wall-clock performance claim or a real third-party launch. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "zh-rCN-w360dp-h800dp-mdpi",
    instrumentedPackages = ["dev.omniflow.omniflow.NativeLocalSearch"],
    shadows = [SearchColdPinyinShadow::class, SearchFirstResultsPackageShadow::class])
@LooperMode(LooperMode.Mode.PAUSED)
class SearchFirstResultsFlowTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private var controller: ActivityController<SearchMainActivity>? = null
    private val activity get() = requireNotNull(controller).get()
    private lateinit var panel: FloatingSearchPanel
    private val jobs = mutableListOf<FutureTask<*>>()

    @Before fun prepare() {
        SearchColdPinyinShadow.resetState()
        SearchFirstResultsPackageShadow.resetState()
        NativeLocalSearch.invalidateCaches()
        SearchColdPinyinShadow.requireControlledSandbox()
        shadowOf(app).denyPermissions(Manifest.permission.READ_CONTACTS, Manifest.permission.READ_CALENDAR)
        OmniUiPreferences.write(app, SearchUiPreferences())
        NativeRouteStore.save(app, NativeRouteStore.defaults())
    }

    @After fun cleanup() {
        SearchFirstResultsPackageShadow.scanGate?.release?.countDown()
        SearchFirstResultsPackageShadow.aliasGate?.release?.countDown()
        SearchColdPinyinShadow.gate?.release?.countDown()
        controller?.let {
            val providers: Any = ReflectionHelpers.getField(it.get(), "providers")
            val workers: Map<String, ThreadPoolExecutor> = ReflectionHelpers.getField(providers, "workers")
            val directory: SearchLoadCoordinator = ReflectionHelpers.getField(it.get(), "appDirectoryLoader")
            val directoryWorker: ThreadPoolExecutor = ReflectionHelpers.getField(directory, "worker")
            it.pause().stop().destroy()
            workers.values.forEach { worker -> worker.awaitTermination(5, TimeUnit.SECONDS) }
            directoryWorker.awaitTermination(5, TimeUnit.SECONDS)
        }
        jobs.forEach { runCatching { it.get(5, TimeUnit.SECONDS) } }
        SearchFirstResultsPackageShadow.resetState()
        SearchColdPinyinShadow.resetState()
        NativeLocalSearch.invalidateCaches()
    }

    private fun views(view: View): List<View> = buildList {
        add(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) addAll(views(view.getChildAt(index)))
    }
    private fun text() = if (::panel.isInitialized)
        views(panel.results).filterIsInstance<TextView>().joinToString("\n") { it.text.toString() } else "<no panel>"
    private fun card(title: String): View? = views(panel.results).firstOrNull {
        it.tag == "glass_result" && it.isEnabled && it.contentDescription?.toString()?.startsWith("$title，") == true
    }
    private fun await(note: String, ready: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12)
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS)
            if (ready()) return
            Thread.sleep(8)
        }
        fail("Timed out: $note; rows=${text()}; scans=${SearchFirstResultsPackageShadow.scans}; " +
            "aliasCalls=${SearchFirstResultsPackageShadow.aliasCalls}; ${SearchColdPinyinShadow.diagnostics()}")
    }
    private fun <T> background(block: () -> T): T {
        val job = FutureTask { block() }
        jobs += job
        Thread(job, "test-first-results").apply { isDaemon = true }.start()
        return job.get(5, TimeUnit.SECONDS)
    }
    private fun warmNames() = background { NativeLocalSearch.prepareAppNames(app, CancellationSignal()) }
    private fun openMain() {
        controller = Robolectric.buildActivity(SearchMainActivity::class.java).setup().visible()
        panel = views(activity.window.decorView).filterIsInstance<FloatingSearchPanel>().single()
        await("configuration ready") { ReflectionHelpers.getField<Boolean>(activity, "configurationReady") }
        // Permission-specific tests below drive the system grant and real presentBatch directly.
        // Unrelated assistant polling must not change the query ordering under test.
        (invoke("getPermissionMonitor") as SearchPermissionStateMonitor).stop()
    }
    private fun invoke(name: String, vararg args: Any?): Any? = SearchMainActivity::class.java.declaredMethods
        .single { it.name == name }.apply { isAccessible = true }.invoke(activity, *args)
    private fun gateAlias(): SearchFirstResultsPackageShadow.Gate {
        background { SearchAppChoices.update(app, null, SearchPersonalPolicy.AppChoice(
            SearchFirstResultsPackageShadow.NOTES, "Wei Notes", alias = "wei notes")) }
        return SearchFirstResultsPackageShadow.Gate().also { SearchFirstResultsPackageShadow.aliasGate = it }
    }
    private fun lastBatch(): Any {
        val presented: Any = ReflectionHelpers.getField(activity, "lastPresented")
        return ReflectionHelpers.getField(presented, "batch")
    }
    private fun status(): NativeLocalSearch.Result = ReflectionHelpers.getField(lastBatch(), "status")

    @Test fun warmApplicationsAndTheNextQueryDoNotWaitForBlockedPackageRefresh() {
        warmNames()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(61))
        val gate = SearchFirstResultsPackageShadow.Gate().also { SearchFirstResultsPackageShadow.scanGate = it }
        openMain()
        await("directory refresh is blocked") { gate.entered.count == 0L }
        panel.input.setText("wei")
        await("warm app card while PackageManager is blocked") { card("Wei Notes") != null }
        assertEquals(1L, gate.release.count)
        assertTrue(text().contains("正在补充"))
        val first = requireNotNull(card("Wei Notes"))
        panel.input.setText("Notes")
        assertFalse("Input immediately revokes old actions", first.isEnabled)
        await("new query publishes without waiting for the old scan") {
            card("Wei Notes") != null && panel.input.text.toString() == "Notes"
        }
        assertEquals(1L, gate.release.count)
        assertNull(card("微讯"))
        assertNull(shadowOf(activity).nextStartedActivity)
    }

    @Test fun blockedAliasResolutionCannotDelayApplicationFirstBatchOrNextQuery() {
        warmNames()
        val gate = gateAlias()
        val phonetic = SearchColdPinyinShadow.Gate().also { SearchColdPinyinShadow.gate = it }
        openMain()
        panel.input.setText("wei")
        await("application card and pending alias boundary") {
            card("Wei Notes") != null && gate.entered.count == 0L && phonetic.entered.count == 0L
        }
        assertTrue(text().contains("应用别名"))
        assertTrue(text().contains("仍在搜索"))
        val first = requireNotNull(card("Wei Notes"))
        panel.input.setText("Notes")
        assertFalse(first.isEnabled)
        await("second cache-only batch bypasses occupied alias lane") { card("Wei Notes") != null }
        assertEquals("Notes", panel.input.text.toString())
        assertEquals(1L, gate.release.count)
        assertEquals(1L, phonetic.release.count)
        assertNull(card("微讯"))
        assertNull(shadowOf(activity).nextStartedActivity)
    }

    @Test fun savedPickedAndStaticEntriesDoNotWaitForBlockedAliasesOrIcu() {
        warmNames()
        val owner = SearchFirstResultsPackageShadow.NOTES
        background {
            val target = Intent(Intent.ACTION_VIEW).setComponent(ComponentName(owner, "$owner.SavedTarget"))
            val serialized = NativePickedShortcutStore.capture(owner, target)
            NativePickedShortcutStore.add(app, NativePickedShortcutStore.Draft("Wei Saved Picked", owner, serialized),
                "Wei Saved Picked")
            val ref = StaticShortcutPolicy.Ref(owner, "$owner.Main", "saved-static", "a".repeat(64),
                "Wei Saved Static", "Wei Notes")
            // Valid stored reference fixture; searching it does not claim the publisher was
            // installed or that a shortcut save/dispatch was verified on an Android device.
            val raw = JSONObject().put("schemaVersion", 1).put("entries",
                JSONArray().put(JSONObject(NativeStaticShortcutStore.encodeRef(ref)))).toString()
            assertTrue(app.getSharedPreferences("search_static_shortcut_refs_v1", Context.MODE_PRIVATE)
                .edit().putString("refs", raw).commit())
        }
        val alias = gateAlias()
        val phonetic = SearchColdPinyinShadow.Gate().also { SearchColdPinyinShadow.gate = it }
        openMain()
        panel.input.setText("wei")
        await("saved entry sources finish independently of blocked alias and ICU calls") {
            alias.entered.count == 0L && phonetic.entered.count == 0L &&
                card("Wei Notes") != null && card("Wei Saved Picked") != null && card("Wei Saved Static") != null
        }
        assertEquals(1L, alias.release.count)
        assertEquals(1L, phonetic.release.count)
        assertTrue(text().contains("应用别名"))
        assertTrue(text().contains("拼音匹配"))
        assertNull(shadowOf(activity).nextStartedActivity)
    }

    @Test fun coldDirectoryShowsPendingAndCompletesOnlyTheCurrentlyTypedQuery() {
        val gate = SearchFirstResultsPackageShadow.Gate().also { SearchFirstResultsPackageShadow.scanGate = it }
        openMain()
        await("cold discovery started") { gate.entered.count == 0L }
        panel.input.setText("wei")
        await("cold query has a truthful pending state") { text().contains("正在补充") }
        assertNull(card("Wei Notes"))
        assertFalse(text().contains("暂时没有本机结果"))
        panel.input.setText("Notes")
        await("replacement query remains pending") { text().contains("正在补充") }
        gate.release.countDown()
        await("directory completion searches current input") { card("Wei Notes") != null }
        await("current query finishes") { !text().contains("正在补充") }
        assertEquals("Notes", panel.input.text.toString())
        assertNull("The previous wei query cannot return phonetic matches", card("微讯"))
        assertNull(shadowOf(activity).nextStartedActivity)
    }

    @Test fun lateAliasesCannotReplaceAlreadyDeliveredPhoneticMatches() {
        warmNames()
        val gate = gateAlias()
        openMain()
        panel.input.setText("wei")
        await("phonetic completes before blocked aliases") {
            gate.entered.count == 0L && card("Wei Notes") != null && card("微讯") != null
        }
        val phoneticCard = requireNotNull(card("微讯"))
        assertTrue(text().contains("应用别名"))
        gate.release.countDown()
        await("late alias result accepted") { !text().contains("正在补充") }
        assertSame("An alias completion must not roll back phonetic results",
            phoneticCard, card("微讯"))
        assertNotNull(card("Wei Notes"))
        assertEquals(1, views(panel.results).count {
            it.tag == "glass_result" && it.contentDescription?.toString()?.startsWith("微讯，") == true
        })
        assertNull(shadowOf(activity).nextStartedActivity)
    }

    @Test fun repeatedHardInvalidationDuringColdPreparationRetriesForTheActiveQuery() {
        val gate = SearchFirstResultsPackageShadow.Gate().also { SearchFirstResultsPackageShadow.scanGate = it }
        openMain()
        await("first preparation is inside PackageManager") { gate.entered.count == 0L }
        panel.input.setText("Notes")
        await("active query is waiting for its directory") { text().contains("正在补充") }
        assertNull(card("Wei Notes"))
        // Both the process package observer and the foreground observer can invalidate while
        // a Binder call is in flight. Drive their shared production hook without resetting Main.
        NativeLocalSearch.invalidateCaches()
        NativeLocalSearch.invalidateCaches()
        SearchFirstResultsPackageShadow.scanGate = null
        gate.release.countDown()
        await("cancelled old preparation is retried for the still-active query") { card("Wei Notes") != null }
        await("replacement directory and current providers finish") { !text().contains("正在补充") }
        assertTrue("The invalidated scan cannot be reused as the new directory",
            SearchFirstResultsPackageShadow.scans.get() >= 2)
        assertFalse(NativeLocalSearch.appNamesNeedRefresh(app))
        assertEquals("Notes", panel.input.text.toString())
        assertNull(card("微讯"))
        assertNull(shadowOf(activity).nextStartedActivity)
    }

    @Test fun directoryCompletionDefersRefreshUntilTheCurrentAppMenuIsDismissed() {
        val owner = SearchFirstResultsPackageShadow.NOTES
        val publisher = object : ContextWrapper(app) { override fun getPackageName() = owner }
        val launcher = app.getSystemService(Context.LAUNCHER_APPS_SERVICE) as LauncherApps
        val launcherShadow = Shadow.extract<ShadowLauncherApps>(launcher)
        launcherShadow.setHasShortcutHostPermission(true)
        launcherShadow.addDynamicShortcut(ShortcutInfo.Builder(publisher, "action")
            .setShortLabel("Wei Action").setActivity(ComponentName(owner, "$owner.Main"))
            .setIntent(Intent(Intent.ACTION_VIEW).setComponent(ComponentName(owner, "$owner.Target"))).build())
        val gate = SearchFirstResultsPackageShadow.Gate().also { SearchFirstResultsPackageShadow.scanGate = it }
        openMain()
        await("cold directory scan has started") { gate.entered.count == 0L }
        val directory: SearchLoadCoordinator = ReflectionHelpers.getField(activity, "appDirectoryLoader")
        var menu: AlertDialog? = null
        var publishedGeneration = -1L
        synchronized(directory) {
            // SearchLoadCoordinator.current() needs this monitor after prepareAppNames returns.
            // Hold only the completion notification: the real immutable snapshot can publish,
            // and the actual query worker, UI and independent menu loader continue normally.
            SearchFirstResultsPackageShadow.scanGate = null
            gate.release.countDown()
            await("names are published before the preparation completion notification") {
                !NativeLocalSearch.appNamesNeedRefresh(app)
            }
            panel.input.setText("wei")
            await("current query has a usable app card from the new snapshot") { card("Wei Notes") != null }
            assertEquals("available", status().appDiscoveryStatus)
            publishedGeneration = ReflectionHelpers.getField(activity, "requestGeneration")
            val button = views(panel.results).first {
                it.isClickable && it.isEnabled && it.contentDescription?.toString() == "Wei Notes，快捷入口"
            }
            assertTrue(button.performClick())
            menu = requireNotNull(ShadowAlertDialog.getLatestAlertDialog())
            await("shortcut menu is ready while the directory notification is held") {
                val list = views(requireNotNull(menu).window!!.decorView).filterIsInstance<ListView>().single()
                requireNotNull(menu).isShowing && list.isEnabled && list.adapter?.count == 1
            }
        }
        await("directory completion notification has been consumed") {
            ReflectionHelpers.getField<CancellationSignal?>(activity, "directorySignal") == null
        }
        assertEquals("Directory completion must not restart a query with an active menu",
            publishedGeneration, ReflectionHelpers.getField<Long>(activity, "requestGeneration").toLong())
        val opened = requireNotNull(menu)
        assertTrue("A ready, current app menu must survive redundant directory completion", opened.isShowing)
        val list = views(opened.window!!.decorView).filterIsInstance<ListView>().single()
        assertTrue(list.isEnabled)
        assertEquals("Wei Action", (list.adapter.getItem(0) as SearchAppShortcuts.Row).title)
        assertTrue("The refresh is deferred, not dropped",
            ReflectionHelpers.getField<Boolean>(activity, "directoryRefreshPending"))
        opened.dismiss()
        await("dismissing the menu refreshes the still-current query") {
            val generation = ReflectionHelpers.getField<Long>(activity, "requestGeneration")
            val rows = ReflectionHelpers.getField<Any?>(activity, "boundRows")
            generation > publishedGeneration && card("Wei Notes") != null &&
                ReflectionHelpers.getField<Boolean>(activity, "presentationComplete") && rows != null &&
                ReflectionHelpers.getField<String>(rows, "raw") == "wei" &&
                ReflectionHelpers.getField<Long>(rows, "generation") == generation
        }
        assertEquals("wei", panel.input.text.toString())
        assertFalse(ReflectionHelpers.getField<Boolean>(activity, "directoryRefreshPending"))
        assertNull(shadowOf(activity).nextStartedActivity)
    }

    @Test fun appsOnlyPermissionAbsenceDoesNotSuppressPersonalProvidersAndRevocationStillWins() {
        shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS, Manifest.permission.READ_CALENDAR)
        OmniUiPreferences.write(app, SearchUiPreferences(scopes = SearchScopes(contacts = true, calendar = true)))
        ShadowContentResolver.registerProviderInternal("com.android.contacts", PersonalProvider(false))
        ShadowContentResolver.registerProviderInternal("com.android.calendar", PersonalProvider(true))
        warmNames()
        val alias = gateAlias()
        val phonetic = SearchColdPinyinShadow.Gate().also { SearchColdPinyinShadow.gate = it }
        openMain()
        // Assert the aggregation contract independently of whether the now-separate local
        // source beats a personal provider. All three samples are real production source reads.
        val permissionSamples = background {
            listOf(NativeLocalSearch.JointSource.APPS_CACHED, NativeLocalSearch.JointSource.CONTACTS,
                NativeLocalSearch.JointSource.CALENDAR).map { source ->
                NativeLocalSearch.searchJoint(app, "wei", CancellationSignal(),
                    SearchScopes(contacts = true, calendar = true), source).result
            }
        }
        assertFalse(permissionSamples.first().contactsGranted)
        assertFalse(permissionSamples.first().calendarGranted)
        val merged = invoke("mergedQueryStatus", permissionSamples) as NativeLocalSearch.Result
        assertTrue("An app cache has no evidence that contacts permission was denied", merged.contactsGranted)
        assertTrue("An app cache has no evidence that calendar permission was denied", merged.calendarGranted)
        panel.input.setText("wei")
        await("personal providers merge while aliases and phonetic remain blocked") {
            alias.entered.count == 0L && phonetic.entered.count == 0L &&
                card("Wei Notes") != null && card("Wei Person") != null && card("Wei Meeting") != null
        }
        assertTrue(status().contactsGranted)
        assertTrue(status().calendarGranted)
        assertEquals(1L, alias.release.count)
        assertEquals(1L, phonetic.release.count)
        val completed = lastBatch()
        shadowOf(app).denyPermissions(Manifest.permission.READ_CONTACTS, Manifest.permission.READ_CALENDAR)
        // A provider batch queued before revocation still goes through the real delivery gate.
        invoke("presentBatch", "wei", completed)
        assertNull(card("Wei Person"))
        assertNull(card("Wei Meeting"))
        assertNotNull(card("Wei Notes"))
        assertFalse(status().contactsGranted)
        assertFalse(status().calendarGranted)
        assertNull(shadowOf(activity).nextStartedActivity)
    }

    private class PersonalProvider(private val events: Boolean) : ContentProvider() {
        override fun onCreate() = true
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                           selectionArgs: Array<out String>?, sortOrder: String?): Cursor =
            MatrixCursor(requireNotNull(projection)).apply {
                if (events) addRow(arrayOf<Any>(30L, "Wei Meeting"))
                else if (uri.path.orEmpty().contains("phones")) addRow(arrayOf<Any>(9L, "Wei Person", "1234", "person-9"))
                else addRow(arrayOf<Any>(9L, "Wei Person", "person-9"))
            }
    }
}

@Implements(className = "android.app.ApplicationPackageManager", isInAndroidSdk = false)
class SearchFirstResultsPackageShadow : ShadowApplicationPackageManager() {
    @Implementation override fun queryIntentActivities(intent: Intent, flags: Int): MutableList<ResolveInfo> {
        if (intent.action == Intent.ACTION_MAIN && intent.categories?.contains(Intent.CATEGORY_LAUNCHER) == true) {
            scans.incrementAndGet()
            if (intent.`package` == null) scanGate?.awaitRelease()
            return listOf(row(CHAT, "微讯"), row(NOTES, "Wei Notes"))
                .filter { intent.`package` == null || intent.`package` == it.activityInfo.packageName }.toMutableList()
        }
        return super.queryIntentActivities(intent, flags)
    }
    @Implementation fun queryIntentActivities(intent: Intent, flags: PackageManager.ResolveInfoFlags): MutableList<ResolveInfo> =
        queryIntentActivities(intent, flags.value.toInt())
    @Implementation override fun getLaunchIntentForPackage(packageName: String): Intent? {
        if (packageName != NOTES && packageName != CHAT) return super.getLaunchIntentForPackage(packageName)
        aliasCalls.incrementAndGet()
        aliasGate?.awaitRelease()
        return Intent(Intent.ACTION_MAIN).setComponent(ComponentName(packageName, "$packageName.Main"))
    }
    @Implementation override fun getApplicationInfo(packageName: String, flags: Int): ApplicationInfo =
        if (packageName == NOTES || packageName == CHAT) row(packageName, if (packageName == NOTES) "Wei Notes" else "微讯")
            .activityInfo.applicationInfo else super.getApplicationInfo(packageName, flags)

    class Gate {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        fun awaitRelease() {
            entered.countDown()
            while (release.count != 0L) {
                try { release.await(50, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) {
                    // The platform boundary intentionally ignores interruption; cleanup always releases it.
                }
            }
        }
    }
    companion object {
        const val CHAT = "org.example.firstresults.chat"
        const val NOTES = "org.example.firstresults.notes"
        val scans = AtomicInteger()
        val aliasCalls = AtomicInteger()
        @Volatile var scanGate: Gate? = null
        @Volatile var aliasGate: Gate? = null
        private fun row(owner: String, label: String) = ResolveInfo().apply {
            nonLocalizedLabel = label
            activityInfo = ActivityInfo().apply {
                packageName = owner; name = "$owner.Main"; enabled = true; exported = true
                nonLocalizedLabel = label
                applicationInfo = ApplicationInfo().apply { packageName = owner; enabled = true; nonLocalizedLabel = label }
            }
        }
        @JvmStatic @Resetter fun resetState() {
            scanGate?.release?.countDown(); aliasGate?.release?.countDown()
            scanGate = null; aliasGate = null; scans.set(0); aliasCalls.set(0)
        }
    }
}
