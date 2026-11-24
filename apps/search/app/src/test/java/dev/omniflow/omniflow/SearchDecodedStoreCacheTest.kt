package dev.omniflow.omniflow

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@LooperMode(LooperMode.Mode.PAUSED)
class SearchDecodedStoreCacheTest {
    private fun context(directory: String = UUID.randomUUID().toString(),
                        files: MutableMap<String, MemoryPreferences> = mutableMapOf()) =
        StoreContext(RuntimeEnvironment.getApplication(), directory, files)

    private fun <T> background(work: () -> T): T {
        val worker = Executors.newSingleThreadExecutor()
        return try { worker.submit<T> { work() }.get(8, TimeUnit.SECONDS) }
        finally { worker.shutdownNow() }
    }

    @Test fun unchangedSourceDecodesOnceAndCannotBeMutatedByAConsumer() {
        val context = context()
        val prefs = context.getSharedPreferences("fixture", 0)
        prefs.edit().putString("rows", "first").putString("write_nonce", "one").commit()
        val cache = SearchDecodedStoreCache<String>()
        val decodes = AtomicInteger()
        fun read() = cache.read(context, "fixture", "rows") { decodes.incrementAndGet(); listOf(requireNotNull(it)) }
        val first = read()
        repeat(20) { assertSame(first, read()) }
        assertEquals(1, decodes.get())
        assertThrows(UnsupportedOperationException::class.java) { (first.values as MutableList<*>).clear() }
        assertEquals(listOf("first"), read().values)
        prefs.edit().putString("write_nonce", "two").commit()
        assertFalse(cache.isCurrent(first))
        assertNotSame(first, read())
        assertEquals(2, decodes.get())
    }

    @Test fun externalChangeCorruptionAndRemovalCannotReturnAnOlderSuccessfulDecode() {
        val context = context()
        val prefs = context.getSharedPreferences("fixture", 0)
        val cache = SearchDecodedStoreCache<String>()
        var decodes = 0
        fun read() = cache.read(context, "fixture", "rows") {
            decodes++
            require(it != "broken")
            listOfNotNull(it)
        }
        prefs.edit().putString("rows", "first").commit()
        val first = read()
        prefs.edit().putString("rows", "second").commit()
        assertEquals(listOf("second"), read().values)
        assertFalse(cache.isCurrent(first))
        prefs.edit().putString("rows", "broken").commit()
        assertThrows(IllegalArgumentException::class.java) { read() }
        assertEquals("broken", prefs.getString("rows", null))
        prefs.edit().putInt("rows", 7).commit()
        assertThrows(IllegalArgumentException::class.java) { read() }
        prefs.edit().remove("rows").commit()
        assertTrue(read().values.isEmpty())
        assertEquals(4, decodes)
    }

    @Test fun routeQueriesReuseViewsButSaveAndExternalEditsRemainAuthoritative() {
        val context = context()
        val prefs = context.getSharedPreferences("search_rules_v1", 0)
        val original = NativeRouteStore.defaults().first()
        NativeRouteStore.save(context, listOf(original))
        val all = NativeRouteStore.loadAll(context)
        val query = NativeRouteStore.loadCached(context)
        repeat(10) {
            assertSame(all, NativeRouteStore.loadAll(context))
            assertSame(query, NativeRouteStore.loadCached(context))
        }
        assertThrows(UnsupportedOperationException::class.java) { (all as MutableList<*>).clear() }
        val external = original.copy(name = "外部修改")
        prefs.edit().putString("rules", NativeRouteStore.encode(listOf(external))).commit()
        assertNull(NativeRouteStore.peekCached())
        assertEquals(external, NativeRouteStore.loadAll(context).single())
        NativeRouteStore.update(context) { rows -> rows.map { it.copy(enabled = false) } }
        assertTrue(NativeRouteStore.loadCached(context).isEmpty())
        assertEquals("外部修改", NativeRouteStore.loadAll(context).single().name)
        prefs.edit().putString("rules", "{broken").commit()
        assertNull(NativeRouteStore.peekCached())
        assertThrows(Exception::class.java) { NativeRouteStore.loadAll(context) }
        assertNull(NativeRouteStore.peekCached())
        assertEquals("{broken", prefs.getString("rules", null))
    }

    @Test fun staticRefsReuseDecodingButRemovalAndCorruptionAreFresh() {
        val context = context()
        val prefs = context.getSharedPreferences("search_static_shortcut_refs_v1", 0)
        val ref = StaticShortcutPolicy.Ref("example.target", "example.target.Main", "scan", "a".repeat(64),
            "扫一扫", "测试应用", 0)
        val raw = JSONObject().put("schemaVersion", 1).put("entries",
            JSONArray().put(JSONObject(NativeStaticShortcutStore.encodeRef(ref)))).toString()
        prefs.edit().putString("refs", raw).commit()
        background {
            val first = NativeStaticShortcutStore.load(context)
            repeat(10) { assertSame(first, NativeStaticShortcutStore.load(context)) }
            NativeStaticShortcutStore.remove(context, ref)
            assertTrue(NativeStaticShortcutStore.load(context).isEmpty())
            prefs.edit().putString("refs", "{broken").commit()
            assertThrows(Exception::class.java) { NativeStaticShortcutStore.load(context) }
        }
        assertEquals("{broken", prefs.getString("refs", null))
    }

    @Test fun pickedEntriesAreCachedButResolvedIntentsRemainIndependentAndFresh() {
        val context = context()
        val owner = "example.target"
        val target = Intent(Intent.ACTION_VIEW).setClassName(owner, "$owner.Open").putExtra("query", "one")
        val serialized = NativePickedShortcutStore.capture(owner, target)
        val entry = NativePickedShortcutStore.add(context,
            NativePickedShortcutStore.Draft("打开", owner, serialized), "打开")
        val first = NativePickedShortcutStore.load(context)
        repeat(10) { assertSame(first, NativePickedShortcutStore.load(context)) }
        val a = NativePickedShortcutStore.resolveSelected(context, entry)
        a.putExtra("query", "changed").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val b = NativePickedShortcutStore.resolveSelected(context, entry)
        assertNotSame(a, b)
        assertEquals("one", b.getStringExtra("query"))
        assertEquals(0, b.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val prefs = context.getSharedPreferences("search_picked_shortcuts_v1", 0)
        val changed = JSONObject(requireNotNull(prefs.getString("entries", null)))
        changed.getJSONArray("entries").getJSONObject(0).put("intentUri",
            NativePickedShortcutStore.capture(owner, Intent(target).putExtra("query", "replacement")))
        prefs.edit().putString("entries", changed.toString()).commit()
        assertThrows(IllegalArgumentException::class.java) { NativePickedShortcutStore.resolveSelected(context, entry) }
        val current = NativePickedShortcutStore.load(context).single()
        assertEquals("replacement", NativePickedShortcutStore.resolveSelected(context, current).getStringExtra("query"))
        prefs.edit().putString("entries", "{broken").commit()
        assertThrows(Exception::class.java) { NativePickedShortcutStore.resolveSelected(context, entry) }
        assertEquals("{broken", prefs.getString("entries", null))
    }

    @Test fun sameJsonInDifferentStorageIdentitiesNeverSharesASnapshot() {
        val files = mutableMapOf<String, MemoryPreferences>()
        val firstContext = context("first", files)
        val secondContext = context("second", files)
        val independentPrefs = context("first")
        val cache = SearchDecodedStoreCache<String>()
        var calls = 0
        fun read(context: Context) = cache.read(context, "fixture", "rows") { calls++; listOf("same") }
        val first = read(firstContext)
        assertSame(first, read(firstContext))
        assertNotSame(first, read(secondContext))
        assertNotSame(first, read(independentPrefs))
        assertEquals(3, calls)
        val routeA = NativeRouteStore.loadAll(firstContext)
        assertNotSame(routeA, NativeRouteStore.loadAll(secondContext))
        assertSame(routeA, NativeRouteStore.loadAll(firstContext))
    }

    @Test fun cacheEvictsLeastRecentlyUsedStorageIdentities() {
        val cache = SearchDecodedStoreCache<String>(2)
        val a = context(); val b = context(); val c = context()
        var calls = 0
        fun read(context: Context) = cache.read(context, "fixture", "rows") { calls++; emptyList() }
        val a1 = read(a); val b1 = read(b)
        assertSame(a1, read(a))
        read(c)
        assertSame(a1, read(a))
        assertNotSame(b1, read(b))
        assertEquals(4, calls)
    }

    @Test fun replacementWhileDecodingInvalidatesTheCapturedExecutionProof() {
        val context = context()
        val prefs = context.getSharedPreferences("fixture", 0)
        prefs.edit().putString("rows", "first").commit()
        val cache = SearchDecodedStoreCache<String>()
        val reading = CountDownLatch(1)
        val release = CountDownLatch(1)
        val worker = Executors.newSingleThreadExecutor()
        try {
            val pending = worker.submit<SearchDecodedStoreCache.Snapshot<String>> {
                cache.read(context, "fixture", "rows") {
                    reading.countDown(); check(release.await(8, TimeUnit.SECONDS)); listOf(requireNotNull(it))
                }
            }
            assertTrue(reading.await(8, TimeUnit.SECONDS))
            prefs.edit().putString("rows", "replacement").commit()
            release.countDown()
            val old = pending.get(8, TimeUnit.SECONDS)
            assertFalse(cache.isCurrent(old))
            assertEquals(listOf("replacement"), cache.read(context, "fixture", "rows") { listOf(requireNotNull(it)) }.values)
        } finally { release.countDown(); worker.shutdownNow() }
    }

    private class StoreContext(base: Context, private val directory: String,
                               private val files: MutableMap<String, MemoryPreferences>) : ContextWrapper(base) {
        override fun getDataDir() = File(super.getDataDir(), "cache-fixture-$directory")
        override fun getApplicationContext(): Context = this
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
            synchronized(files) { files.getOrPut(name) { MemoryPreferences() } }
    }

    /** Tests preference transactions, not Windows AtomicFile rename behavior. */
    private class MemoryPreferences : SharedPreferences {
        private val values = mutableMapOf<String, Any?>()
        @Synchronized override fun getAll(): MutableMap<String, *> = HashMap(values)
        @Synchronized override fun getString(key: String?, defValue: String?) = if (values.containsKey(key)) values[key] as String? else defValue
        @Suppress("UNCHECKED_CAST")
        @Synchronized override fun getStringSet(key: String?, defValues: MutableSet<String>?) = values[key] as? MutableSet<String> ?: defValues
        @Synchronized override fun getInt(key: String?, defValue: Int) = values[key] as? Int ?: defValue
        @Synchronized override fun getLong(key: String?, defValue: Long) = values[key] as? Long ?: defValue
        @Synchronized override fun getFloat(key: String?, defValue: Float) = values[key] as? Float ?: defValue
        @Synchronized override fun getBoolean(key: String?, defValue: Boolean) = values[key] as? Boolean ?: defValue
        @Synchronized override fun contains(key: String?) = values.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val changes = mutableMapOf<String, Any?>()
            private var clear = false
            private fun put(key: String?, value: Any?): SharedPreferences.Editor = apply { changes[requireNotNull(key)] = value }
            override fun putString(key: String?, value: String?) = put(key, value)
            override fun putStringSet(key: String?, values: MutableSet<String>?) = put(key, values?.toMutableSet())
            override fun putInt(key: String?, value: Int) = put(key, value)
            override fun putLong(key: String?, value: Long) = put(key, value)
            override fun putFloat(key: String?, value: Float) = put(key, value)
            override fun putBoolean(key: String?, value: Boolean) = put(key, value)
            override fun remove(key: String?) = put(key, null)
            override fun clear(): SharedPreferences.Editor = apply { clear = true }
            override fun commit(): Boolean = synchronized(this@MemoryPreferences) {
                if (clear) values.clear()
                changes.forEach { (key, value) -> if (value == null) values.remove(key) else values[key] = value }
                true
            }
            override fun apply() { commit() }
        }
    }
}
