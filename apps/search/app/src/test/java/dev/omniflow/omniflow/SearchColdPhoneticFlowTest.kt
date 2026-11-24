package dev.omniflow.omniflow

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.icu.text.Transliterator
import android.os.CancellationSignal
import android.os.OperationCanceledException
import java.util.Collections
import java.util.Enumeration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONArray
import org.json.JSONObject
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

/** Synthetic public launcher metadata and a controllable ICU boundary, not device timings. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], instrumentedPackages = ["dev.omniflow.omniflow.NativeLocalSearch"],
    shadows = [SearchColdPinyinShadow::class, SearchColdLauncherShadow::class])
class SearchColdPhoneticFlowTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val pending = mutableListOf<FutureTask<*>>()

    @Before fun prepare() {
        SearchColdPinyinShadow.resetState()
        SearchColdLauncherShadow.resetState()
        NativeLocalSearch.invalidateCaches()
        SearchColdPinyinShadow.requireControlledSandbox()
    }

    @After fun cleanup() {
        SearchColdPinyinShadow.gate?.release?.countDown()
        pending.forEach { runCatching { it.get(5, TimeUnit.SECONDS) } }
        NativeLocalSearch.invalidateCaches()
        SearchColdPinyinShadow.resetState()
        SearchColdLauncherShadow.resetState()
    }

    private fun <T> worker(block: () -> T): FutureTask<T> = FutureTask { block() }.also {
        pending += it
        Thread(it, "test-cold-phonetics").apply { isDaemon = true }.start()
    }
    private fun search(query: String, source: NativeLocalSearch.JointSource,
                       cancellation: CancellationSignal = CancellationSignal()) = worker {
        NativeLocalSearch.searchJoint(app, query, cancellation, SearchScopes(), source)
    }
    private fun appTitles(result: NativeLocalSearch.JointResult) =
        result.result.items.filter { it.kind == "app" }.map { it.title }.toSet()
    private fun gate() = SearchColdPinyinShadow.Gate().also { SearchColdPinyinShadow.gate = it }
    private fun entered(gate: SearchColdPinyinShadow.Gate) {
        val reached = gate.entered.await(5, TimeUnit.SECONDS)
        if (!reached) {
            val outcomes = pending.map { task -> if (!task.isDone) "pending" else runCatching { task.get() }.fold(
                onSuccess = { it.toString().take(240) }, onFailure = { error ->
                    generateSequence(error) { it.cause }.take(6)
                        .joinToString(" -> ") { "${it.javaClass.simpleName}: ${it.message?.take(160)}" }
                }) }
            fail("The enrichment did not reach ICU; ${SearchColdPinyinShadow.diagnostics()}; tasks=$outcomes")
        }
    }

    @Test fun namesAndPackagesReturnBeforeAndDuringBlockedIcuThenFullSearchRecallsPinyin() {
        val gate = gate()
        worker { NativeLocalSearch.prepareAppNames(app, CancellationSignal()) }.get(5, TimeUnit.SECONDS)
        assertEquals(setOf("微讯"), appTitles(search("微", NativeLocalSearch.JointSource.FAST_NAMES).get(5, TimeUnit.SECONDS)))
        assertEquals(0, SearchColdPinyinShadow.reads.get())
        assertEquals(0, SearchColdPinyinShadow.initializations.get())
        val complete = search("wei", NativeLocalSearch.JointSource.FAST)
        entered(gate)
        assertFalse(complete.isDone)
        assertEquals(setOf("微讯"), appTitles(search(SearchColdLauncherShadow.CHAT,
            NativeLocalSearch.JointSource.FAST_NAMES).get(5, TimeUnit.SECONDS)))
        assertEquals(setOf("Wei Notes"), appTitles(search("wei", NativeLocalSearch.JointSource.FAST_NAMES).get(5, TimeUnit.SECONDS)))
        gate.release.countDown()
        assertEquals(setOf("微讯", "Wei Notes"), appTitles(complete.get(5, TimeUnit.SECONDS)))
        val readingsAfterWarmup = SearchColdPinyinShadow.reads.get()
        assertEquals(setOf("微讯"), appTitles(search("wx", NativeLocalSearch.JointSource.FAST).get(5, TimeUnit.SECONDS)))
        assertEquals("A subsequent query reuses the completed public readings", readingsAfterWarmup, SearchColdPinyinShadow.reads.get())
        assertEquals("Names and enrichment share one public launcher scan", 1, SearchColdLauncherShadow.scans.get())
    }

    @Test fun cancelledEnrichmentCannotReturnAnOldBatchAndDoesNotBlockNames() {
        val gate = gate()
        val signal = CancellationSignal()
        val complete = search("wei", NativeLocalSearch.JointSource.FAST, signal)
        entered(gate)
        signal.cancel()
        assertEquals(setOf("Wei Notes"), appTitles(search("Notes", NativeLocalSearch.JointSource.FAST_NAMES).get(5, TimeUnit.SECONDS)))
        gate.release.countDown()
        val failure = assertThrows(ExecutionException::class.java) { complete.get(5, TimeUnit.SECONDS) }
        assertTrue(failure.cause is OperationCanceledException)
    }

    @Test fun transientIcuFailureIsRetriedAndDoesNotPublishACompletedEmptyReadingSnapshot() {
        SearchColdPinyinShadow.failuresRemaining.set(1)
        assertNull(worker { NativeLocalSearch.reading("微讯") }.get(5, TimeUnit.SECONDS))
        assertEquals(SearchColdPinyinShadow.diagnostics(), "wei xun",
            worker { NativeLocalSearch.readingForMatching("微讯") }.get(5, TimeUnit.SECONDS))
        assertEquals("The failed optional read was not cached as null", 2, SearchColdPinyinShadow.reads.get())

        NativeLocalSearch.invalidateCaches()
        SearchColdPinyinShadow.failuresRemaining.set(1)
        val failed = search("wei", NativeLocalSearch.JointSource.FAST)
        val error = assertThrows(ExecutionException::class.java) { failed.get(5, TimeUnit.SECONDS) }
        assertTrue("Full enrichment must fail so Main keeps its first batch", error.cause?.message.orEmpty().contains("拼音准备暂时失败"))
        assertEquals(setOf("Wei Notes"), appTitles(search("wei", NativeLocalSearch.JointSource.FAST_NAMES).get(5, TimeUnit.SECONDS)))
        assertEquals(setOf("微讯", "Wei Notes"), appTitles(search("wei", NativeLocalSearch.JointSource.FAST).get(5, TimeUnit.SECONDS)))
        assertEquals("Failed enrichment does not force another launcher enumeration", 1, SearchColdLauncherShadow.scans.get())
    }

    @Test fun packageInvalidationWhileEnrichingCannotRepublishOldNamesOrReadings() {
        val gate = gate()
        val old = search("wei", NativeLocalSearch.JointSource.FAST)
        entered(gate)
        SearchColdLauncherShadow.chatLabel = "新航"
        NativeLocalSearch.invalidateCaches()
        worker { NativeLocalSearch.prepareAppNames(app, CancellationSignal()) }.get(5, TimeUnit.SECONDS)
        assertEquals(setOf("新航"), appTitles(search("新", NativeLocalSearch.JointSource.FAST_NAMES).get(5, TimeUnit.SECONDS)))
        gate.release.countDown()
        val failure = assertThrows(ExecutionException::class.java) { old.get(5, TimeUnit.SECONDS) }
        assertTrue(failure.cause is OperationCanceledException)
        assertEquals(setOf("新航"), appTitles(search("xinhang", NativeLocalSearch.JointSource.FAST).get(5, TimeUnit.SECONDS)))
        assertEquals(setOf("Wei Notes"), appTitles(search("wei", NativeLocalSearch.JointSource.FAST).get(5, TimeUnit.SECONDS)))
        assertEquals(2, SearchColdLauncherShadow.scans.get())
    }

    @Test fun savedStaticNamePassDoesNotInvokeIcuAndOwnerFilterStillAppliesToEnrichment() {
        val ref = StaticShortcutPolicy.Ref(SearchColdLauncherShadow.CHAT, "${SearchColdLauncherShadow.CHAT}.Main",
            "scan", "a".repeat(64), "扫码", "微讯")
        // A valid persisted reference fixture exercises search only; it is not evidence of a
        // successful shortcut save/launch, which must still revalidate the installed publisher.
        val raw = JSONObject().put("schemaVersion", 1).put("entries", JSONArray()
            .put(JSONObject(NativeStaticShortcutStore.encodeRef(ref)))).toString()
        app.getSharedPreferences("search_static_shortcut_refs_v1", Context.MODE_PRIVATE)
            .edit().putString("refs", raw).commit()
        val gate = gate()
        val names = worker { SearchStaticShortcutQuery.search(app, "扫码", CancellationSignal(), false) { true } }
            .get(5, TimeUnit.SECONDS)
        assertEquals(listOf("扫码"), names.items.map { it.title })
        assertEquals(0, SearchColdPinyinShadow.reads.get())
        val hidden = worker { SearchStaticShortcutQuery.search(app, "saoma", CancellationSignal()) { false } }
            .get(5, TimeUnit.SECONDS)
        assertTrue(hidden.items.isEmpty())
        assertEquals(0, SearchColdPinyinShadow.reads.get())
        val full = worker { SearchStaticShortcutQuery.search(app, "saoma", CancellationSignal()) { true } }
        entered(gate)
        gate.release.countDown()
        assertEquals(listOf("扫码"), full.get(5, TimeUnit.SECONDS).items.map { it.title })
    }
}

/** Reusable for actual Main tests: query "wei" first matches Wei Notes, then also 微讯.
 * A gate simulates uncooperative ICU work; releasing it is mandatory in test cleanup. */
@Implements(Transliterator::class)
class SearchColdPinyinShadow {
    @Implementation fun transliterate(text: String): String {
        reads.incrementAndGet()
        gate?.awaitRelease()
        if (failuresRemaining.getAndUpdate { if (it > 0) it - 1 else 0 } > 0)
            throw IllegalStateException("Synthetic transient ICU failure")
        return when (text) {
            "微讯" -> "wei xun"
            "新航" -> "xin hang"
            "扫码" -> "sao ma"
            else -> text
        }
    }
    class Gate {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        fun awaitRelease() {
            entered.countDown()
            while (release.count != 0L) {
                try { release.await(50, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) { /* ICU may ignore interruption. */ }
            }
        }
    }
    companion object {
        @Volatile var gate: Gate? = null
        val reads = AtomicInteger()
        val initializations = AtomicInteger()
        val failuresRemaining = AtomicInteger()
        fun diagnostics(): String = runCatching {
            val delegate = org.robolectric.util.ReflectionHelpers.getStaticField<Lazy<*>>(
                NativeLocalSearch::class.java, "pinyin\$delegate")
            val initializer = runCatching { delegate.javaClass.getDeclaredField("initializer").apply { isAccessible = true }.get(delegate) }.getOrNull()
            val transformer = if (delegate.isInitialized()) delegate.value else "uninitialized"
            fun type(value: Any?) = value?.let { "${it.javaClass.name}@${it.javaClass.classLoader}" } ?: "null"
            "sdk=${android.os.Build.VERSION.SDK_INT}; han=${Character.UnicodeScript.of('微'.code)}; " +
                "nativeLoader=${NativeLocalSearch::class.java.classLoader}; sdkLoader=${android.os.Build.VERSION::class.java.classLoader}; " +
                "icuLoader=${Transliterator::class.java.classLoader}; shadowLoader=${SearchColdPinyinShadow::class.java.classLoader}; " +
                "lazy=${type(delegate)}; initializer=${type(initializer)}; transformer=${type(transformer)}; " +
                "publicIds=${Collections.list(Transliterator.getAvailableIDs())}; init=$initializations; reads=$reads"
        }.getOrElse { "diagnosticFailure=$it" }
        /** Instrument the owning app class to give these fixture classes a distinct sandbox.
         * Adding android.icu alone does not differ from Robolectric's default instrumentation:
         * its existing CompoundTransliterator may still carry a previous generic Object shadow.
         * This checks isolation without replacing any production lazy field or reading function. */
        fun requireControlledSandbox() {
            assertEquals("The test must use its declared public ICU shadow",
                listOf("Han-Latin", "Latin-ASCII"), Collections.list(Transliterator.getAvailableIDs()))
            val delegate = org.robolectric.util.ReflectionHelpers.getStaticField<Lazy<*>>(
                NativeLocalSearch::class.java, "pinyin\$delegate")
            assertTrue("The controlled ICU sandbox inherited an unavailable transformer from another fixture",
                !delegate.isInitialized() || delegate.value != null)
            if (delegate.isInitialized()) assertTrue(
                "A retained ICU instance must belong to the same controlled shadow configuration; ${diagnostics()}",
                org.robolectric.shadow.api.Shadow.extract<Any>(delegate.value) is SearchColdPinyinShadow)
        }
        @JvmStatic @Implementation fun getAvailableIDs(): Enumeration<String> =
            Collections.enumeration(listOf("Han-Latin", "Latin-ASCII"))
        @JvmStatic @Implementation fun getInstance(id: String): Transliterator {
            initializations.incrementAndGet()
            gate?.awaitRelease()
            return Transliterator.createFromRules("Fixture", "", Transliterator.FORWARD)
        }
        @JvmStatic @Resetter fun resetState() {
            gate?.release?.countDown(); gate = null; reads.set(0); initializations.set(0); failuresRemaining.set(0)
        }
    }
}

@Implements(className = "android.app.ApplicationPackageManager", isInAndroidSdk = false)
class SearchColdLauncherShadow : ShadowApplicationPackageManager() {
    @Implementation override fun queryIntentActivities(intent: Intent, flags: Int): MutableList<ResolveInfo> {
        if (intent.action == Intent.ACTION_MAIN && intent.categories?.contains(Intent.CATEGORY_LAUNCHER) == true) {
            scans.incrementAndGet()
            return listOf(row(CHAT, chatLabel), row(NOTES, "Wei Notes"))
                .filter { intent.`package` == null || intent.`package` == it.activityInfo.packageName }.toMutableList()
        }
        return super.queryIntentActivities(intent, flags)
    }
    @Implementation fun queryIntentActivities(intent: Intent, flags: PackageManager.ResolveInfoFlags): MutableList<ResolveInfo> =
        queryIntentActivities(intent, flags.value.toInt())
    companion object {
        const val CHAT = "org.example.phonetics.chat"
        const val NOTES = "org.example.phonetics.notes"
        @Volatile var chatLabel = "微讯"
        val scans = AtomicInteger()
        private fun row(owner: String, label: String) = ResolveInfo().apply {
            nonLocalizedLabel = label
            activityInfo = ActivityInfo().apply {
                packageName = owner; name = "$owner.Main"; exported = true; enabled = true
                nonLocalizedLabel = label
                applicationInfo = ApplicationInfo().apply { packageName = owner; enabled = true; nonLocalizedLabel = label }
            }
        }
        @JvmStatic @Resetter fun resetState() { chatLabel = "微讯"; scans.set(0) }
    }
}
