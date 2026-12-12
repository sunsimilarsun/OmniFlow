package dev.omniflow.notes

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.Typeface
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import java.io.File

/** Real Android view measurement + optional native-Skia QA images. No on-device claim. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers="w360dp-h760dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class NotesLayoutTest : LauncherHarness() {
    private fun traverse(v: View, visit: (View) -> Unit) {
        visit(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) traverse(v.getChildAt(i),visit)
    }

    private fun inspect(name: String, width: Int, height: Int, vararg tags: String) {
        val stage = activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ViewGroup
        val out = System.getProperty("notes.renderDir")
        if (out != null) {
            val font = System.getProperty("notes.testFont")
            if (font != null) {
                val face = Typeface.createFromFile(font)
                traverse(stage) { if (it is TextView) it.setTypeface(face,it.typeface?.style ?: Typeface.NORMAL) }
            }
        }
        stage.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.EXACTLY))
        stage.layout(0,0,width,height)
        assertEquals(width,stage.width)
        assertEquals(height,stage.height)
        for (tag in tags) {
            val v = node(tag)
            val rect = Rect(0,0,v.width,v.height)
            stage.offsetDescendantRectToMyCoords(v,rect)
            assertTrue("$name: $tag empty: $rect",!rect.isEmpty)
            assertTrue("$name: $tag horizontally clipped: $rect",rect.left >= 0 && rect.right <= width)
            assertTrue("$name: $tag vertically clipped: $rect",rect.top >= 0 && rect.bottom <= height)
            if (v is android.widget.Button || tag.startsWith("note."))
                assertTrue("$name: $tag touch height: $rect",rect.height() >= 48)
        }
        if (out != null) {
            val bmp = Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888)
            bmp.eraseColor(android.graphics.Color.WHITE)
            stage.draw(Canvas(bmp))
            val dir = File(out)
            dir.mkdirs()
            File(dir,"$width-$name.png").outputStream().use { f ->
                assertTrue(bmp.compress(Bitmap.CompressFormat.PNG,100,f))
            }
            bmp.recycle()
        }
    }

    private fun walk(width: Int, height: Int) {
        launch()
        inspect("empty",width,height,"new","import","search","search.run","empty.title","tab.TRASH")
        selectBytes(fixture())
        inspect("clip",width,height,"clip.title","clip.source","clip.cancel","clip.confirm")
        tap("clip.cancel")
        tap("new")
        input("editor.title","山间的清晨")
        input("editor.tags","山野，散步")
        input("editor.body","# 从湖边出发\n绕过松林，沿着晨光下的小径慢慢走。\n\n- [ ] 水壶\n- [ ] 速写本\n> 记得留一点时间听风。")
        inspect("edit",width,height,"cancel","preview","save","editor.title","editor.body","format.task")
        tap("preview")
        inspect("preview",width,height,"resume","save","reader.title","reader.body")
        tap("save")
        tap("pin")
        inspect("read",width,height,"back","edit","reader.title","pin","archive","delete")
        tap("back")
        write("下周的阅读清单","读完第三章，记下关于色彩的几个问题。","阅读")
        tap("back")
        inspect("library",width,height,"note.0","note.1","new","search","tab.TRASH")
        tap("note.1")
        tap("delete")
        respond(true)
        inspect("undo",width,height,"undo","new","note.0")
        tap("undo")
        assertEquals("下周的阅读清单",text("reader.title"))
        tap("back")
        selectBytes(fixture("browser-native-export.json"))
        inspect("from-browser",width,height,"clip.title","clip.source","clip.body","clip.cancel","clip.confirm")
        tap("clip.confirm")
        inspect("imported",width,height,"reader.title","reader.source","reader.body","edit","delete")
        tap("back")
        selectBytes(fixture("browser-native-export.json"))
        inspect("duplicate",width,height,"clip.original","clip.cancel","clip.open")
        tap("clip.open")
        assertEquals("沿着湖岸，走进松林",text("reader.title"))
    }
    @Test @Config(qualifiers="w320dp-h568dp-mdpi")
    fun narrowPhoneKeepsImportActionsAvailableForLongUnicodeContent() {
        launch()
        inspect("narrow",320,568,"search","new","import")
        val sample = org.json.JSONObject(fixture().toString(Charsets.UTF_8))
        sample.put("title","山".repeat(120)).put("text","📗".repeat(4000))
        sample.getJSONObject("source").put("label","地".repeat(120))
        selectBytes(sample.toString().toByteArray())
        inspect("max-length",320,568,"clip.cancel","clip.confirm")
        tap("clip.confirm")
        inspect("max-reader",320,568,"edit","delete","archive")
        assertEquals(8000,text("reader.body").length)
    }

    @Test fun phone360() = walk(360,760)
    @Test @Config(qualifiers="w390dp-h844dp-mdpi") fun phone390() = walk(390,844)
    @Test @Config(qualifiers="w840dp-h1000dp-mdpi") fun largeWindow() = walk(840,1000)
}
