package dev.omniflow.home

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.DialogInterface
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowAlertDialog

/** Click the actual launcher Activity; test-only apps never enter the shipping source set. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "zh-rCN-w360dp-h780dp-port-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class HomeEntryTest {
    private lateinit var controller: ActivityController<HomeActivity>
    private val activity: HomeActivity get() = controller.get()
    private val root: View get() = activity.window.decorView
    private val layoutFile get() = File(activity.noBackupFilesDir, "home_layout/layout.json")

    private fun <T> io(work: () -> T): T =
        HomeLayoutStore.worker.submit(Callable { work() }).get(30, TimeUnit.SECONDS)

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun settle() {
        idle()
        io { Unit }
        idle()
    }

    private fun launch(intent: Intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)) {
        controller = Robolectric.buildActivity(HomeActivity::class.java, intent).setup()
        settle()
        assertTrue("Home should render or show a recovery action", has("edit") || has("reload"))
    }

    @After fun cleanup() {
        if (::controller.isInitialized) {
            controller.pause().stop().destroy()
            settle()
        }
    }

    private fun restart() {
        controller.pause().stop().destroy()
        settle()
        launch()
    }

    private fun descendants(view: View): List<View> = buildList {
        add(view)
        if (view is ViewGroup) for (i in 0 until view.childCount) addAll(descendants(view.getChildAt(i)))
    }
    private fun has(id: String) = root.findViewWithTag<View>(id) != null
    private fun node(id: String): View = requireNotNull(root.findViewWithTag<View>(id)) {
        "Missing $id in " + descendants(root).mapNotNull { it.tag }.joinToString()
    }
    private fun visible() = descendants(root).filterIsInstance<TextView>().joinToString("\n") { it.text.toString() }

    private fun tap(id: String) {
        val v = node(id)
        assertTrue("$id should be enabled", v.isEnabled)
        assertTrue("$id did not handle click", v.performClick())
        settle()
    }
    private fun dialog(): AlertDialog {
        val current = requireNotNull(ShadowAlertDialog.getLatestAlertDialog())
        assertTrue(current.isShowing)
        return current
    }
    private fun pick(label: String) {
        val list = dialog().listView
        val at = (0 until list.adapter.count).firstOrNull { list.adapter.getItem(it).toString().contains(label) }
        requireNotNull(at) { "No option $label" }
        list.performItemClick(list.adapter.getView(at, null, list), at, list.adapter.getItemId(at))
        settle()
    }
    private fun confirm(positive: Boolean = true) {
        dialog().getButton(if (positive) DialogInterface.BUTTON_POSITIVE else DialogInterface.BUTTON_NEGATIVE)
            .performClick()
        settle()
    }
    private fun field() = descendants(dialog().window!!.decorView).filterIsInstance<EditText>().single()
    private fun saved() = io { HomeLayoutStore(activity).load() }
    private fun noLaunch() = assertNull("No click on an open action", shadowOf(activity).nextStartedActivity)

    @Test @Config(sdk = [24, 33, 35])
    fun actualEntryEditsSavesReopensPreviewsAndSwapsHistory() {
        launch()
        assertTrue(has("card-clock"))
        noLaunch()
        tap("add")
        pick("智能整理")
        tap("columns-6")
        tap("up-card-ai")
        tap("remove-card-notes")
        tap("item-card-ai")
        pick("修改卡片名称")
        field().setText("整理书单")
        confirm()
        tap("item-card-ai")
        pick("整行显示")
        tap("manage-pins")
        tap("favorite-rss")
        tap("up-pin-rss")
        tap("back")
        tap("groups")
        tap("new-group")
        field().setText("周末")
        confirm()
        tap("up-group-3")
        tap("back")
        tap("add")
        pick("媒体播放")
        tap("preview")
        assertTrue(has("card-media"))
        assertFalse(node("card-media").performClick())
        assertEquals(Snapshot(), saved())
        noLaunch()
        tap("save")
        val committed = saved()
        assertEquals(3, committed.current.active)
        assertEquals(listOf("日常", "周末", "阅读"), committed.current.groups.map { it.name })
        assertEquals(6, committed.current.columns)
        assertEquals(listOf(Tool.SEARCH, Tool.BROWSER, Tool.RSS, Tool.NOTES), committed.current.favorites)
        assertEquals(listOf("clock","todo","rss","ai","media"), committed.current.groups[0].cards.map { it.key })
        val custom = committed.current.groups[0].cards[3]
        assertTrue(custom.wide)
        assertEquals("整理书单", custom.alias)
        assertEquals(Board.defaults(), committed.previous)
        restart()
        assertTrue(node("group-3").isSelected)
        assertTrue(has("pin-rss"))
        tap("group-1")
        assertTrue(visible().contains("整理书单"))
        tap("history")
        tap("preview-previous")
        assertFalse(node("card-todo").performClick())
        assertFalse(has("card-ai"))
        tap("restore")
        confirm()
        restart()
        assertEquals(Board.defaults(), saved().current)
        assertFalse(has("group-3"))
        assertTrue(has("card-notes"))
        noLaunch()
        tap("history")
        tap("restore")
        confirm()
        assertTrue(has("group-3"))
        assertEquals(committed.current.select(1), saved().current)
        noLaunch()
    }

    // Robolectric's API 33 package parser can omit the manifest opt-in. Exercise
    // both application states explicitly in the test process. verify_apk.py
    // separately checks the actual manifest attribute in the compiled APK.
    private fun testBackMode(enabled: Boolean, test: () -> Unit) {
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            org.robolectric.shadows.ShadowApplication.setEnableOnBackInvokedCallback(enabled)
            return test()
        }
        if (android.os.Build.VERSION.SDK_INT < 33) return test()
        val info = org.robolectric.RuntimeEnvironment.getApplication().applicationInfo
        val type = ApplicationInfo::class.java
        val initial = type.getMethod("isOnBackInvokedCallbackEnabled").invoke(info) as Boolean
        val set = type.getMethod("setEnableOnBackInvokedCallback", Boolean::class.javaPrimitiveType)
        set.invoke(info, enabled)
        try {
            test()
        } finally {
            set.invoke(info, initial)
        }
    }

    @Test @Config(sdk = [33, 35])
    fun registeredBackActionLeavesPreviewThenProtectsUnsavedChanges() = testBackMode(true) {
        launch()
        fun systemBack() {
            // Test-only access to the callback registered on the real framework dispatcher.
            val proxy = activity.onBackInvokedDispatcher
            val dispatcher = requireNotNull(proxy.javaClass.getDeclaredField("mActualDispatcher")
                .apply { isAccessible = true }.get(proxy))
            val top = dispatcher.javaClass.getMethod("getTopCallback").invoke(dispatcher)
            val expected = HomeActivity::class.java.getDeclaredField("backHandler").apply {
                isAccessible = true
            }.get(activity)
            assertSame("Home should own the top in-app back callback", expected, top)
            (top as android.window.OnBackInvokedCallback).onBackInvoked()
            settle()
        }
        tap("edit")
        tap("columns-5")
        tap("preview")
        systemBack()
        assertTrue(has("columns-5"))
        systemBack()
        confirm(false)
        assertTrue(has("save"))
        systemBack()
        confirm()
        assertTrue(has("edit"))
        assertEquals(Snapshot(), saved())
        noLaunch()
    }

    @Test @Config(sdk = [24, 33, 35]) @Suppress("DEPRECATION")
    fun legacyBackAlsoProtectsUncommittedChanges() = testBackMode(false) {
        launch()
        tap("edit")
        tap("columns-5")
        tap("preview")
        activity.onBackPressed()
        settle()
        assertTrue(has("columns-5"))
        activity.onBackPressed()
        settle()
        confirm()
        assertTrue(has("edit"))
        assertEquals(Snapshot(), saved())
        noLaunch()
    }

    @Test fun groupValidationMoveRecreationAndCancelDoNotOverwriteSavedBoard() {
        launch()
        tap("edit")
        tap("groups")
        assertFalse(node("up-group-1").isEnabled)
        tap("new-group")
        field().setText("日常")
        confirm()
        assertNotNull(field().error)
        field().setText("通勤")
        confirm()
        tap("item-group-3")
        field().setText("旅途")
        confirm()
        tap("back")
        tap("group-1")
        tap("item-card-todo")
        pick("移到其他分组")
        pick("旅途")
        assertTrue(node("group-3").isSelected)
        assertTrue(has("item-card-todo"))
        controller.recreate()
        settle()
        assertTrue(has("item-card-todo"))
        assertTrue(node("group-3").isSelected)
        tap("cancel")
        confirm()
        assertFalse(has("group-3"))
        assertTrue(has("card-todo"))
        assertEquals(Snapshot(), saved())
        noLaunch()
    }

    @Test fun emptyGroupFavoriteAndCardRemovalRemainAfterColdStart() {
        launch()
        tap("manage-pins")
        tap("remove-pin-browser")
        tap("back")
        tap("remove-card-clock")
        tap("groups")
        tap("new-group")
        field().setText("稍后")
        confirm()
        tap("remove-group-2")
        confirm()
        tap("back")
        tap("save")
        restart()
        assertTrue(has("empty-add"))
        assertFalse(has("pin-browser"))
        assertFalse(has("group-2"))
        tap("group-1")
        assertFalse(has("card-clock"))
        tap("history")
        tap("reset")
        confirm()
        assertEquals(Board.defaults(), saved().current)
        noLaunch()
    }

    @Test fun invalidAndFutureRecordsNeverSilentlyOverwrite() {
        launch()
        tap("edit")
        tap("columns-5")
        tap("save")
        tap("edit")
        tap("columns-6")
        tap("save")
        assertTrue(layoutFile.exists())
        layoutFile.writeText("damaged")
        restart()
        assertTrue(has("safety"))
        assertEquals("damaged", layoutFile.readText())
        tap("safety")
        assertEquals(5, saved().current.columns)
        assertEquals("damaged", File(layoutFile.parentFile, "unreadable.json").readText())
        layoutFile.writeText("second")
        restart()
        tap("safety")
        assertEquals(5, saved().current.columns)
        assertEquals("damaged", File(layoutFile.parentFile, "unreadable.json").readText())
        assertEquals("second", File(layoutFile.parentFile, "unreadable-1.json").readText())
        val later = """{"version":55}"""
        layoutFile.writeText(later)
        restart()
        assertTrue(has("reload"))
        assertFalse(has("safety"))
        assertEquals(later, layoutFile.readText())
        noLaunch()
    }

    @Test fun failedSaveKeepsDraftAndExplicitRetryPersistsIt() {
        launch()
        tap("edit")
        tap("columns-6")
        val folder = requireNotNull(layoutFile.parentFile)
        assertFalse(folder.exists())
        // In the temporary test app sandbox only, a file blocks the new layout directory.
        folder.writeText("blocked")
        tap("save")
        assertTrue(shadowOf(dialog()).message.toString().contains("保存失败"))
        assertTrue(node("columns-6").isSelected)
        assertEquals("blocked", folder.readText())
        assertTrue(folder.delete())
        confirm()
        restart()
        assertEquals(6, saved().current.columns)
        assertEquals(Board.defaults(), saved().previous)
        noLaunch()
    }

    @Test fun focusAndEnterOpenTheChosenEditorWithoutLaunchingApps() {
        launch()
        val edit = node("edit")
        assertTrue(edit.requestFocus())
        for (action in listOf(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.ACTION_UP)) {
            edit.dispatchKeyEvent(android.view.KeyEvent(action, android.view.KeyEvent.KEYCODE_ENTER))
        }
        settle()
        assertTrue(has("columns-4"))
        assertTrue(has("preview"))
        noLaunch()
    }

    @Test fun concurrentRevisionAndMainThreadAccessAreRejected() {
        launch()
        val store = HomeLayoutStore(activity)
        assertThrows(IllegalStateException::class.java) { store.load() }
        io { store.save(0, Board.defaults().copy(columns = 5)) }
        tap("edit")
        tap("columns-6")
        tap("save")
        assertTrue(dialog().isShowing)
        assertTrue(shadowOf(dialog()).message.toString().contains("另一个窗口"))
        confirm()
        assertEquals(5, saved().current.columns)
        assertTrue(has("edit"))
    }

    private fun install(tool: Tool, exported: Boolean = true, launcher: Boolean = true): ComponentName {
        val pkg = tool.packageName
        val name = if (tool == Tool.NOTES) dev.omniflow.notes.TestLauncher::class.java.name else "$pkg.LocalTestTarget"
        val component = ComponentName(pkg, name)
        val appInfo = ApplicationInfo().apply {
            packageName = pkg
            enabled = true
            uid = 12000 + tool.ordinal
            targetSdkVersion = 33
        }
        val entry = ActivityInfo().apply {
            this.name = name
            packageName = pkg
            this.exported = exported
            enabled = true
            applicationInfo = appInfo
        }
        val peer = PackageInfo().apply {
            packageName = pkg
            applicationInfo = appInfo
            // Register the component once below so Robolectric allocates its filter list.
        }
        val manager = shadowOf(activity.packageManager)
        manager.installPackage(peer)
        manager.addOrUpdateActivity(entry)
        if (launcher) manager.addIntentFilterForActivity(component, IntentFilter(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        })
        return component
    }

    private fun takeIntent(component: ComponentName): Intent {
        val opened = requireNotNull(shadowOf(activity).nextStartedActivity)
        assertEquals(Intent.ACTION_MAIN, opened.action)
        assertEquals(setOf(Intent.CATEGORY_LAUNCHER), opened.categories)
        assertEquals(component, opened.component)
        assertNull(opened.data)
        assertNull(opened.clipData)
        assertNull(opened.extras)
        assertEquals(0, opened.flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION))
        assertTrue(opened.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        noLaunch()
        return opened
    }

    @Test @Config(sdk = [24, 33, 35])
    fun installedTestTargetOnlyOpensOnClickWithExplicitEmptyIntent() {
        val inbound = Intent(Intent.ACTION_VIEW).apply {
            putExtra("tool", "notes")
            putExtra("secret", "must-not-forward")
        }
        launch(inbound)
        val target = install(Tool.NOTES)
        controller.pause().resume()
        settle()
        noLaunch()
        tap("edit")
        tap("preview")
        assertFalse(node("card-notes").performClick())
        noLaunch()
        tap("cancel")
        tap("cancel")
        noLaunch()
        tap("card-notes")
        val outgoing = takeIntent(target)
        val probe = Robolectric.buildActivity(dev.omniflow.notes.TestLauncher::class.java, outgoing).setup()
        assertTrue(probe.get().receivedCleanLaunch)
        probe.pause().stop().destroy()
        tap("pin-notes")
        takeIntent(target)
        tap("pin-all")
        noLaunch()
        tap("open-notes")
        takeIntent(target)
        assertEquals(Snapshot(), saved())
    }

    @Test fun unavailableStaysLocalUntilExplicitRetryAndNeverRedirectsToOtherInstalledApps() {
        launch()
        val browser = install(Tool.BROWSER)
        tap("card-todo")
        assertTrue(shadowOf(dialog()).message.toString().contains("未找到"))
        assertTrue(visible().contains("不可用"))
        noLaunch()
        confirm(false)
        tap("edit")
        tap("preview")
        assertFalse(node("card-todo").performClick())
        assertFalse(visible().contains("重试"))
        noLaunch()
        tap("cancel")
        tap("cancel")
        tap("pin-browser")
        takeIntent(browser)
        tap("card-todo")
        noLaunch()
        val todo = install(Tool.TODO)
        noLaunch()
        confirm()
        takeIntent(todo)
        assertFalse(visible().contains("不可用"))
        assertEquals(Snapshot(), saved())
    }

    @Test fun nonExportedOrNonLauncherTargetsAreNotStarted() {
        launch()
        install(Tool.RSS, exported = false)
        install(Tool.MEDIA, launcher = false)
        tap("card-rss")
        assertTrue(dialog().isShowing)
        noLaunch()
        confirm(false)
        tap("card-media")
        assertTrue(dialog().isShowing)
        noLaunch()
        confirm(false)
        assertTrue(node("card-media").contentDescription.contains("不可用"))
    }

    @Test fun launchRacesAndSystemRefusalAreHandled() {
        launch()
        install(Tool.RSS)
        val rejecting = Robolectric.buildActivity(RejectingActivity::class.java).setup()
        val launcher = ToolLauncher(rejecting.get())
        assertEquals(LaunchResult.BLOCKED, launcher.open(Tool.RSS))
        rejecting.get().gone = true
        assertEquals(LaunchResult.MISSING, launcher.open(Tool.RSS))
        rejecting.pause().stop().destroy()
    }

    @Test fun allEightPredefinedDestinationsResolveOnlyTheirOwnExplicitComponent() {
        launch()
        val entries = Tool.entries.associateWith { install(it) }
        tap("pin-all")
        noLaunch()
        entries.forEach { (tool, component) ->
            tap("open-${tool.id}")
            takeIntent(component)
        }
    }

    private fun capture(name: String, width: Int, height: Int) {
        val body = activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
        body.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
        body.layout(0, 0, width, height)
        val all = descendants(body)
        assertTrue(all.filter { it.isClickable && it.isEnabled && it.visibility == View.VISIBLE }
            .all { it.width >= 48 && it.height >= 48 })
        for (v in all.filter { it.isClickable && it.isEnabled && it.visibility == View.VISIBLE }) {
            val position = IntArray(2)
            v.getLocationInWindow(position)
            val origin = IntArray(2)
            body.getLocationInWindow(origin)
            val x = position[0] - origin[0]
            assertTrue("Control ${v.tag} outside the $width dp screen at $x", x >= 0 && x + v.width <= width)
        }
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        body.draw(Canvas(bitmap))
        val colors = mutableSetOf<Int>()
        for (x in 0 until width step 9) for (y in 0 until height step 11) colors.add(bitmap.getPixel(x, y))
        assertTrue("The app must render multiple colors", colors.size > 10)
        System.getProperty("home.capture")?.let { path ->
            val directory = File(path)
            directory.mkdirs()
            File(directory, "$name-$width.png").outputStream().use { out ->
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
            }
        }
        bitmap.recycle()
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(sdk = [35])
    fun actualViewsAtPhoneWidths() {
        launch()
        capture("home", 360, 780)
        tap("edit")
        capture("editor", 360, 780)
        tap("groups")
        capture("groups", 360, 780)
        tap("back")
        tap("manage-pins")
        capture("favorites", 360, 780)
        tap("back")
        tap("columns-6")
        tap("preview")
        capture("preview", 360, 780)
        tap("save")
        tap("history")
        capture("history", 360, 780)
        tap("back")
        tap("card-rss")
        confirm(false)
        capture("unavailable", 360, 780)
        tap("pin-all")
        capture("catalog", 360, 780)
        noLaunch()
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(sdk = [35], qualifiers = "zh-rCN-w390dp-h844dp-port-mdpi")
    fun renderWiderPhoneUsingRealScreenConfiguration() {
        launch()
        capture("home", 390, 844)
        noLaunch()
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(sdk = [35], qualifiers = "zh-rCN-w390dp-h844dp-port-night-mdpi")
    fun renderDarkTheme() {
        launch()
        assertTrue(Ui(activity).night)
        capture("night", 390, 844)
        noLaunch()
    }
}

class RejectingActivity : Activity() {
    var gone = false
    override fun startActivity(intent: Intent) {
        if (gone) throw ActivityNotFoundException("Target removed")
        else throw SecurityException("Test target denied")
    }
}
