package dev.omniflow.omniflow

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.webkit.WebView
import android.widget.CheckBox
import android.widget.TextView
import dev.omniflow.browser.R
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

/** Product entrances and preference integration; does not claim real Chromium/device coverage. */
@RunWith(org.robolectric.RobolectricTestRunner::class)
@Config(sdk=[33],qualifiers="w400dp-h800dp-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class BrowserProductNavigationTest {
    private val context get()=RuntimeEnvironment.getApplication()
    private fun descendants(view:View):List<View> = listOf(view)+
        if(view is ViewGroup)(0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else emptyList()
    private fun root(activity:BrowserActivity)=activity.window.decorView
    private fun panel(activity:BrowserActivity)=descendants(root(activity)).filterIsInstance<BrowserChromePanel>().single()
    private fun browser(activity:BrowserActivity)=descendants(root(activity)).filterIsInstance<WebView>().single()
    private fun home(activity:BrowserActivity)=descendants(root(activity)).filterIsInstance<BrowserHomePanel>().single()
    private fun menu(activity:BrowserActivity,label:String) {
        val chrome=panel(activity)
        chrome.openMenu()
        descendants(chrome).filterIsInstance<TextView>().single { it.text.toString()==label }.performClick()
    }
    private fun settings(activity:BrowserActivity):AlertDialog {
        menu(activity,"设置")
        return ShadowAlertDialog.getLatestAlertDialog()
    }
    @Before fun reset() {
        listOf(BrowserPreferences.PREFS,BrowserSessionStore.PREFERENCES,
            "omniflow_browser_bookmarks_v1","omniflow_browser_history_b1").forEach { name ->
            context.getSharedPreferences(name,Context.MODE_PRIVATE).edit().clear().commit()
        }
        BrowserPreferences(context).save(BrowserPreferences.Values(restoreSession=false))
    }

    @Test fun menuUsesReadingSettingsAndTwoExplicitDownloadOwners() {
        val controller=Robolectric.buildActivity(BrowserActivity::class.java,Intent(Intent.ACTION_MAIN)).setup().visible()
        try {
            val activity=controller.get()
            val chrome=panel(activity)
            chrome.openMenu()
            val labels=descendants(chrome).filterIsInstance<TextView>().map { it.text.toString() }
            assertTrue(labels.containsAll(listOf("阅读模式","设置","下载")))
            assertFalse(labels.contains("净化"))
            assertFalse(labels.contains("下载管理"))
            descendants(chrome).filterIsInstance<TextView>().single { it.text.toString()=="下载" }.performClick()
            val downloads=ShadowAlertDialog.getLatestAlertDialog()
            assertEquals(listOf("普通文件 · 系统下载管理器","媒体任务 · OmniFlow Media"),
                (0 until downloads.listView.adapter.count).map { downloads.listView.adapter.getItem(it).toString() })
            downloads.dismiss()
            val preferences=settings(activity)
            val preferenceLabels=descendants(preferences.window!!.decorView).filterIsInstance<TextView>().map { it.text.toString() }
            assertTrue(preferenceLabels.contains(activity.getString(R.string.browser_settings_default_engine)))
            assertTrue(preferenceLabels.contains(activity.getString(R.string.browser_settings_record_history)))
        } finally {
            ShadowAlertDialog.getLatestAlertDialog()?.dismiss()
            controller.pause().stop().destroy()
        }
    }

    @Test fun selectingDefaultEnginePersistsAndChangesAutomaticKeywordSearch() {
        val controller=Robolectric.buildActivity(BrowserActivity::class.java,Intent(Intent.ACTION_MAIN)).setup().visible()
        try {
            val activity=controller.get()
            val preferences=settings(activity)
            val engineRow=descendants(preferences.window!!.decorView).filterIsInstance<TextView>()
                .single { it.text.toString()==activity.getString(R.string.browser_settings_default_engine) }
            (engineRow.parent as View).performClick()
            val picker=ShadowAlertDialog.getLatestAlertDialog()
            val index=BrowserSearchPolicy.engines.indexOfFirst { it.id=="duckduckgo" }
            picker.listView.performItemClick(picker.listView.adapter.getView(index,null,picker.listView),index,index.toLong())
            assertEquals("duckduckgo",BrowserPreferences(context).defaultEngine)
            ShadowAlertDialog.getLatestAlertDialog()?.dismiss()
            val chrome=panel(activity)
            chrome.openSearch(false)
            chrome.input.setText("browser test")
            chrome.input.onEditorAction(EditorInfo.IME_ACTION_SEARCH)
            assertEquals("https://duckduckgo.com/?q=browser+test",shadowOf(browser(activity)).lastLoadedUrl)
            assertFalse(chrome.overlayOpen)
        } finally {
            ShadowAlertDialog.getLatestAlertDialog()?.dismiss()
            controller.pause().stop().destroy()
        }
    }

    @Test fun disablingHistoryInSettingsPreservesOldRecordsAndStopsNewPages() {
        val old="https://example.org/old"
        val target="https://example.org/new"
        BrowserHistoryStore(context).record(old,"Old history")
        val controller=Robolectric.buildActivity(BrowserActivity::class.java,Intent(Intent.ACTION_VIEW,Uri.parse(target))).setup().visible()
        try {
            val activity=controller.get()
            val preferences=settings(activity)
            val checkbox=descendants(preferences.window!!.decorView).filterIsInstance<CheckBox>()
                .single { it.text.toString()==activity.getString(R.string.browser_settings_record_history) }
            assertTrue(checkbox.isChecked)
            checkbox.performClick()
            assertFalse(BrowserPreferences(context).recordHistory)
            preferences.dismiss()
            val web=browser(activity)
            shadowOf(web).webViewClient.onPageFinished(web,target)
            assertEquals(listOf(old),BrowserHistoryStore(context).list().map { it.url })
        } finally {
            ShadowAlertDialog.getLatestAlertDialog()?.dismiss()
            controller.pause().stop().destroy()
        }
    }

    @Test fun homepagePinnedSiteOpensCompleteUrlAndMenuHomeReturnsToDashboard() {
        val url="https://example.org/article?signature=A%2FB+C&order=1"
        val store=BrowserBookmarkStore(context)
        store.toggle(url,"Pinned page")
        store.update(url,url,"Pinned page","阅读",true)
        val controller=Robolectric.buildActivity(BrowserActivity::class.java,Intent(Intent.ACTION_MAIN)).setup().visible()
        try {
            val activity=controller.get()
            assertEquals(View.VISIBLE,home(activity).visibility)
            descendants(home(activity)).single { it.contentDescription=="打开网站：Pinned page" }.performClick()
            assertEquals(url,shadowOf(browser(activity)).lastLoadedUrl)
            assertEquals(View.GONE,home(activity).visibility)
            menu(activity,"首页")
            assertEquals(BrowserUrlPolicy.BLANK,shadowOf(browser(activity)).lastLoadedUrl)
            assertEquals(View.VISIBLE,home(activity).visibility)
            assertEquals(1,descendants(home(activity)).count { it.contentDescription=="打开网站：Pinned page" })
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun removingHomePinInBookmarkManagerRefreshesVisibleHomepageImmediately() {
        val url="https://example.org/pinned"
        val store=BrowserBookmarkStore(context)
        store.toggle(url,"Pinned")
        store.update(url,url,"Pinned","",true)
        val controller=Robolectric.buildActivity(BrowserActivity::class.java,Intent(Intent.ACTION_MAIN)).setup().visible()
        var manager:AlertDialog?=null
        try {
            val activity=controller.get()
            descendants(home(activity)).filterIsInstance<TextView>()
                .single { it.text.toString()==activity.getString(R.string.browser_home_bookmarks) }.performClick()
            val bookmarks=ShadowAlertDialog.getLatestAlertDialog()
            manager=bookmarks
            shadowOf(Looper.getMainLooper()).idle()
            val row=bookmarks.listView.adapter.getView(0,null,bookmarks.listView)
            descendants(row).single { it.contentDescription=="管理收藏：Pinned" }.performClick()
            val actions=ShadowAlertDialog.getLatestAlertDialog()
            assertEquals("从首页移除",actions.listView.adapter.getItem(0).toString())
            actions.listView.performItemClick(actions.listView.adapter.getView(0,null,actions.listView),0,0)
            assertFalse(store.list().single().pinned)
            assertEquals(View.VISIBLE,home(activity).visibility)
            assertTrue(descendants(home(activity)).none { it.contentDescription=="打开网站：Pinned" })
        } finally {
            ShadowAlertDialog.getLatestAlertDialog()?.dismiss()
            manager?.dismiss()
            controller.pause().stop().destroy()
        }
    }
}
