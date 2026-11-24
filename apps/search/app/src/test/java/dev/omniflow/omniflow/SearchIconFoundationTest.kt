package dev.omniflow.omniflow

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.widget.ImageView
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], shadows = [BackupAtomicFileRenameShadow::class])
class SearchIconFoundationTest {
    private val app: Context get() = ApplicationProvider.getApplicationContext()
    private fun <T> background(action: () -> T): T {
        val worker = Executors.newSingleThreadExecutor()
        return try { worker.submit<T> { action() }.get(30, TimeUnit.SECONDS) }
        finally { worker.shutdownNow() }
    }
    private fun png(color: Int, width: Int = 256, height: Int = 256): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(color)
            return ByteArrayOutputStream().use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)); it.toByteArray()
            }
        } finally { bitmap.recycle() }
    }
    private fun prepared(color: Int): SearchIconAssets.Prepared {
        val bytes = png(color)
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
        return SearchIconAssets.Prepared("asset:$hash", bytes)
    }

    @Test fun nativeControlDefaultsKeepTheirGlyphsWithoutStartingResolverJobs() {
        val noAsync = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = error("Native glyph defaults must not enter the resolver")
        }
        val binder = SearchButtonIconBinder(noAsync)
        val expected = mapOf("button:clear" to "close", "button:menu" to "more",
            "button:manage" to "settings", "button:ai" to "sparkle")
        for ((key, glyph) in expected) {
            assertEquals(glyph, SearchButtonIconPolicy.defaultGlyph(key))
            assertNull("Internal glyphs must not widen the user icon schema", SourceIconSpec.parse(glyph))
            val view = ImageView(app)
            binder.image(view, null, SearchButtonIconPolicy.defaultGlyph(key), 0xff000000.toInt())
            assertTrue(view.drawable is OmniGlyph)
            assertEquals(glyph, ReflectionHelpers.getField<String>(view.drawable, "name"))
        }
        assertTrue(ReflectionHelpers.getField<List<*>>(binder, "jobs").isEmpty())
        assertThrows(IllegalStateException::class.java) {
            SearchButtonIconPolicy.validate(mapOf("button:menu" to "more"))
        }
        binder.cancel()
    }

    @Test fun categoryDefaultsStayIconlessInImageAndTextBindings() {
        val noAsync = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = error("Empty category defaults must not enter the resolver")
        }
        val binder = SearchButtonIconBinder(noAsync)
        for (key in SearchButtonIconPolicy.categories.keys) {
            assertNull(SearchButtonIconPolicy.defaultGlyph(key))
            val image = ImageView(app)
            binder.image(image, null, SearchButtonIconPolicy.defaultGlyph(key), 0xff000000.toInt())
            assertNull(image.drawable)
            val text = TextView(app)
            binder.text(text, null, SearchButtonIconPolicy.defaultGlyph(key), 0xff000000.toInt())
            assertTrue(text.compoundDrawablesRelative.all { it == null })
            assertEquals(0, text.compoundDrawablePadding)
        }
        assertTrue(ReflectionHelpers.getField<List<*>>(binder, "jobs").isEmpty())
        binder.cancel()
    }

    @Test fun textRoundTripKeepsJoinedEmojiCombiningMarksAndColors() {
        for (text in listOf("👨‍👩‍👧‍👦", "👩🏽‍💻", "🇨🇳", "e\u0301", "读书")) {
            val spec = SearchIconTextSpec(text, 0xff123456.toInt(), 0x80123456.toInt(), "circle", 80)
            val encoded = spec.encode()
            assertTrue(encoded.length <= 335)
            assertEquals(spec, SearchIconTextSpec.parse(encoded))
            assertEquals("text", SourceIconSpec.parse(encoded)?.kind)
        }
        assertThrows(IllegalArgumentException::class.java) { SearchIconTextSpec("\ud83d") }
        assertThrows(IllegalArgumentException::class.java) { SearchIconTextSpec("a\nb") }
        assertThrows(IllegalArgumentException::class.java) { SearchIconTextSpec("a".repeat(65)) }
        assertNull(SearchIconTextSpec.parse("text:v1.ffffffff.ff000000.round.68.ff"))
        assertNull(SourceIconSpec.parse("asset:../../secret"))
        assertNull(SourceIconSpec.parse("content://provider/image"))
    }

    @Test fun targetsUseManagementIdentityAndRejectDuplicateAuthorities() {
        val staticId = "a".repeat(64)
        assertEquals("app:dev.example", SearchIconTarget.key(NativeLocalSearch.Item("app", "", "", "dev.example")))
        assertEquals("picked:x", SearchIconTarget.key(NativeLocalSearch.Item("picked_shortcut", "", "", shortcutId = "x")))
        assertEquals("static:$staticId", SearchIconTarget.key(NativeLocalSearch.Item("static_shortcut", "", "", routeRuleId = staticId)))
        assertEquals("system:dev.example/x", SearchIconTarget.key(NativeLocalSearch.Item("shortcut", "", "", "dev.example", shortcutId = "x")))
        assertEquals("rule:x", SearchIconTarget.key(NativeLocalSearch.Item("configured_shortcut", "", "", routeRuleId = "x")))
        for (key in listOf("rule:x", "button:clear", "static:bad", "system:bad/x", "app:")) {
            assertThrows(IllegalArgumentException::class.java) { SearchIconOverrides.validate(mapOf(key to "app")) }
        }
        val prefs = SearchUiPreferences(sourceIcons = mapOf("x" to "bookmark"))
        assertEquals("bookmark", SearchIconTarget.resolve("rule:x", prefs, mapOf("rule:x" to "chat"), "app"))
        assertEquals("chat", SearchIconTarget.resolve("button:clear", prefs, emptyMap(), "app", mapOf("button:clear" to "chat")))
    }

    @Test fun draftIsBoundedPngAndDoesNotWriteUntilCommitted(): Unit = background {
        val input = png(0xff123456.toInt(), 80, 40)
        val draft = SearchIconAssets.prepare(input, SearchIconAssets.Crop(.25f, 0f, .75f, 1f))
        assertFalse(File(app.filesDir, "search_icon_assets_v1").exists())
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(draft.png, 0, draft.png.size, bounds)
        assertEquals(256, bounds.outWidth); assertEquals(256, bounds.outHeight)
        assertEquals(draft.value, SearchIconAssets.commit(app, draft))
        assertArrayEquals(draft.png, SearchIconAssets.export(app, listOf(draft.value)).values.single())
        assertThrows(IllegalArgumentException::class.java) { SearchIconAssets.Crop(0f, 0f, Float.NaN, 1f) }
        assertThrows(IllegalArgumentException::class.java) { SearchIconAssets.decodePreview(ByteArray(SearchIconAssets.MAX_INPUT_BYTES + 1)) }
        Unit
    }

    @Test fun corruptOrHashMismatchedAssetsNeverReplaceGoodCopy() = background {
        val good = prepared(0xff123456.toInt())
        SearchIconAssets.commit(app, good)
        val key = good.value.removePrefix("asset:")
        assertThrows(IllegalArgumentException::class.java) {
            SearchIconAssets.restore(app, mapOf(key to png(0xff654321.toInt())))
        }
        assertArrayEquals(good.png, SearchIconAssets.export(app, listOf(good.value)).getValue(key))
        val file = File(app.filesDir, "search_icon_assets_v1/$key.png")
        file.writeBytes(byteArrayOf(1, 2, 3))
        assertThrows(IllegalArgumentException::class.java) { SearchIconAssets.export(app, listOf(good.value)) }
        SearchIconAssets.restore(app, mapOf(key to good.png))
        assertArrayEquals(good.png, SearchIconAssets.export(app, listOf(good.value)).getValue(key))
    }

    @Test fun cleanupRetainsReferencesFromEveryAuthority() = background {
        val drafts = listOf(0xff123456, 0xff654321, 0xffabcdef, 0xfffedcba).map { prepared(it.toInt()) }
        assertEquals(4, drafts.map { it.value }.distinct().size)
        drafts.forEach { SearchIconAssets.commit(app, it) }
        OmniUiPreferences.write(app, SearchUiPreferences(sourceIcons = mapOf("google" to drafts[0].value)))
        SearchButtonIconStore.update(app, "button:clear", null, drafts[1].value)
        SearchIconOverrides.update(app, "app:dev.example", null, drafts[2].value)
        assertEquals(1, SearchIconAssets.cleanup(app))
        assertEquals(3, SearchIconAssets.export(app, drafts.take(3).map { it.value }).size)
        assertFalse(File(app.filesDir, "search_icon_assets_v1/" + drafts[3].value.removePrefix("asset:") + ".png").exists())
    }

    @Test fun overrideCasPreservesNewerChangeAndPeekNeedsNoDisk() {
        background {
            SearchIconOverrides.update(app, "app:dev.example", null, "bookmark")
            assertThrows(IllegalArgumentException::class.java) {
                SearchIconOverrides.update(app, "app:dev.example", null, "chat")
            }
            assertEquals(mapOf("app:dev.example" to "bookmark"), SearchIconOverrides.read(app))
        }
        val noDisk = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = app
            override fun getFilesDir(): File = error("peek must not access files")
        }
        assertEquals("bookmark", SearchIconOverrides.peek(noDisk, "app:dev.example"))
        assertThrows(IllegalStateException::class.java) { SearchIconOverrides.read(app) }
    }

    @Test fun missingAssetCannotPublishAnOverride() = background {
        assertThrows(java.io.FileNotFoundException::class.java) {
            SearchIconOverrides.update(app, "app:dev.example", null, "asset:" + "a".repeat(64))
        }
        assertTrue(SearchIconOverrides.read(app).isEmpty())
    }

    @Test fun cleanupCannotEnterBetweenImageCommitAndItsReference() {
        val context = app
        val pool = Executors.newFixedThreadPool(2)
        val committed = CountDownLatch(1)
        val release = CountDownLatch(1)
        val cleanupStarted = CountDownLatch(1)
        try {
            val writer = pool.submit<String> {
                SearchIconAssets.commitAndReference(context, prepared(0xff234567.toInt())) { value ->
                    committed.countDown()
                    check(release.await(30, TimeUnit.SECONDS))
                    SearchIconOverrides.update(context, "app:dev.example", null, value)
                }
            }
            assertTrue(committed.await(30, TimeUnit.SECONDS))
            val cleaner = pool.submit<Int> {
                cleanupStarted.countDown(); SearchIconAssets.cleanup(context)
            }
            assertTrue(cleanupStarted.await(30, TimeUnit.SECONDS))
            assertFalse(cleaner.isDone)
            release.countDown()
            val value = writer.get(30, TimeUnit.SECONDS)
            assertEquals(0, cleaner.get(30, TimeUnit.SECONDS).toInt())
            assertEquals(value, background { SearchIconOverrides.read(context)["app:dev.example"] })
        } finally { release.countDown(); pool.shutdownNow() }
    }

    @Test fun mainThreadMisuseIsRejectedBeforeWaitingForStoreOrAssetLocks() {
        val context = app
        val pool = Executors.newSingleThreadExecutor()
        val held = CountDownLatch(1)
        val release = CountDownLatch(1)
        val timedOut = AtomicBoolean()
        try {
            val holder = pool.submit {
                synchronized(SearchIconOverrides) {
                    SearchIconAssets.withLock {
                        held.countDown()
                        // Only a deadlock guard, never a latency benchmark or performance assertion.
                        if (!release.await(10, TimeUnit.SECONDS)) timedOut.set(true)
                    }
                }
            }
            assertTrue(held.await(30, TimeUnit.SECONDS))
            assertThrows(IllegalStateException::class.java) { SearchIconOverrides.read(context) }
            assertThrows(IllegalStateException::class.java) { SearchIconOverrides.update(context, "app:dev.example", null, "app") }
            assertThrows(IllegalStateException::class.java) { SearchIconOverrides.replace(context, emptyMap(), emptyMap()) }
            assertThrows(IllegalStateException::class.java) { SearchIconAssets.readPng(context, "a".repeat(64)) }
            assertThrows(IllegalStateException::class.java) { SearchIconAssets.export(context, emptyList()) }
            assertFalse("A main-thread call waited until the background lock expired", timedOut.get())
            release.countDown()
            holder.get(30, TimeUnit.SECONDS)
        } finally { release.countDown(); pool.shutdownNow() }
    }
}
