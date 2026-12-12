package dev.omniflow.actions

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.io.FileOutputStream
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** Native Skia draws the Android views. This is not an emulator or device run. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35,36], qualifiers = "zh-rCN-w390dp-h844dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LayoutTest {
    @Test fun phone390() = inspect(390,844)
    @Test @Config(qualifiers = "zh-rCN-w360dp-h800dp-port-mdpi")
    fun phone360() = inspect(360,800)
    @Test @Config(qualifiers = "zh-rCN-w320dp-h640dp-port-mdpi")
    fun small320() = inspect(320,640)
    @Test @Config(qualifiers = "zh-rCN-w720dp-h360dp-land-mdpi")
    fun landscape() = inspect(720,360)
    @Test @Config(qualifiers = "zh-rCN-w1024dp-h800dp-land-mdpi")
    fun tablet() = inspect(1024,800)

    private fun inspect(width:Int, height:Int) {
        val context=ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(LocalBook.FILE)
        val launcher=context.packageManager.getLaunchIntentForPackage(context.packageName)!!
        val activity=Robolectric.buildActivity(MainActivity::class.java, launcher).setup()
        val app=activity.get()
        val root=app.findViewById<ViewGroup>(R.id.root)
        fun snapshot(name:String, primaryId:Int) {
            ShadowLooper.idleMainLooper()
            root.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.EXACTLY))
            root.layout(0,0,width,height)
            assertEquals(width,root.width)
            assertEquals(height,root.height)
            val action=root.findViewById<View>(primaryId)
            val area=Rect(0,0,action.width,action.height)
            root.offsetDescendantRectToMyCoords(action,area)
            assertTrue("$name action outside the available height: $area",area.top>=0 && area.bottom<=height)
            assertTrue("$name primary touch height",action.height>=48)
            assertTrue("$name requires a scrollable work area",root.findViewById<View>(R.id.scroll).height>96)
            fun walk(child:View) {
                if (child.visibility != View.VISIBLE) return
                val bounds=Rect(0,0,child.width,child.height)
                root.offsetDescendantRectToMyCoords(child,bounds)
                assertTrue("$name overflows horizontally: $bounds ${child.javaClass.simpleName}",
                    bounds.left >= -1 && bounds.right <= width+1)
                if (child is TextView && child !is EditText) {
                    child.layout?.let { lines ->
                        for (line in 0 until lines.lineCount) {
                            assertEquals("$name label clipped: ${child.text}",0,lines.getEllipsisCount(line))
                        }
                    }
                }
                if (child is ViewGroup) for(i in 0 until child.childCount) walk(child.getChildAt(i))
            }
            for (i in 0 until root.childCount) walk(root.getChildAt(i))
            val bitmap=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888)
            root.draw(Canvas(bitmap))
            val sampled = mutableSetOf<Int>()
            for (x in 0 until width step 8) for (y in 0 until height step 8) sampled += bitmap.getPixel(x,y)
            assertTrue("Expected a drawn view tree",sampled.size>10)
            System.getProperty("actions.render.dir")?.let { folder ->
                File(folder).mkdirs()
                FileOutputStream(File(folder,"api${Build.VERSION.SDK_INT}-$width-$name.png")).use {
                    assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,it))
                }
            }
            bitmap.recycle()
        }
        try {
            snapshot("editor",R.id.preview)
            app.findViewById<View>(R.id.sample).performClick()
            snapshot("sample",R.id.preview)
            app.findViewById<View>(R.id.preview).performClick()
            snapshot("review",R.id.apply)
            app.findViewById<View>(R.id.back_edit).performClick()
            app.findViewById<EditText>(R.id.text_input).setText("  "+ "文本🙂".repeat(150) + "  ")
            app.findViewById<View>(R.id.preview).performClick()
            snapshot("long",R.id.apply)
            app.findViewById<View>(R.id.share).performClick()
            ShadowLooper.idleMainLooper()
            val consent = checkNotNull(app.popup)
            val confirm = consent.findViewById<View>(R.id.share_confirm)
            val cancel = consent.findViewById<View>(R.id.dialog_cancel)
            val pane = consent.findViewById<ViewGroup>(android.R.id.content)
            val actualWidth = checkNotNull(consent.window).attributes.width
            assertTrue("Consent width outside viewport", actualWidth in 240..width)
            pane.measure(View.MeasureSpec.makeMeasureSpec(actualWidth,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height-48,View.MeasureSpec.AT_MOST))
            pane.layout(0,0,pane.measuredWidth,pane.measuredHeight)
            assertTrue("Consent content exceeds the screen",pane.height in 1..(height-48))
            for (button in listOf(confirm,cancel)) {
                val area = Rect(0,0,button.width,button.height)
                pane.offsetDescendantRectToMyCoords(button,area)
                assertTrue("Consent target too small",button.height>=48 && button.width>=48)
                assertTrue("Consent button clipped: $area", area.top>=0 && area.bottom<=pane.height &&
                    area.left>=0 && area.right<=pane.width)
            }
            assertTrue("No reviewable payload",consent.findViewById<View>(R.id.dialog_body).height>0)
            cancel.performClick()
            ShadowLooper.idleMainLooper()
            assertNull(app.popup)
            assertNotNull(app.workspace.review)
        } finally {
            activity.pause().stop().destroy()
            context.deleteDatabase(LocalBook.FILE)
        }
    }
}
