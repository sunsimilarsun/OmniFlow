package dev.omniflow.omniflow

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.os.Looper
import android.util.Xml
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.io.StringReader
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeSearchIconResolverTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private fun parse(xml: String): NativeSearchIconResolver.PackIndex =
        NativeSearchIconResolver.parseDocument(Xml.newPullParser().apply { setInput(StringReader(xml)) })

    @Test fun appfilterNormalizesShortComponentsAndDrawableCatalogPreservesCategories() {
        val index = parse("""<resources><category title="Browsers"/>
            <item component="ComponentInfo{com.example.app/.Main}" drawable="browser"/>
            <item component="ComponentInfo{com.example.app/com.example.app.Main}" drawable="duplicate"/>
            <item drawable="@drawable/another_browser"/>
            <item component="ComponentInfo{com.example.app/../bad}" drawable="bad/path"/>
            </resources>""")
        assertEquals("browser", index.components["com.example.app/com.example.app.Main"])
        assertEquals(1, index.components.size)
        assertEquals(listOf("browser", "duplicate", "another_browser"), index.icons.map { it.name })
        assertTrue(index.icons.all { it.category == "Browsers" })
        assertFalse(index.truncated)
    }

    @Test fun invalidComponentPathsAndXmlDeclarationsAreRejected() {
        assertNull(NativeSearchIconResolver.normalizeComponent("com.example/../Activity"))
        assertNull(NativeSearchIconResolver.normalizeComponent("file:///private"))
        assertThrows(IllegalArgumentException::class.java) {
            parse("<!DOCTYPE resources [<!ENTITY x SYSTEM 'file:///private'>]><resources/>")
        }
    }

    @Test fun oversizedPackCatalogIsBoundedAndReportsTruncation() {
        val document = buildString {
            append("<resources>")
            repeat(NativeSearchIconResolver.MAX_PACK_ITEMS + 3) { append("<item drawable=\"icon_$it\"/>") }
            append("</resources>")
        }
        val index = parse(document)
        assertEquals(NativeSearchIconResolver.MAX_PACK_ITEMS, index.icons.size)
        assertTrue(index.truncated)
    }

    @Test fun squareTargetFitsWideIconsWithoutStretchingOrChangingOriginalBounds() {
        var drawn: Rect? = null
        val icon = object : Drawable() {
            override fun getIntrinsicWidth() = 100
            override fun getIntrinsicHeight() = 50
            override fun draw(canvas: Canvas) { drawn = Rect(bounds) }
            override fun setAlpha(alpha: Int) = Unit
            override fun setColorFilter(filter: ColorFilter?) = Unit
            @Deprecated("Android Drawable contract") override fun getOpacity() = PixelFormat.TRANSLUCENT
        }
        icon.bounds = Rect(1, 2, 3, 4)
        val bitmap = NativeSearchIconResolver.fitCenter(icon, 64)
        assertEquals(64, bitmap.width); assertEquals(64, bitmap.height)
        assertEquals(Rect(0, 16, 64, 48), drawn)
        assertEquals(Rect(1, 2, 3, 4), icon.bounds)
    }

    @Test fun pickerRejectsUiThreadWorkAndMissingPackagesReturnNoPreview() {
        assertThrows(IllegalStateException::class.java) { NativeSearchIconResolver.listSources(context) }
        assertNull(onWorker { NativeSearchIconResolver.loadPng(context, "app:missing.local.icon", null, null, 64, 0) })
        assertThrows(IllegalArgumentException::class.java) {
            onWorker { NativeSearchIconResolver.listPackIcons(context, "missing.local.icon") }
        }
    }

    @Test fun cachedApplicationImageIsInvalidatedByPackageVersionAndRemoval() {
        val packageName = "com.omniflow.iconfixture"
        fun install(updated: Long) {
            val info = PackageInfo().apply {
                this.packageName = packageName
                lastUpdateTime = updated
                applicationInfo = ApplicationInfo().apply { this.packageName = packageName; icon = 0 }
            }
            shadowOf(context.packageManager).installPackage(info)
        }
        install(1)
        try {
            val first = resolve("app:$packageName")
            assertNotNull(first)
            assertSame(first, resolve("app:$packageName"))
            install(2)
            assertNotSame(first, resolve("app:$packageName"))
            NativeSearchIconResolver.invalidatePackage(packageName)
            shadowOf(context.packageManager).removePackage(packageName)
            assertNull(resolve("app:$packageName"))
        } finally { NativeSearchIconResolver.invalidatePackage(packageName) }
    }

    @Test fun cancellingQueuedIconWorkNeverDeliversAnOldImage() {
        val pool = NativeSearchIconResolver::class.java.getDeclaredField("worker")
            .apply { isAccessible = true }.get(null) as ThreadPoolExecutor
        val started = CountDownLatch(2)
        val release = CountDownLatch(1)
        var callbacks = 0
        try {
            repeat(2) { pool.execute { started.countDown(); release.await(5, TimeUnit.SECONDS) } }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            val request = NativeSearchIconResolver.load(context, "globe", null, null, 64, 0) { callbacks++ }!!
            assertTrue(request.cancel(true))
            release.countDown()
            onWorker { pool.submit {}.get(5, TimeUnit.SECONDS) }
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(0, callbacks)
        } finally { release.countDown() }
    }

    private fun resolve(value: String): Bitmap? {
        var result: Bitmap? = null
        NativeSearchIconResolver.load(context, value, null, null, 64, 0) {
            assertSame(Looper.getMainLooper(), Looper.myLooper())
            result = it
        }!!.get(5, TimeUnit.SECONDS)
        shadowOf(Looper.getMainLooper()).idle()
        return result
    }

    private fun <T> onWorker(action: () -> T): T {
        val executor = Executors.newSingleThreadExecutor()
        return try { executor.submit(Callable(action)).get(5, TimeUnit.SECONDS) }
        catch (failure: ExecutionException) { throw failure.cause!! }
        finally { executor.shutdownNow() }
    }
}
