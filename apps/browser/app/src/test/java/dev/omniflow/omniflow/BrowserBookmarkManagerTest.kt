package dev.omniflow.omniflow

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.Spinner
import android.widget.TextView
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowAlertDialog

@RunWith(org.robolectric.RobolectricTestRunner::class)
@Config(sdk=[33])
@LooperMode(LooperMode.Mode.PAUSED)
class BrowserBookmarkManagerTest {
    private fun descendants(view:View):List<View> = listOf(view)+
        if(view is ViewGroup)(0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else emptyList()
    @Before fun reset() {
        RuntimeEnvironment.getApplication().getSharedPreferences("omniflow_browser_bookmarks_v1",Context.MODE_PRIVATE)
            .edit().clear().commit()
        RuntimeEnvironment.getApplication().getSharedPreferences(BrowserPreferences.PREFS,Context.MODE_PRIVATE)
            .edit().clear().commit()
    }

    @Test fun queryAndFolderPickerControlTheVisibleListAndOpenExactUrl() {
        val controller=Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val activity=controller.get()
            val store=BrowserBookmarkStore(activity)
            val alpha="https://example.org/alpha?sig=A%2FB+C"
            val beta="https://example.org/beta"
            store.toggle(alpha,"Alpha")
            store.update(alpha,alpha,"Alpha","学习",false)
            store.toggle(beta,"Beta")
            store.update(beta,beta,"Beta","工作",false)
            var opened:String?=null
            BrowserBookmarkManager(activity,store,{ opened=it },{}).show()
            val manager=ShadowAlertDialog.getLatestAlertDialog()
            shadowOf(Looper.getMainLooper()).idle()
            val root=manager.window!!.decorView
            val search=descendants(root).filterIsInstance<EditText>().single()
            val picker=descendants(root).filterIsInstance<Spinner>().single()
            val list=manager.listView
            assertEquals(2,list.adapter.count)
            search.setText("ALPHA")
            assertEquals(alpha,(list.adapter.getItem(0) as BrowserBookmarkStore.Entry).url)
            val work=(0 until picker.adapter.count).single { picker.adapter.getItem(it)=="工作" }
            picker.setSelection(work)
            shadowOf(Looper.getMainLooper()).idle()
            assertNull(list.adapter.getItem(0))
            search.setText("")
            assertEquals(beta,(list.adapter.getItem(0) as BrowserBookmarkStore.Entry).url)
            picker.setSelection(0)
            shadowOf(Looper.getMainLooper()).idle()
            search.setText("Alpha")
            val row=list.adapter.getView(0,null,list)
            descendants(row).single { it.contentDescription=="打开收藏：Alpha" }.performClick()
            assertEquals(alpha,opened)
            assertFalse(manager.isShowing)
        } finally {
            ShadowAlertDialog.getLatestAlertDialog()?.dismiss()
            controller.pause().stop().destroy()
        }
    }

    @Test fun invalidEditKeepsDialogAndValidEditUpdatesHomepagePin() {
        val controller=Robolectric.buildActivity(Activity::class.java).setup()
        var main:AlertDialog?=null
        try {
            val activity=controller.get()
            val store=BrowserBookmarkStore(activity)
            val url="https://example.org/saved?sig=retain%2Bvalue"
            store.toggle(url,"Before")
            var updates=0
            BrowserBookmarkManager(activity,store,{}, { updates++ }).show()
            val manager=ShadowAlertDialog.getLatestAlertDialog()
            main=manager
            shadowOf(Looper.getMainLooper()).idle()
            val row=manager.listView.adapter.getView(0,null,manager.listView)
            descendants(row).filterIsInstance<TextView>().single { it.text=="编辑" }.performClick()
            val editor=ShadowAlertDialog.getLatestAlertDialog()
            // Dialog delivers OnShow through the main queue; let the editor install
            // its validating save listener before simulating the next user event.
            shadowOf(Looper.getMainLooper()).idle()
            val fields=descendants(editor.window!!.decorView).filterIsInstance<EditText>()
            val address=fields.single { it.contentDescription=="HTTP(S) 网址" }
            val title=fields.single { it.contentDescription=="标题" }
            address.setText("javascript:alert(1)")
            editor.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            assertTrue(editor.isShowing)
            assertNotNull(address.error)
            assertEquals("Before",store.list().single().title)
            assertEquals(0,updates)
            address.setText(url)
            title.setText("After")
            descendants(editor.window!!.decorView).filterIsInstance<CheckBox>().single().isChecked=true
            editor.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            assertFalse(editor.isShowing)
            assertEquals(1,updates)
            assertEquals(BrowserBookmarkStore.Entry(url,"After","",true),store.list().single())
        } finally {
            ShadowAlertDialog.getLatestAlertDialog()?.dismiss()
            main?.dismiss()
            controller.pause().stop().destroy()
        }
    }

    @Test @Config(qualifiers="notnight")
    fun bookmarkDialogsUseSelectedThemeEvenWhenSystemIsLight() {
        val controller=Robolectric.buildActivity(Activity::class.java).setup()
        var main:AlertDialog?=null
        try {
            val activity=controller.get()
            val store=BrowserBookmarkStore(activity)
            val url="https://example.org/theme"
            store.toggle(url,"Theme bookmark")
            val preferences=BrowserPreferences(activity)
            for(theme in listOf("dark","light")) {
                preferences.save(preferences.read().copy(theme=theme))
                val colors=OmniPalette(theme=="dark")
                BrowserBookmarkManager(activity,store,{},{}).show()
                val manager=ShadowAlertDialog.getLatestAlertDialog()
                main=manager
                shadowOf(Looper.getMainLooper()).idle()
                val search=descendants(manager.window!!.decorView).filterIsInstance<EditText>().single()
                assertEquals(colors.text,search.currentTextColor)
                assertEquals(colors.panel,((search.parent as View).background as ColorDrawable).color)
                val styled=manager.context.obtainStyledAttributes(intArrayOf(android.R.attr.colorBackground))
                try { assertEquals(theme=="dark",Color.luminance(styled.getColor(0,Color.WHITE))<0.5f) }
                finally { styled.recycle() }
                val row=manager.listView.adapter.getView(0,null,manager.listView)
                assertEquals(colors.panel,(row.background as ColorDrawable).color)
                descendants(row).single { it.contentDescription=="编辑收藏：Theme bookmark" }.performClick()
                val editor=ShadowAlertDialog.getLatestAlertDialog()
                val fields=descendants(editor.window!!.decorView).filterIsInstance<EditText>()
                assertEquals(3,fields.size)
                assertTrue(fields.all { it.currentTextColor==colors.text })
                assertTrue(fields.all { ((it.parent as View).background as ColorDrawable).color==colors.panel })
                assertEquals(colors.text,descendants(editor.window!!.decorView).filterIsInstance<CheckBox>().single().currentTextColor)
                editor.dismiss()
                manager.dismiss()
            }
        } finally {
            ShadowAlertDialog.getLatestAlertDialog()?.dismiss()
            main?.dismiss()
            controller.pause().stop().destroy()
        }
    }
}
