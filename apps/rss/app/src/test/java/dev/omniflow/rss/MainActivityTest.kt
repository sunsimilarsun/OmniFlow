package dev.omniflow.rss

import android.app.AlertDialog
import android.app.Application
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.window.BackEvent
import org.robolectric.shadows.ShadowApplication
import org.robolectric.shadows.ShadowWindowManagerGlobal
import android.widget.EditText
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowAlertDialog

/** Start with the installed package's MAIN/LAUNCHER mapping, never with an injected feed or fake store. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33, 35], qualifiers = "zh-rCN-w360dp-h640dp-port-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class MainActivityTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private lateinit var controller: ActivityController<MainActivity>
    private val screen get() = controller.get()
    private val list get() = screen.findViewById<ViewGroup>(R.id.articles)
    private val search get() = screen.findViewById<EditText>(R.id.search)
    private val dialog: AlertDialog get() = ShadowAlertDialog.getLatestAlertDialog()

    @Before fun launch() {
        app.getSharedPreferences(ReadingStore.FILE, Context.MODE_PRIVATE).edit().clear().commit()
        startFromLauncher()
    }

    private fun startFromLauncher() {
        val entry = checkNotNull(app.packageManager.getLaunchIntentForPackage("dev.omniflow.rss"))
        assertEquals(Intent.ACTION_MAIN, entry.action)
        assertTrue(entry.hasCategory(Intent.CATEGORY_LAUNCHER))
        assertEquals(MainActivity::class.java.name, entry.component?.className)
        controller = Robolectric.buildActivity(MainActivity::class.java, entry).setup()
        loaded()
    }

    @After fun close() {
        if (::controller.isInitialized && !screen.isDestroyed) controller.pause().stop().destroy()
    }

    private fun waitFor(message: String, condition: () -> Boolean) {
        repeat(600) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(5)
        }
        fail(message)
    }

    private fun loaded() = waitFor("local XML load timed out") {
        screen.findViewById<View>(R.id.loading).visibility == View.GONE
    }

    private fun text(id: Int) = screen.findViewById<TextView>(id).text.toString()
    private fun visible(id: Int) = screen.findViewById<View>(id).visibility == View.VISIBLE
    private fun tap(id: Int) {
        val control = screen.findViewById<View>(id)
        assertTrue("control is disabled: $id", control.isEnabled)
        assertTrue("missing action: $id", control.performClick())
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun title(index: Int) = list.getChildAt(index).findViewById<TextView>(R.id.row_title).text.toString()
    private fun row(index: Int, id: Int) {
        assertTrue(list.getChildAt(index).findViewById<View>(id).performClick())
        shadowOf(Looper.getMainLooper()).idle()
    }
    private fun choose(index: Int) {
        tap(R.id.source)
        val choices = dialog.listView
        assertTrue(choices.performItemClick(null, index, choices.getItemIdAtPosition(index)))
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Suppress("DEPRECATION")
    @Test fun launcherOpensWithoutNetworkOrHostAndReadsBundledSources() {
        val info = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS)
        assertTrue(info.requestedPermissions.isNullOrEmpty())
        assertEquals(0, app.applicationInfo.flags and ApplicationInfo.FLAG_ALLOW_BACKUP)
        assertEquals(6, list.childCount)
        assertEquals("全部 6", text(R.id.all))
        assertEquals("未读 6", text(R.id.unread))
        assertEquals("收藏 0", text(R.id.saved))
        assertEquals("沿着海岸，等灯塔亮起", title(0))
        assertTrue(title(1).contains("小书店"))
        tap(R.id.source)
        val sources = dialog.listView.adapter
        assertEquals(3, sources.count)
        assertTrue(sources.getItem(1).toString().contains("RSS 2.0"))
        assertTrue(sources.getItem(2).toString().contains("Atom 1.0"))
        dialog.dismiss()
    }

    @Test fun articleActionsPersistOnDiskAndAcrossFreshActivityLaunch() {
        row(0, R.id.open_article)
        assertEquals("已读", text(R.id.reader_state))
        assertTrue(text(R.id.reader_body).contains("修船铺"))
        val address = screen.findViewById<TextView>(R.id.reader_address)
        assertEquals("https://coast.example.invalid/light", address.text.toString())
        assertFalse(address.isClickable)
        assertTrue(address.urls.isEmpty())
        tap(R.id.toggle_save)
        assertEquals("取消收藏", text(R.id.toggle_save))
        tap(R.id.back)
        assertEquals("已读 1", text(R.id.read))
        assertEquals("收藏 1", text(R.id.saved))
        val disk = File(app.applicationInfo.dataDir, "shared_prefs/${ReadingStore.FILE}.xml")
        waitFor("preference changes did not reach the on-disk app sandbox") {
            runCatching { disk.readText() }.getOrDefault("").let {
                "read/coast:urn:sample:001" in it && "saved/coast:urn:sample:001" in it
            }
        }
        close()
        startFromLauncher()
        tap(R.id.saved)
        assertEquals(1, list.childCount)
        assertEquals("沿着海岸，等灯塔亮起", title(0))
        tap(R.id.read)
        assertEquals(1, list.childCount)
        choose(2) // Atom item shares the first RSS item's external ID.
        assertEquals("已读 0", text(R.id.read))
        assertEquals("收藏 0", text(R.id.saved))
        tap(R.id.unread)
        assertEquals(3, list.childCount)
        assertNull(shadowOf(screen).nextStartedActivity)
    }

    @Test fun freshPreferenceInstancesReadBothSavedFlagsAndTheirRemovalFromDisk() {
        val rss = Library { app.assets.open(it) }.load().items.first()
        val prefs = app.getSharedPreferences(ReadingStore.FILE, Context.MODE_PRIVATE)
        fun readCopy(name: String): Flags {
            // A fresh filename prevents SharedPreferences' process cache from satisfying this check.
            // A synchronous empty edit in the test waits for earlier asynchronous UI writes.
            assertTrue(prefs.edit().commit())
            val dir = File(app.applicationInfo.dataDir, "shared_prefs")
            val disk = File(dir, "${ReadingStore.FILE}.xml")
            disk.copyTo(File(dir, "$name.xml"))
            val separate = app.getSharedPreferences(name, Context.MODE_PRIVATE)
            assertNotSame(prefs, separate)
            return ReadingStore(separate).flags(rss)
        }

        row(0, R.id.open_article)
        tap(R.id.toggle_save)
        assertEquals(Flags(read = true, saved = true), readCopy("reading-both"))
        tap(R.id.toggle_read)
        assertEquals(Flags(read = false, saved = true), readCopy("reading-saved-only"))
        tap(R.id.toggle_save)
        assertEquals(Flags(), readCopy("reading-cleared"))
    }

    @Test fun filtersQuickBookmarksAndEmptySearchHaveIndependentEffects() {
        choose(1)
        assertEquals("海岸来信", text(R.id.source))
        assertEquals(3, list.childCount)
        search.setText("海岸 旧码头")
        assertEquals(1, list.childCount)
        row(0, R.id.quick_save)
        assertEquals("已读 0", text(R.id.read))
        assertEquals("收藏 1", text(R.id.saved))
        tap(R.id.saved)
        row(0, R.id.quick_save)
        assertEquals(0, list.childCount)
        assertTrue(visible(R.id.empty_panel))
        tap(R.id.show_all)
        assertEquals(6, list.childCount)
        search.setText("找不到的标题")
        assertEquals(0, list.childCount)
        assertTrue(visible(R.id.clear))
        tap(R.id.clear)
        assertEquals(6, list.childCount)
        assertEquals("未读 6", text(R.id.unread))
    }

    @Test fun manualUnreadSurvivesRotationAndReturningToFilteredResults() {
        tap(R.id.unread)
        row(0, R.id.open_article)
        tap(R.id.toggle_read)
        assertEquals("未读", text(R.id.reader_state))
        controller.recreate()
        loaded()
        assertTrue(visible(R.id.reader))
        assertEquals("沿着海岸，等灯塔亮起", text(R.id.reader_title))
        assertEquals("未读", text(R.id.reader_state))
        tap(R.id.back)
        assertEquals(6, list.childCount)
        row(0, R.id.open_article)
        tap(R.id.back)
        assertEquals(5, list.childCount)
        assertEquals("已读 1", text(R.id.read))
        assertTrue(title(0).contains("书店"))
    }

    @Test fun actualTruncationRetainsFeedAndUserStateUntilSuccessfulRecovery() {
        row(0, R.id.quick_save)
        row(1, R.id.open_article)
        tap(R.id.back)
        tap(R.id.options)
        assertTrue(dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick())
        shadowOf(Looper.getMainLooper()).idle()
        loaded()
        assertTrue(visible(R.id.error_panel))
        assertTrue(text(R.id.error_text).contains("XML 不完整"))
        assertTrue(text(R.id.error_text).contains("保留上次的 3 篇"))
        assertEquals(6, list.childCount)
        assertTrue(title(0).contains("灯塔"))
        assertEquals("收藏 1", text(R.id.saved))
        assertEquals("已读 1", text(R.id.read))
        controller.recreate()
        loaded()
        assertTrue(visible(R.id.error_panel))
        tap(R.id.retry)
        loaded()
        assertFalse(visible(R.id.error_panel))
        assertEquals(6, list.childCount)
        assertEquals("收藏 1", text(R.id.saved))
        assertEquals("已读 1", text(R.id.read))
        tap(R.id.reload)
        loaded()
        assertEquals(6, list.childCount)
    }

    @Test fun damagedSampleRequestedFromAScrolledListRevealsRecovery() {
        val feed = screen.findViewById<ScrollView>(R.id.feed_scroll)
        feed.scrollTo(0, 10_000)
        assertTrue("fixture must scroll", feed.scrollY > 0)
        tap(R.id.options)
        assertTrue(dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick())
        loaded()
        waitFor("warning remained above viewport") { feed.scrollY == 0 }
        assertTrue(visible(R.id.error_panel))
        tap(R.id.retry)
        loaded()
        assertFalse(visible(R.id.error_panel))
        assertEquals(6, list.childCount)
    }

    @Test fun summaryOnlyArticleNeverLaunchesAUrlOrInventsFullText() {
        choose(2)
        row(2, R.id.open_article)
        assertTrue(text(R.id.reader_summary).contains("公告栏"))
        assertEquals(app.getString(R.string.summary_only), text(R.id.reader_body))
        val address = screen.findViewById<TextView>(R.id.reader_address)
        assertFalse(address.performClick())
        assertNull(shadowOf(screen).nextStartedActivity)
        tap(R.id.toggle_save)
        tap(R.id.toggle_read)
        tap(R.id.back)
        assertEquals("收藏 1", text(R.id.saved))
        assertEquals("已读 0", text(R.id.read))
        assertEquals("未读 3", text(R.id.unread))
    }
    @Test @Config(sdk = [35])
    fun predictiveBackCanCancelOrReturnToTheFilteredList() {
        ShadowApplication.setEnableOnBackInvokedCallback(true)
        tap(R.id.unread)
        row(0, R.id.open_article)
        val cancelled = checkNotNull(ShadowWindowManagerGlobal.startPredictiveBackGesture(BackEvent.EDGE_LEFT))
        cancelled.moveBy(120f, 0f)
        cancelled.cancel()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(visible(R.id.reader))
        val completed = checkNotNull(ShadowWindowManagerGlobal.startPredictiveBackGesture(BackEvent.EDGE_LEFT))
        completed.moveBy(240f, 0f)
        completed.close()
        waitFor("back callback did not restore the list") { visible(R.id.home) }
        assertEquals(5, list.childCount)
    }
}
