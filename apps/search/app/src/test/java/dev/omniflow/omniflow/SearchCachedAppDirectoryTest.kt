package dev.omniflow.omniflow

import android.content.ContentResolver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.os.CancellationSignal
import android.os.OperationCanceledException
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.Resetter
import org.robolectric.shadows.ShadowApplicationPackageManager
import org.robolectric.shadows.ShadowSystemClock

/** Public app-cache contracts with controlled Binder/ICU boundaries; no device timing claims. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "zh-rCN",
    instrumentedPackages = ["dev.omniflow.omniflow.NativeLocalSearch"],
    shadows = [SearchColdPinyinShadow::class, SearchCachedDirectoryShadow::class])
class SearchCachedAppDirectoryTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val jobs = mutableListOf<FutureTask<*>>()

    @Before fun prepare() {
        SearchColdPinyinShadow.resetState()
        SearchCachedDirectoryShadow.resetState()
        NativeLocalSearch.invalidateCaches()
        SearchColdPinyinShadow.requireControlledSandbox()
    }

    @After fun cleanup() {
        SearchCachedDirectoryShadow.gate?.release?.countDown()
        SearchColdPinyinShadow.gate?.release?.countDown()
        jobs.forEach { runCatching { it.get(5, TimeUnit.SECONDS) } }
        SearchCachedDirectoryShadow.resetState()
        SearchColdPinyinShadow.resetState()
        NativeLocalSearch.invalidateCaches()
    }

    private fun <T> worker(block: () -> T): FutureTask<T> = FutureTask { block() }.also {
        jobs += it
        Thread(it, "test-app-directory").apply { isDaemon = true }.start()
    }
    private fun prepareNames() = worker { NativeLocalSearch.prepareAppNames(app, CancellationSignal()) }
        .get(5, TimeUnit.SECONDS)
    private fun query(text: String, source: NativeLocalSearch.JointSource = NativeLocalSearch.JointSource.APPS_CACHED,
                      context: Context = app, scopes: SearchScopes = SearchScopes()) = worker {
        NativeLocalSearch.searchJoint(context, text, CancellationSignal(), scopes, source)
    }.get(5, TimeUnit.SECONDS)
    private fun titles(result: NativeLocalSearch.JointResult) = result.result.items.map { it.title }.toSet()

    @Test fun coldCacheIsPendingAndDoesNotDiscoverOrInitializePhonetics() {
        // Loading the real ICU class for requireControlledSandbox may bootstrap registered
        // transformers through the public shadow (independent of our production lazy). Count
        // query-caused work rather than treating that framework setup as search work.
        val initializations = SearchColdPinyinShadow.initializations.get()
        val reads = SearchColdPinyinShadow.reads.get()
        val pinyin = org.robolectric.util.ReflectionHelpers.getStaticField<Lazy<*>>(
            NativeLocalSearch::class.java, "pinyin\$delegate")
        val initializedBefore = pinyin.isInitialized()
        val result = query("微")
        assertTrue(result.result.items.isEmpty())
        assertEquals("pending", result.result.appDiscoveryStatus)
        assertTrue(NativeLocalSearch.appNamesNeedRefresh(app))
        assertEquals(0, SearchCachedDirectoryShadow.scans.get())
        assertEquals(reads, SearchColdPinyinShadow.reads.get())
        assertEquals(initializations, SearchColdPinyinShadow.initializations.get())
        assertEquals("A cold app-cache query must not initialize the production pinyin lazy",
            initializedBefore, pinyin.isInitialized())
    }

    @Test fun preparedQueryOnlyReadsMemoryEvenWhenSystemAndStoreAccessAreForbidden() {
        prepareNames()
        val noIo = object : ContextWrapper(app) {
            override fun getPackageManager(): PackageManager = error("Query called PackageManager")
            override fun getContentResolver(): ContentResolver = error("Query called ContentResolver")
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = error("Query read a saved store")
            override fun checkSelfPermission(permission: String): Int = error("App-only query read provider permissions")
        }
        assertFalse(NativeLocalSearch.appNamesNeedRefresh(noIo))
        assertEquals(setOf("微讯"), titles(query("微", context = noIo)))
        assertEquals(setOf("Wei Notes"), titles(query("Notes", context = noIo)))
        assertTrue(query("2+3", context = noIo).result.items.isEmpty())
        assertTrue(query("https://example.org", context = noIo).result.items.isEmpty())
        assertEquals(1, SearchCachedDirectoryShadow.scans.get())
        assertEquals(0, SearchColdPinyinShadow.reads.get())
    }

    @Test fun softExpiryKeepsCachedNamesReadableWhileRefreshIsBlocked() {
        prepareNames()
        val token = NativeLocalSearch.appDirectoryToken(app)
        ShadowSystemClock.advanceBy(Duration.ofSeconds(61))
        assertTrue(NativeLocalSearch.appNamesNeedRefresh(app))
        assertEquals(token, NativeLocalSearch.appDirectoryToken(app))
        val gate = SearchCachedDirectoryShadow.Gate().also { SearchCachedDirectoryShadow.gate = it }
        val refresh = worker { NativeLocalSearch.prepareAppNames(app, CancellationSignal()) }
        assertTrue(gate.entered.await(5, TimeUnit.SECONDS))
        assertFalse(refresh.isDone)
        assertEquals(setOf("微讯"), titles(query("微")))
        assertEquals(setOf("Wei Notes"), query("Notes", NativeLocalSearch.JointSource.FAST_NAMES)
            .result.items.filter { it.kind == "app" }.map { it.title }.toSet())
        assertTrue(NativeLocalSearch.appNamesNeedRefresh(app))
        gate.release.countDown()
        refresh.get(5, TimeUnit.SECONDS)
        assertFalse(NativeLocalSearch.appNamesNeedRefresh(app))
        assertEquals(token, NativeLocalSearch.appDirectoryToken(app))
        assertEquals(2, SearchCachedDirectoryShadow.scans.get())
    }

    @Test fun hardInvalidationImmediatelyHidesOldRowsAndLateRefreshCannotRepublishThem() {
        prepareNames()
        val token = NativeLocalSearch.appDirectoryToken(app)
        ShadowSystemClock.advanceBy(Duration.ofSeconds(61))
        val gate = SearchCachedDirectoryShadow.Gate().also { SearchCachedDirectoryShadow.gate = it }
        val refresh = worker { NativeLocalSearch.prepareAppNames(app, CancellationSignal()) }
        assertTrue(gate.entered.await(5, TimeUnit.SECONDS))
        NativeLocalSearch.invalidateCaches()
        assertNotEquals(token, NativeLocalSearch.appDirectoryToken(app))
        assertEquals("pending", query("微").result.appDiscoveryStatus)
        assertTrue(query("微").result.items.isEmpty())
        gate.release.countDown()
        assertTrue(assertThrows(ExecutionException::class.java) { refresh.get(5, TimeUnit.SECONDS) }
            .cause is OperationCanceledException)
        assertTrue(NativeLocalSearch.appNamesNeedRefresh(app))
        SearchCachedDirectoryShadow.gate = null
        SearchCachedDirectoryShadow.chatLabel = "新航"
        prepareNames()
        assertEquals(setOf("新航"), titles(query("新")))
        assertTrue(query("微").result.items.isEmpty())
    }

    @Test fun identityAndLocaleChangesAreHardMissesWithoutSystemCalls() {
        prepareNames()
        val token = NativeLocalSearch.appDirectoryToken(app)
        val otherIdentity = object : ContextWrapper(app) {
            override fun getPackageName() = "org.example.othersearch"
        }
        assertTrue(NativeLocalSearch.appNamesNeedRefresh(otherIdentity))
        assertNotEquals(token, NativeLocalSearch.appDirectoryToken(otherIdentity))
        assertEquals("pending", query("微", context = otherIdentity).result.appDiscoveryStatus)
        RuntimeEnvironment.setQualifiers("fr-rFR")
        assertNotEquals(token, NativeLocalSearch.appDirectoryToken(app))
        assertTrue(NativeLocalSearch.appNamesNeedRefresh(app))
        assertEquals("pending", query("微").result.appDiscoveryStatus)
        assertEquals(1, SearchCachedDirectoryShadow.scans.get())
    }

    @Test fun warmReadingsServeFirstBatchWithoutAnyNewIcuWork() {
        assertTrue("Legacy FAST still discovers and prepares phonetics",
            "微讯" in titles(query("wei", NativeLocalSearch.JointSource.FAST)))
        val reads = SearchColdPinyinShadow.reads.get()
        val initializations = SearchColdPinyinShadow.initializations.get()
        val gate = SearchColdPinyinShadow.Gate().also { SearchColdPinyinShadow.gate = it }
        assertEquals(setOf("微讯"), titles(query("wx")))
        assertEquals(setOf("微讯"), query("weixun", NativeLocalSearch.JointSource.FAST_NAMES)
            .result.items.filter { it.kind == "app" }.map { it.title }.toSet())
        assertEquals(1L, gate.entered.count)
        assertEquals(reads, SearchColdPinyinShadow.reads.get())
        assertEquals(initializations, SearchColdPinyinShadow.initializations.get())
        ShadowSystemClock.advanceBy(Duration.ofSeconds(61))
        prepareNames()
        assertEquals("An unchanged TTL refresh retains prepared phonetics", setOf("微讯"), titles(query("wx")))
        assertEquals(reads, SearchColdPinyinShadow.reads.get())
    }

    @Test fun appOnlyQueryRespectsDisabledScopeAndJointPhraseMatching() {
        prepareNames()
        assertEquals("disabled", query("Notes", scopes = SearchScopes(apps = false)).result.appDiscoveryStatus)
        assertTrue(query("Notes missing").result.items.isEmpty())
        assertEquals(setOf("Wei Notes"), titles(query("\"Wei Notes\"")))
        assertTrue(query("\"Wei Missing\"").result.items.isEmpty())
        assertTrue(query("settings").result.items.isEmpty())
    }

    @Test fun disabledApplicationsAreNotPublishedByDirectoryPreparation() {
        SearchCachedDirectoryShadow.chatEnabled = false
        prepareNames()
        assertTrue(query("微").result.items.isEmpty())
        assertEquals(setOf("Wei Notes"), titles(query("Notes")))
    }
}

@Implements(className = "android.app.ApplicationPackageManager", isInAndroidSdk = false)
class SearchCachedDirectoryShadow : ShadowApplicationPackageManager() {
    @Implementation override fun queryIntentActivities(intent: Intent, flags: Int): MutableList<ResolveInfo> {
        if (intent.action != Intent.ACTION_MAIN || intent.categories?.contains(Intent.CATEGORY_LAUNCHER) != true)
            return super.queryIntentActivities(intent, flags)
        scans.incrementAndGet()
        gate?.awaitRelease()
        return mutableListOf(row("org.example.cached.chat", chatLabel, chatEnabled),
            row("org.example.cached.notes", "Wei Notes", true))
    }
    @Implementation fun queryIntentActivities(intent: Intent, flags: PackageManager.ResolveInfoFlags): MutableList<ResolveInfo> =
        queryIntentActivities(intent, flags.value.toInt())
    class Gate {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        fun awaitRelease() {
            entered.countDown()
            while (release.count > 0) try { release.await(50, TimeUnit.MILLISECONDS) }
                catch (_: InterruptedException) { /* System calls may outlive task cancellation. */ }
        }
    }
    companion object {
        val scans = AtomicInteger()
        @Volatile var gate: Gate? = null
        @Volatile var chatLabel = "微讯"
        @Volatile var chatEnabled = true
        private fun row(owner: String, label: String, available: Boolean) = ResolveInfo().apply {
            nonLocalizedLabel = label
            activityInfo = ActivityInfo().apply {
                packageName = owner; name = "$owner.Main"; exported = true; enabled = available
                nonLocalizedLabel = label
                applicationInfo = ApplicationInfo().apply { packageName = owner; enabled = available; nonLocalizedLabel = label }
            }
        }
        @JvmStatic @Resetter fun resetState() {
            gate?.release?.countDown(); gate = null; scans.set(0); chatLabel = "微讯"; chatEnabled = true
        }
    }
}
