package dev.omniflow.rss

import android.app.Application
import android.content.DialogInterface
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageButton
import android.widget.TextView
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowAlertDialog

/** Software-render the actual Android view tree. Optional PNG output stays outside the app. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN-w360dp-h640dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeLayoutTest {
    private fun checkTree(view: View, width: Int, x: Int = 0) {
        if (view.visibility == View.GONE) return
        val left = x + view.left
        val name = if (view.id > 0) view.resources.getResourceEntryName(view.id) else view.javaClass.simpleName
        assertTrue("horizontal bounds: $name $left + ${view.width} > $width", left >= 0 && left + view.width <= width)
        if (view is Button || view is ImageButton) {
            assertTrue("touch target $name is only ${view.width}×${view.height}", view.width >= 48 && view.height >= 48)
        }
        if (view is TextView && view.text.isNotEmpty() && view.id != R.id.row_summary) {
            val layout = checkNotNull(view.layout)
            for (i in 0 until layout.lineCount) {
                assertEquals("clipped $name", 0, layout.getEllipsisCount(i))
            }
        }
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) checkTree(view.getChildAt(index), width, left)
        }
    }

    private fun render(activity: MainActivity, scene: String, width: Int, height: Int) {
        shadowOf(Looper.getMainLooper()).idle()
        val content = activity.findViewById<ViewGroup>(android.R.id.content)
        fun exact(size: Int) = View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY)
        content.measure(exact(width), exact(height))
        content.layout(0, 0, width, height)
        val image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(image)
        canvas.drawColor(Color.WHITE)
        content.draw(canvas)
        System.getenv("RSS_SCREENSHOT_DIR")?.let { output ->
            File(output).mkdirs()
            File(output, "$scene-${width}x$height.png").outputStream().use { stream ->
                assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, stream))
            }
        }
        val colors = mutableSetOf<Int>()
        for (y in 0 until height step 5) for (x in 0 until width step 5) colors += image.getPixel(x, y)
        assertTrue("blank output: $scene", colors.size > 12)
        checkTree(content, width)
        image.recycle()
    }

    private fun verify(width: Int, height: Int, scale: Float) {
        RuntimeEnvironment.setFontScale(scale)
        val app: Application = RuntimeEnvironment.getApplication()
        val entry = checkNotNull(app.packageManager.getLaunchIntentForPackage("dev.omniflow.rss"))
        val controller = Robolectric.buildActivity(MainActivity::class.java, entry).setup()
        val activity = controller.get()
        val main = shadowOf(Looper.getMainLooper())
        fun load() {
            repeat(550) {
                main.idle()
                if (activity.findViewById<View>(R.id.loading).visibility == View.GONE) return
                Thread.sleep(5)
            }
            fail("timed out loading offline samples")
        }
        fun tap(id: Int) {
            assertTrue(activity.findViewById<View>(id).performClick())
            main.idle()
        }
        try {
            load()
            render(activity, "feed-$scale", width, height)
            tap(R.id.open_article)
            render(activity, "reader-$scale", width, height)
            tap(R.id.back)
            tap(R.id.options)
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
            load()
            assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.error_panel).visibility)
            render(activity, "error-$scale", width, height)
        } finally {
            controller.pause().stop().destroy()
            RuntimeEnvironment.setFontScale(1f)
        }
    }

    @Test fun smallPhone() = verify(360, 640, 1f)
    @Test fun tallPhone() = verify(390, 844, 1f)
    @Test fun narrowPhoneLargeText() = verify(320, 568, 1.3f)
    @Test fun landscapePhone() = verify(720, 360, 1f)
}
