package dev.omniflow.omniflow

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.RectF
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SearchQrFlowTest {
    private fun descendants(view: View): List<View> = buildList {
        add(view)
        if (view is ViewGroup) for (i in 0 until view.childCount) addAll(descendants(view.getChildAt(i)))
    }
    private fun button(activity: SearchQrActivity, name: String): Button = descendants(activity.window.decorView)
        .filterIsInstance<Button>().single { it.text.toString() == name }
    private fun labels(activity: SearchQrActivity) = descendants(activity.window.decorView).filterIsInstance<TextView>().map { it.text.toString() }

    @Test fun openingQrPageAndChoosingPictureNeverRequestsCameraPermission() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).denyPermissions(Manifest.permission.CAMERA)
        val controller = Robolectric.buildActivity(SearchQrActivity::class.java).setup()
        try {
            val activity = controller.get()
            assertNull(shadowOf(activity).lastRequestedPermission)
            assertNull(shadowOf(activity).nextStartedActivity)
            button(activity, "选择图片识别").performClick()
            val picker = requireNotNull(shadowOf(activity).nextStartedActivityForResult)
            assertEquals(Intent.ACTION_OPEN_DOCUMENT, picker.intent.action)
            assertEquals("image/*", picker.intent.type)
            // Robolectric keeps a separate ordinary-start record for startActivityForResult.
            assertEquals(Intent.ACTION_OPEN_DOCUMENT, requireNotNull(shadowOf(activity).nextStartedActivity).action)
            assertNull(shadowOf(activity).nextStartedActivity)
            assertNull(shadowOf(activity).lastRequestedPermission)
            button(activity, "开始扫码 / 重试相机").performClick()
            val permission = requireNotNull(shadowOf(activity).lastRequestedPermission)
            assertArrayEquals(arrayOf(Manifest.permission.CAMERA), permission.requestedPermissions)
            // requestPermissions also records the platform permission-controller Intent.
            // Account for that explicit user action before checking that resume adds none.
            assertEquals("android.content.pm.action.REQUEST_PERMISSIONS",
                requireNotNull(shadowOf(activity).nextStartedActivity).action)
            assertNull(shadowOf(activity).nextStartedActivity)
            activity.onRequestPermissionsResult(permission.requestCode, arrayOf(Manifest.permission.CAMERA), intArrayOf(PackageManager.PERMISSION_DENIED))
            assertTrue(labels(activity).any { it.startsWith("未允许相机") })
            assertTrue(button(activity, "选择图片识别").isEnabled)
            controller.pause().resume()
            assertSame("Returning after denial cannot silently request again", permission, shadowOf(activity).lastRequestedPermission)
            assertNull(shadowOf(activity).nextStartedActivity)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun decodedPayloadRemainsInertUntilUserCopiesOrSearches() {
        val controller = Robolectric.buildActivity(SearchQrActivity::class.java).setup()
        try {
            val activity = controller.get()
            val payload = "intent://payment#Intent;scheme=weixin;end"
            activity.showDecoded(payload)
            assertTrue(labels(activity).contains(payload))
            assertEquals(View.GONE, button(activity, "打开网页链接").visibility)
            assertNull(shadowOf(activity).nextStartedActivity)
            button(activity, "复制内容").performClick()
            val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            assertEquals(payload, clipboard.primaryClip?.getItemAt(0)?.text.toString())
            assertNull(shadowOf(activity).nextStartedActivity)
            button(activity, "搜索识别内容").performClick()
            val search = requireNotNull(shadowOf(activity).nextStartedActivity)
            assertEquals(SearchMainActivity::class.java.name, search.component?.className)
            assertEquals(Intent.ACTION_SEND, search.action)
            assertEquals("text/plain", search.type)
            assertEquals(payload, search.getStringExtra(Intent.EXTRA_TEXT))
            assertNull(shadowOf(activity).nextStartedActivity)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun webLinkNeedsItsOwnClickAndLateBackgroundResultsAreIgnored() {
        val controller = Robolectric.buildActivity(SearchQrActivity::class.java).setup()
        try {
            val activity = controller.get()
            activity.showDecoded("https://example.org/qr")
            assertEquals(View.VISIBLE, button(activity, "打开网页链接").visibility)
            assertNull(shadowOf(activity).nextStartedActivity)
            button(activity, "打开网页链接").performClick()
            val link = requireNotNull(shadowOf(activity).nextStartedActivity)
            assertEquals(Intent.ACTION_VIEW, link.action)
            assertEquals("https://example.org/qr", link.data.toString())
            assertTrue(link.hasCategory(Intent.CATEGORY_BROWSABLE))
            controller.pause()
            activity.showDecoded("stale camera result")
            assertFalse(labels(activity).contains("stale camera result"))
            controller.resume()
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun rotationRestoresInertResultWithoutRestartingCameraOrOpeningContent() {
        val controller = Robolectric.buildActivity(SearchQrActivity::class.java).setup()
        val state = Bundle()
        controller.get().showDecoded("https://example.org/saved")
        controller.saveInstanceState(state).pause().stop().destroy()
        val restored = Robolectric.buildActivity(SearchQrActivity::class.java).create(state).start().resume().visible()
        try {
            assertTrue(labels(restored.get()).contains("https://example.org/saved"))
            assertNull(shadowOf(restored.get()).nextStartedActivity)
            assertNull(shadowOf(restored.get()).lastRequestedPermission)
        } finally { restored.pause().stop().destroy() }
    }

    @Test fun pngImageIsDecodedLocallyAndBadImageCancellationAndSizeLimitsFailClearly() {
        val matrix = QRCodeWriter().encode("local image", BarcodeFormat.QR_CODE, 256, 256)
        val pixels = IntArray(256 * 256) { if (matrix[it % 256, it / 256]) 0xff000000.toInt() else -1 }
        val bitmap = Bitmap.createBitmap(pixels, 256, 256, Bitmap.Config.ARGB_8888)
        val bytes = ByteArrayOutputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it); it.toByteArray() }
        bitmap.recycle()
        assertEquals("local image", SearchQrImages.decodeBytes(bytes))
        // Legacy Robolectric BitmapFactory invents dimensions for arbitrary bytes; empty input
        // exercises our real input guard without treating that shadow as an image-format validator.
        assertThrows(IllegalArgumentException::class.java) { SearchQrImages.decodeBytes(byteArrayOf()) }
        assertThrows(IllegalStateException::class.java) { SearchQrImages.readBounded(ByteArrayInputStream(bytes)) { false } }
        val endless = object : java.io.InputStream() {
            override fun read(): Int = 0
            override fun read(b: ByteArray, off: Int, len: Int): Int { java.util.Arrays.fill(b, off, off + len, 0); return len }
        }
        assertThrows(IllegalArgumentException::class.java) { SearchQrImages.readBounded(endless) { true } }
    }

    @Test fun previewCompensatesDisplayRotationWithoutRotatingTheSensorTwice() {
        for (sensor in listOf(0, 90, 180, 270)) for (rotation in listOf(0, 90, 180, 270)) {
            val transform = SearchQrCamera.previewTransform(1280, 720, 400, 280, sensor, rotation)
            val rectangle = RectF(0f, 0f, 400f, 280f)
            transform.mapRect(rectangle)
            assertEquals(200f, rectangle.centerX(), .01f)
            assertEquals(140f, rectangle.centerY(), .01f)
            assertTrue(rectangle.left <= .01f && rectangle.top <= .01f && rectangle.right >= 399.99f && rectangle.bottom >= 279.99f)
            val expectedRatio = if ((sensor + rotation) % 180 == 0) 1280f / 720f else 720f / 1280f
            assertEquals(expectedRatio, rectangle.width() / rectangle.height(), .001f)
            val up = floatArrayOf(200f, 0f)
            transform.mapPoints(up)
            when (rotation) {
                0 -> { assertEquals(200f, up[0], .01f); assertTrue(up[1] < 140f) }
                90 -> { assertTrue(up[0] < 200f); assertEquals(140f, up[1], .01f) }
                180 -> { assertEquals(200f, up[0], .01f); assertTrue(up[1] > 140f) }
                270 -> { assertTrue(up[0] > 200f); assertEquals(140f, up[1], .01f) }
            }
        }
    }

    @Test fun cancelledOrNonProgressingImageProviderCannotContinueReading() {
        var current = true
        var reads = 0
        val cancelled = object : java.io.InputStream() {
            override fun read(): Int = error("buffered read required")
            override fun read(b: ByteArray, off: Int, len: Int): Int { reads++; current = false; return 1 }
        }
        assertThrows(IllegalStateException::class.java) { SearchQrImages.readBounded(cancelled) { current } }
        assertEquals(1, reads)
        val empty = object : java.io.InputStream() {
            override fun read(): Int = 0
            override fun read(b: ByteArray, off: Int, len: Int): Int = 0
        }
        assertThrows(IllegalStateException::class.java) { SearchQrImages.readBounded(empty) { true } }
    }
}
