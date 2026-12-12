package dev.omniflow.omniflow

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.ResolveInfo
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.ListView
import android.widget.TextView
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlertDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SearchPageSetupActivityTest {
    private val app: Context get() = RuntimeEnvironment.getApplication()
    private val original = NativeRouteStore.Rule("coolapk", "酷安", "ka", "", "specifiedApp",
        "app_search", "com.coolapk.market", "com.coolapk.market.view.search.SuperSearchActivity",
        entryType = "search_page")

    private fun views(view: View): List<View> = buildList {
        add(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) addAll(views(view.getChildAt(index)))
    }

    private fun button(activity: SearchPageSetupActivity, title: String) =
        views(activity.window.decorView).filterIsInstance<Button>().single { it.text.toString() == title }

    private fun field(activity: SearchPageSetupActivity, title: String) =
        views(activity.window.decorView).filterIsInstance<EditText>().single { it.contentDescription == title }

    private fun await(check: () -> Boolean) {
        val expires = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        do {
            shadowOf(Looper.getMainLooper()).idle()
            if (check()) return
            Thread.sleep(5)
        } while (System.nanoTime() < expires)
        fail("未等到表单更新")
    }

    private fun ready(activity: SearchPageSetupActivity) = await {
        views(activity.window.decorView).any { it.contentDescription == "搜索来源名称" }
    }

    @Test fun chooseInstalledAppAndMatchingSearchPageUpdatesTheOriginalSourceWithoutDuplicatingIt() {
        val pkg = requireNotNull(original.packageName)
        val info = ResolveInfo().apply {
            nonLocalizedLabel = "酷安市场"
            activityInfo = ActivityInfo().apply {
                packageName = pkg; name = "$pkg.Main"; enabled = true; exported = true
                applicationInfo = ApplicationInfo().apply { packageName = pkg; enabled = true }
            }
        }
        @Suppress("DEPRECATION")
        shadowOf(app.packageManager).addResolveInfoForIntent(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), info)
        NativeRouteStore.save(app, listOf(original))
        val controller = Robolectric.buildActivity(SearchPageSetupActivity::class.java, SearchPageSetupActivity.intent(app)).setup()
        try {
            val activity = controller.get()
            button(activity, "选择已安装应用").performClick()
            await { ShadowAlertDialog.getLatestAlertDialog()?.isShowing == true }
            val picker = requireNotNull(ShadowAlertDialog.getLatestAlertDialog())
            val list = views(requireNotNull(picker.window).decorView).filterIsInstance<ListView>().single()
            val index = (0 until list.count).single { list.getItemAtPosition(it).toString().contains(pkg) }
            list.performItemClick(list.adapter.getView(index, null, list), index, list.adapter.getItemId(index))
            assertEquals("酷安市场", field(activity, "搜索来源名称").text.toString())
            button(activity, "查看或手动编辑匹配条件").performClick()
            field(activity, "搜索页 Activity").setText(original.targetClass)
            field(activity, "搜索框提示文字").setText("搜酷安")
            button(activity, "保存搜索来源").performClick()
            await { ShadowAlertDialog.getLatestAlertDialog()?.isShowing == true }
            val choices = requireNotNull(ShadowAlertDialog.getLatestAlertDialog()).listView
            assertEquals("酷安", choices.adapter.getItem(0))
            assertEquals(listOf(original), NativeRouteStore.loadAll(app))
            choices.performItemClick(choices.adapter.getView(0, null, choices), 0, choices.adapter.getItemId(0))
            await { activity.isFinishing }
            assertEquals(listOf(original.copy(searchPageFill = SearchPageFillSpec(editorHint = "搜酷安"))),
                NativeRouteStore.loadAll(app))
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun trialValidationAndAccessibilitySettingsLeaveSavedRuleUntouchedUntilSave() {
        val web = NativeRouteStore.defaults().first()
        NativeRouteStore.save(app, listOf(web, original))
        val controller = Robolectric.buildActivity(SearchPageSetupActivity::class.java,
            SearchPageSetupActivity.intent(app, original.id)).setup()
        try {
            val activity = controller.get()
            ready(activity)
            button(activity, "查看或手动编辑匹配条件").performClick()
            field(activity, "搜索框控件 ID").setText("search_box")
            field(activity, "试运行关键词").setText("字".repeat(4097))
            button(activity, "试运行填词").performClick()
            assertTrue(views(activity.window.decorView).filterIsInstance<TextView>().any { it.text.toString().contains("查询过长") })
            field(activity, "试运行关键词").setText("天气")
            button(activity, "试运行填词").performClick()
            val prompt = requireNotNull(ShadowAlertDialog.getLatestAlertDialog())
            prompt.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
            assertNull(shadowOf(activity).nextStartedActivity)
            assertEquals(listOf(web, original), NativeRouteStore.loadAll(app))
            button(activity, "保存搜索来源").performClick()
            await { activity.isFinishing }
            assertEquals(listOf(web, original.copy(searchPageFill = SearchPageFillSpec(editorId = "search_box"))),
                NativeRouteStore.loadAll(app))
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun restoringAChangedTargetReloadsTheNewRuleInsteadOfApplyingPreviousSelectors() {
        NativeRouteStore.save(app, listOf(original))
        val open = SearchPageSetupActivity.intent(app, original.id)
        val first = Robolectric.buildActivity(SearchPageSetupActivity::class.java, open).setup()
        ready(first.get())
        field(first.get(), "搜索框控件 ID").setText("old_unsaved_id")
        val state = Bundle()
        first.pause().saveInstanceState(state).stop().destroy()
        val updated = original.copy(name = "豌豆荚", packageName = "com.wandoujia.phoenix2",
            targetClass = "com.pp.assistant.activity.PPSearchActivity", searchPageFill = SearchPageFillSpec(editorId = "search_field"))
        NativeRouteStore.save(app, listOf(updated))
        val restored = Robolectric.buildActivity(SearchPageSetupActivity::class.java, open)
            .create(state).start().restoreInstanceState(state).resume().visible()
        try {
            ready(restored.get())
            assertEquals("search_field", field(restored.get(), "搜索框控件 ID").text.toString())
            button(restored.get(), "移除自定义匹配条件").performClick()
            requireNotNull(ShadowAlertDialog.getLatestAlertDialog()).getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            await { restored.get().isFinishing }
            assertEquals(listOf(updated.copy(searchPageFill = null)), NativeRouteStore.loadAll(app))
        } finally { restored.pause().stop().destroy() }
    }
}
