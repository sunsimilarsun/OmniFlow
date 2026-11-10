package dev.omniflow.omniflow

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.webkit.RenderProcessGoneDetail
import android.widget.EditText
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
import java.time.Duration
import dev.omniflow.browser.R

/** Real Activity lifecycle under Robolectric, without claiming Chromium/device validation. */
@RunWith(org.robolectric.RobolectricTestRunner::class)
@Config(sdk = [33])
@LooperMode(LooperMode.Mode.PAUSED)
class BrowserSessionLifecycleTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private fun store() = BrowserSessionStore(context)
    private fun page(index: Int = 0) = BrowserSessionStore.Tab("https://example.org/page/$index?sig=a%2Bb", "Page $index")
    private fun viewIntent(url: String) = Intent(Intent.ACTION_VIEW, Uri.parse(url))
    private fun descendants(view: View): List<View> = listOf(view) +
        if (view is ViewGroup) (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else emptyList()
    private fun web(activity: BrowserActivity) = descendants(activity.window.decorView)
        .filterIsInstance<WebView>().single { it.visibility == View.VISIBLE }
    private fun open(activity: BrowserActivity, intent: Intent) {
        BrowserActivity::class.java.getDeclaredMethod("onNewIntent", Intent::class.java)
            .apply { isAccessible = true }.invoke(activity, intent)
    }
    private fun savedState(activity: BrowserActivity): Bundle = Bundle().also { state ->
        BrowserActivity::class.java.getDeclaredMethod("onSaveInstanceState", Bundle::class.java)
            .apply { isAccessible = true }.invoke(activity, state)
    }
    private fun flushDebounce() { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300)) }
    private fun clickDialog(dialog: AlertDialog, button: Int) {
        assertTrue(dialog.getButton(button).performClick())
        // Standard AlertDialog buttons dispatch their listener through a Handler.
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Before fun reset() {
        for (name in listOf(BrowserSessionStore.PREFERENCES, BrowserPreferences.PREFS,
            "omniflow_browser_history_b1", "omniflow_browser_bookmarks_v1")) {
            context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
        }
    }

    @Test fun normalStopPersistsThenColdStartRestoresTheSelectedTabLazily() {
        val first = Robolectric.buildActivity(BrowserActivity::class.java, viewIntent(page().url))
            .create().start().resume().visible()
        open(first.get(), viewIntent(page(1).url))
        first.pause().stop().destroy()
        val stored = store().load()!!
        assertEquals(listOf(page().url, page(1).url), stored.tabs.map { it.url })
        assertEquals(1, stored.activeIndex)
        assertFalse(stored.wasActive)

        val second = Robolectric.buildActivity(BrowserActivity::class.java, Intent(Intent.ACTION_MAIN))
            .create().start().resume().visible()
        try {
            assertEquals(page(1).url, shadowOf(web(second.get())).lastLoadedUrl)
            assertEquals(1, descendants(second.get().window.decorView).filterIsInstance<WebView>().size)
            assertTrue(store().load()!!.wasActive)
        } finally { second.pause().stop().destroy() }
    }

    @Test fun interruptedForegroundSessionWaitsForExplicitRecovery() {
        store().apply { save(listOf(page(), page(1)), 1); markActive(true) }
        val controller = Robolectric.buildActivity(BrowserActivity::class.java, Intent(Intent.ACTION_MAIN))
            .create().start().resume().visible()
        try {
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            assertTrue(dialog.isShowing)
            assertEquals("恢复标签", dialog.getButton(AlertDialog.BUTTON_POSITIVE).text.toString())
            assertEquals(BrowserUrlPolicy.BLANK, shadowOf(web(controller.get())).lastLoadedUrl)
            flushDebounce()
            assertEquals(listOf(page().url, page(1).url), store().load()!!.tabs.map { it.url })
            clickDialog(dialog, AlertDialog.BUTTON_POSITIVE)
            assertEquals(page(1).url, shadowOf(web(controller.get())).lastLoadedUrl)
            assertEquals(2, store().load()!!.tabs.size)
        } finally {
            ShadowAlertDialog.getLatestAlertDialog()?.dismiss()
            controller.pause().stop().destroy()
        }
    }

    @Test fun rotationUsesActivityStateWithoutDuplicatingAnExternalLaunch() {
        val incoming = viewIntent(page().url)
        val first = Robolectric.buildActivity(BrowserActivity::class.java, incoming)
            .create().start().resume().visible()
        open(first.get(), viewIntent(page(1).url))
        val state = savedState(first.get())
        first.pause().stop().destroy()
        val second = Robolectric.buildActivity(BrowserActivity::class.java, incoming)
            .create(state).start().resume().visible()
        try {
            assertEquals(page(1).url, shadowOf(web(second.get())).lastLoadedUrl)
            flushDebounce()
            assertEquals(listOf(page().url, page(1).url), store().load()!!.tabs.map { it.url })
        } finally { second.pause().stop().destroy() }
    }

    @Test fun closingLastTabClearsSessionAndTheNextLaunchStartsAtHome() {
        val first = Robolectric.buildActivity(BrowserActivity::class.java, viewIntent(page().url))
            .create().start().resume().visible()
        val root = first.get().window.decorView
        descendants(root).single { it.contentDescription == "展开全部操作" }.performClick()
        descendants(root).filterIsInstance<TextView>().single {
            it.text == first.get().getString(R.string.browser_chrome_tabs, 1)
        }.performClick()
        clickDialog(ShadowAlertDialog.getLatestAlertDialog(), AlertDialog.BUTTON_NEGATIVE)
        assertTrue(first.get().isFinishing)
        first.pause().stop().destroy()
        assertNull(store().load())

        val second = Robolectric.buildActivity(BrowserActivity::class.java, Intent(Intent.ACTION_MAIN))
            .create().start().resume().visible()
        try { assertEquals(BrowserUrlPolicy.BLANK, shadowOf(web(second.get())).lastLoadedUrl) }
        finally { second.pause().stop().destroy() }
    }

    @Test fun invalidExternalSharePreservesThePageAndOffersEditableFeedback() {
        val controller = Robolectric.buildActivity(BrowserActivity::class.java, viewIntent(page().url))
            .create().start().resume().visible()
        try {
            val original = web(controller.get())
            val invalid = "javascript:alert(1)"
            open(controller.get(), Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, invalid))
            assertSame(original, web(controller.get()))
            assertEquals(page().url, shadowOf(original).lastLoadedUrl)
            val fields = descendants(controller.get().window.decorView).filterIsInstance<EditText>()
            assertEquals(invalid, fields.single().text.toString())
            assertTrue(descendants(controller.get().window.decorView).filterIsInstance<TextView>()
                .any { it.text.toString().contains("仅支持 HTTP(S)") })
            open(controller.get(), Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "普通分享文字"))
            assertEquals("普通分享文字", fields.single().text.toString())
            assertEquals(page().url, shadowOf(original).lastLoadedUrl)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun keepingCorruptRecordStillAllowsLaterExternalNavigationWithoutOverwrite() {
        val prefs = context.getSharedPreferences(BrowserSessionStore.PREFERENCES, Context.MODE_PRIVATE)
        prefs.edit().putString(BrowserSessionStore.SESSION, "broken").putBoolean(BrowserSessionStore.ACTIVE, true).commit()
        val controller = Robolectric.buildActivity(BrowserActivity::class.java, Intent(Intent.ACTION_MAIN))
            .create().start().resume().visible()
        try {
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            assertEquals("保留原记录", dialog.getButton(AlertDialog.BUTTON_NEGATIVE).text.toString())
            clickDialog(dialog, AlertDialog.BUTTON_NEGATIVE)
            open(controller.get(), viewIntent(page().url))
            assertEquals(page().url, shadowOf(web(controller.get())).lastLoadedUrl)
            flushDebounce()
            assertEquals("broken", prefs.getString(BrowserSessionStore.SESSION, null))
            assertTrue(prefs.getBoolean(BrowserSessionStore.ACTIVE, false))
        } finally { controller.pause().stop().destroy() }
        assertEquals("broken", prefs.getString(BrowserSessionStore.SESSION, null))
        assertTrue(prefs.getBoolean(BrowserSessionStore.ACTIVE, false))
    }

    @Test fun fullSessionOffersReplacementWithoutOpeningANinthTab() {
        store().save((0..7).map(::page), 5)
        val controller = Robolectric.buildActivity(BrowserActivity::class.java, Intent(Intent.ACTION_MAIN))
            .create().start().resume().visible()
        try {
            val incoming = page(99).url
            open(controller.get(), viewIntent(incoming))
            var dialog = ShadowAlertDialog.getLatestAlertDialog()
            assertEquals("在当前标签打开", dialog.getButton(AlertDialog.BUTTON_POSITIVE).text.toString())
            clickDialog(dialog, AlertDialog.BUTTON_NEGATIVE)
            assertEquals(page(5).url, shadowOf(web(controller.get())).lastLoadedUrl)
            open(controller.get(), viewIntent(incoming))
            dialog = ShadowAlertDialog.getLatestAlertDialog()
            clickDialog(dialog, AlertDialog.BUTTON_POSITIVE)
            flushDebounce()
            assertEquals(incoming, shadowOf(web(controller.get())).lastLoadedUrl)
            val saved = store().load()!!
            assertEquals(8, saved.tabs.size)
            assertEquals(5, saved.activeIndex)
            assertEquals(incoming, saved.tabs[5].url)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun rotationAfterKeepingCorruptDataDoesNotAskAgainOrReplayOldInput() {
        val prefs = context.getSharedPreferences(BrowserSessionStore.PREFERENCES, Context.MODE_PRIVATE)
        prefs.edit().putString(BrowserSessionStore.SESSION, "broken").commit()
        val originalIntent = viewIntent(page().url)
        val first = Robolectric.buildActivity(BrowserActivity::class.java, originalIntent)
            .create().start().resume().visible()
        clickDialog(ShadowAlertDialog.getLatestAlertDialog(), AlertDialog.BUTTON_NEGATIVE)
        open(first.get(), viewIntent(page(1).url))
        val state = savedState(first.get())
        first.pause().stop().destroy()
        val second = Robolectric.buildActivity(BrowserActivity::class.java, originalIntent)
            .create(state).start().resume().visible()
        try {
            assertEquals(page(1).url, shadowOf(web(second.get())).lastLoadedUrl)
            assertFalse(ShadowAlertDialog.getLatestAlertDialog()?.isShowing == true)
            assertEquals("broken", prefs.getString(BrowserSessionStore.SESSION, null))
        } finally {
            ShadowAlertDialog.getLatestAlertDialog()?.dismiss()
            second.pause().stop().destroy()
        }
    }

    @Test fun incomingIntentDuringRecoveryIsAppliedOnceAfterTheLatestChoice() {
        store().apply { save(listOf(page()), 0); markActive(true) }
        val controller = Robolectric.buildActivity(BrowserActivity::class.java, viewIntent(page(1).url))
            .create().start().resume().visible()
        try {
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            open(controller.get(), viewIntent(page(2).url))
            assertEquals(BrowserUrlPolicy.BLANK, shadowOf(web(controller.get())).lastLoadedUrl)
            clickDialog(dialog, AlertDialog.BUTTON_POSITIVE)
            flushDebounce()
            assertEquals(page(2).url, shadowOf(web(controller.get())).lastLoadedUrl)
            assertEquals(listOf(page().url, page(2).url), store().load()!!.tabs.map { it.url })
        } finally {
            ShadowAlertDialog.getLatestAlertDialog()?.dismiss()
            controller.pause().stop().destroy()
        }
    }

    @Test fun recoveryDialogRotationRetainsOnlyTheLatestBoundedIncomingRequest() {
        store().apply { save(listOf(page()), 0); markActive(true) }
        val original = viewIntent(page(1).url)
        val first = Robolectric.buildActivity(BrowserActivity::class.java, original)
            .create().start().resume().visible()
        open(first.get(), viewIntent(page(2).url))
        val state = savedState(first.get())
        first.pause().stop().destroy()
        val second = Robolectric.buildActivity(BrowserActivity::class.java, original)
            .create(state).start().resume().visible()
        try {
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            assertTrue(dialog.isShowing)
            assertEquals(BrowserUrlPolicy.BLANK, shadowOf(web(second.get())).lastLoadedUrl)
            clickDialog(dialog, AlertDialog.BUTTON_POSITIVE)
            flushDebounce()
            assertEquals(page(2).url, shadowOf(web(second.get())).lastLoadedUrl)
            assertEquals(listOf(page().url, page(2).url), store().load()!!.tabs.map { it.url })
        } finally {
            ShadowAlertDialog.getLatestAlertDialog()?.dismiss()
            second.pause().stop().destroy()
        }
    }

    @Test fun rendererCrashRemainsAnUncleanSessionAfterNormalActivityStop() {
        val first = Robolectric.buildActivity(BrowserActivity::class.java, viewIntent(page().url))
            .create().start().resume().visible()
        val original = web(first.get())
        assertTrue(shadowOf(original).webViewClient.onRenderProcessGone(original, object : RenderProcessGoneDetail() {
            override fun didCrash() = true
            override fun rendererPriorityAtExit() = 0
        }))
        assertTrue(shadowOf(original).wasDestroyCalled())
        first.pause().stop().destroy()
        assertEquals(page().url, store().load()!!.tabs.single().url)
        assertTrue(store().load()!!.wasActive)

        val second = Robolectric.buildActivity(BrowserActivity::class.java, Intent(Intent.ACTION_MAIN))
            .create().start().resume().visible()
        try {
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            assertTrue(dialog.isShowing)
            assertEquals("恢复标签", dialog.getButton(AlertDialog.BUTTON_POSITIVE).text.toString())
            assertEquals(BrowserUrlPolicy.BLANK, shadowOf(web(second.get())).lastLoadedUrl)
            clickDialog(dialog, AlertDialog.BUTTON_NEGATIVE)
            assertEquals(BrowserUrlPolicy.BLANK, shadowOf(web(second.get())).lastLoadedUrl)
            assertEquals(listOf(BrowserUrlPolicy.BLANK), store().load()!!.tabs.map { it.url })
        } finally {
            ShadowAlertDialog.getLatestAlertDialog()?.dismiss()
            second.pause().stop().destroy()
        }
    }

    @Test fun rendererCrashRotationKeepsPlaceholderUntilExplicitRefresh() {
        val originalIntent = viewIntent(page().url)
        val first = Robolectric.buildActivity(BrowserActivity::class.java, originalIntent)
            .create().start().resume().visible()
        val original = web(first.get())
        assertTrue(shadowOf(original).webViewClient.onRenderProcessGone(original, object : RenderProcessGoneDetail() {
            override fun didCrash() = true
            override fun rendererPriorityAtExit() = 0
        }))
        val state = savedState(first.get())
        first.pause().stop().destroy()
        val second = Robolectric.buildActivity(BrowserActivity::class.java, originalIntent)
            .create(state).start().resume().visible()
        try {
            val root = second.get().window.decorView
            assertTrue(descendants(root).none { it is WebView })
            assertTrue(descendants(root).filterIsInstance<TextView>().any { it.text.contains("刷新") })
            assertTrue(store().load()!!.wasActive)
            descendants(root).single { it.contentDescription == "展开全部操作" }.performClick()
            descendants(root).filterIsInstance<TextView>().single { it.text == "刷新" }.performClick()
            assertEquals(page().url, shadowOf(web(second.get())).lastLoadedUrl)
            assertNotSame(original, web(second.get()))
        } finally { second.pause().stop().destroy() }
    }
}
