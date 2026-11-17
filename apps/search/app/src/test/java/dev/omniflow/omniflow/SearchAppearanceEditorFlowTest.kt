package dev.omniflow.omniflow

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.ResolveInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.CheckBox
import android.widget.SeekBar
import android.widget.ImageView
import org.junit.Assert.*
import org.junit.Before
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
import org.robolectric.shadows.ShadowToast
import org.robolectric.util.ReflectionHelpers
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Real Activity editing, file selection, lifecycle restore, CAS and navigation. No latency claims. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "zh-rCN-w360dp-h800dp-mdpi", shadows = [BackupAtomicFileRenameShadow::class])
@LooperMode(LooperMode.Mode.PAUSED)
class SearchAppearanceEditorFlowTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val pkg = "org.example.appearance"
    private val key get() = "app:$pkg"

    @Before fun prepare() {
        background {
            File(app.filesDir, "search_icon_overrides_v1.json").delete()
            File(app.filesDir, "search_app_choices_v1.json").delete()
            File(app.filesDir, "search_button_icons_v1.json").delete()
            SearchIconOverrides.read(app)
            OmniUiPreferences.write(app, SearchUiPreferences())
            NativeRouteStore.save(app, NativeRouteStore.defaults())
        }
    }
    private fun <T> background(block: () -> T): T {
        val worker = Executors.newSingleThreadExecutor()
        return try { worker.submit<T> { block() }.get(10, TimeUnit.SECONDS) }
        finally { worker.shutdownNow() }
    }
    private fun views(view: View): List<View> = listOf(view) +
        if (view is ViewGroup) (0 until view.childCount).flatMap { views(view.getChildAt(it)) } else emptyList()
    private fun button(activity: Activity, text: String) = views(activity.window.decorView)
        .filterIsInstance<Button>().first { it.text.toString() == text }
    private fun field(activity: Activity, hint: String) = views(activity.window.decorView)
        .filterIsInstance<EditText>().first { it.hint?.toString() == hint }
    private fun ready(activity: SearchAppearanceEditorActivity) = await("editor loaded") {
        ReflectionHelpers.getField<Boolean>(activity, "loaded")
    }
    private fun await(label: String, condition: () -> Boolean) {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (System.nanoTime() < until) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(5)
        }
        fail("Timed out: $label")
    }
    private fun editor() = Robolectric.buildActivity(SearchAppearanceEditorActivity::class.java,
        SearchAppearanceEditorActivity.intent(app, key, "示例应用", pkg, "app:$pkg")).setup().also { ready(it.get()) }
    private fun png(color: Int): ByteArray {
        val image = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888)
        return try {
            image.eraseColor(color)
            ByteArrayOutputStream().also { assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }.toByteArray()
        } finally { image.recycle() }
    }
    private fun selectPhoto(activity: SearchAppearanceEditorActivity, color: Int) {
        val uri = Uri.parse("content://fixture.photos/image/" + color)
        shadowOf(app.contentResolver).registerInputStream(uri, ByteArrayInputStream(png(color)))
        button(activity, "选择图片").performClick()
        val request = shadowOf(activity).nextStartedActivityForResult
        ReflectionHelpers.callInstanceMethod<Unit>(activity, "onActivityResult",
            ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, request.requestCode),
            ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, Activity.RESULT_OK),
            ReflectionHelpers.ClassParameter.from(Intent::class.java, Intent().setData(uri)))
        await("new photo draft") { ReflectionHelpers.getField<String>(activity, "mode") == "image" }
    }
    private fun assetFile(value: String) = File(File(app.filesDir, "search_icon_assets_v1"),
        requireNotNull(SourceIconSpec.parse(value)?.resource) + ".png")
    private fun assertGlyph(image: ImageView, name: String?) {
        if (name == null) assertNull("default category must have no icon", image.drawable)
        else {
            assertTrue("expected built-in $name", image.drawable is OmniGlyph)
            assertEquals(name, ReflectionHelpers.getField<String>(image.drawable, "name"))
        }
    }
    private fun iconRow(activity: SearchIconSettingsActivity, label: String) = views(activity.window.decorView)
        .first { it.isClickable && it.contentDescription?.toString() == "$label，编辑图标" }
    private fun rowImage(row: View) = views(row).filterIsInstance<ImageView>().single()

    @Test fun cancellingTextDraftDoesNotChangeIconOrApplicationChoices() {
        background { SearchIconOverrides.update(app, key, null, "chat") }
        val controller = editor()
        try {
            val activity = controller.get()
            button(activity, "文字 / Emoji").performClick()
            field(activity, "文字、数字或完整 Emoji").setText("👩🏽‍💻")
            field(activity, "别名（原名称仍可搜索）").setText("工作")
            assertEquals("chat", background { SearchIconOverrides.read(app)[key] })
            assertTrue(background { SearchAppChoices.load(app).isEmpty() })
            button(activity, "取消").performClick()
            val confirmation = requireNotNull(ShadowAlertDialog.getLatestAlertDialog())
            assertTrue(confirmation.isShowing)
            assertEquals("放弃修改", confirmation.getButton(AlertDialog.BUTTON_POSITIVE).text.toString())
            assertTrue(confirmation.getButton(AlertDialog.BUTTON_POSITIVE).performClick())
            // AlertDialog dispatches its listener through ButtonHandler; PAUSED mode must deliver it.
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(activity.isFinishing)
            assertEquals("chat", background { SearchIconOverrides.read(app)[key] })
            assertTrue(background { SearchAppChoices.load(app).isEmpty() })
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun rotationRestoresDraftWithoutSavingThenCommitKeepsCompleteEmojiAndPreferences() {
        val controller = editor()
        try {
            var activity = controller.get()
            button(activity, "文字 / Emoji").performClick()
            field(activity, "文字、数字或完整 Emoji").setText("👨‍👩‍👧‍👦")
            field(activity, "别名（原名称仍可搜索）").setText("家人")
            views(activity.window.decorView).filterIsInstance<CheckBox>().first { it.text == "置顶应用" }.isChecked = true
            controller.recreate()
            activity = controller.get(); ready(activity)
            assertEquals("👨‍👩‍👧‍👦", field(activity, "文字、数字或完整 Emoji").text.toString())
            assertEquals("家人", field(activity, "别名（原名称仍可搜索）").text.toString())
            assertNull(background { SearchIconOverrides.read(app)[key] })
            assertTrue(background { SearchAppChoices.load(app).isEmpty() })
            assertTrue(button(activity, "保存").isEnabled)
            button(activity, "保存").performClick()
            await("saved editor finishes") { activity.isFinishing }
            val spec = SearchIconTextSpec.parse(requireNotNull(background { SearchIconOverrides.read(app)[key] }))
            assertEquals("👨‍👩‍👧‍👦", spec?.text)
            val choices = background { SearchAppChoices.load(app) }
            assertEquals("家人", choices[pkg]?.alias)
            assertEquals(true, choices[pkg]?.pinned)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun invalidColorsAndOverlongEmojiDisableSaveWithoutReplacingExistingIcon() {
        background { SearchIconOverrides.update(app, key, null, "chat") }
        val controller = editor()
        try {
            val activity = controller.get()
            button(activity, "文字 / Emoji").performClick()
            field(activity, "文字颜色 #AARRGGBB").setText("invalid")
            assertFalse(button(activity, "保存").isEnabled)
            field(activity, "文字颜色 #AARRGGBB").setText("#FFFFFFFF")
            field(activity, "文字、数字或完整 Emoji").setText("👨‍👩‍👧‍👦".repeat(20))
            assertFalse(button(activity, "保存").isEnabled)
            assertEquals("chat", background { SearchIconOverrides.read(app)[key] })
            field(activity, "文字、数字或完整 Emoji").setText("读书")
            assertTrue(button(activity, "保存").isEnabled)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun photoPickerCropRotationAndSaveCopyImageIntoPrivateAsset() {
        val image = Bitmap.createBitmap(400, 200, Bitmap.Config.ARGB_8888)
        image.eraseColor(0xff4488bb.toInt())
        val bytes = ByteArrayOutputStream().also { assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }.toByteArray()
        image.recycle()
        val uri = Uri.parse("content://fixture.photos/image")
        val stream = ByteArrayInputStream(bytes)
        shadowOf(app.contentResolver).registerInputStream(uri, stream)
        val controller = editor()
        try {
            var activity = controller.get()
            button(activity, "选择图片").performClick()
            val request = shadowOf(activity).nextStartedActivityForResult
            assertEquals(Intent.ACTION_OPEN_DOCUMENT, request.intent.action)
            assertEquals("image/*", request.intent.type)
            ReflectionHelpers.callInstanceMethod<Unit>(activity, "onActivityResult",
                ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, request.requestCode),
                ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, Activity.RESULT_OK),
                ReflectionHelpers.ClassParameter.from(Intent::class.java, Intent().setData(uri)))
            await("image draft decoded") { ReflectionHelpers.getField<String>(activity, "mode") == "image" }
            ReflectionHelpers.getField<SeekBar>(activity, "zoom").progress = 100
            ReflectionHelpers.getField<SeekBar>(activity, "horizontal").progress = 100
            assertNull(background { SearchIconOverrides.read(app)[key] })
            controller.recreate()
            activity = controller.get(); ready(activity)
            assertEquals("image", ReflectionHelpers.getField<String>(activity, "mode"))
            assertEquals(100, ReflectionHelpers.getField<SeekBar>(activity, "zoom").progress)
            button(activity, "保存").performClick()
            await("image saved") { activity.isFinishing }
            val value = requireNotNull(background { SearchIconOverrides.read(app)[key] })
            val hash = requireNotNull(SourceIconSpec.parse(value)?.resource)
            stream.close()
            // The provider is no longer needed after import. Private, hash-verified PNG is authoritative.
            shadowOf(app.contentResolver).registerInputStream(uri, ByteArrayInputStream(byteArrayOf()))
            assertTrue(background { SearchIconAssets.readPng(app, hash).isNotEmpty() })
            assertFalse(app.cacheDir.listFiles().orEmpty().any { it.name.startsWith("search-icon-draft-") })
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun concurrentIconChangeIsNotOverwrittenAndRestoreDefaultOnlyResetsIcon() {
        background { SearchIconOverrides.update(app, key, null, "chat") }
        val controller = editor()
        try {
            val activity = controller.get()
            button(activity, "恢复默认图标").performClick()
            background { SearchIconOverrides.update(app, key, "chat", "bookmark") }
            button(activity, "保存").performClick()
            await("conflict returned") { !ReflectionHelpers.getField<Boolean>(activity, "busy") }
            assertFalse(activity.isFinishing)
            assertEquals("bookmark", background { SearchIconOverrides.read(app)[key] })
            assertTrue(background { SearchAppChoices.load(app).isEmpty() })
        } finally { controller.pause().stop().destroy() }
        val reset = editor()
        try {
            button(reset.get(), "恢复默认图标").performClick()
            button(reset.get(), "保存").performClick()
            await("default restored") { reset.get().isFinishing }
            assertNull(background { SearchIconOverrides.read(app)[key] })
        } finally { reset.pause().stop().destroy() }
    }

    // Legacy Canvas only records drawBitmap descriptions; content-addressed image tests need real rasterization.
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun successfulRepeatedPhotoChangesRemoveOldAssetsAndKeepCurrentCopy() {
        val oldValues = mutableListOf<String>()
        for (color in listOf(0xffaa1133.toInt(), 0xff22bb44.toInt(), 0xff3355cc.toInt())) {
            val controller = editor()
            try {
                val activity = controller.get()
                selectPhoto(activity, color)
                button(activity, "保存").performClick()
                await("photo saved and cleanup completed") { activity.isFinishing }
                val value = requireNotNull(background { SearchIconOverrides.read(app)[key] })
                assertFalse("new content must produce a new immutable asset", value in oldValues)
                assertTrue(assetFile(value).isFile)
                val savedPng = background { SearchIconAssets.readPng(app, requireNotNull(SourceIconSpec.parse(value)?.resource)) }
                assertTrue(savedPng.isNotEmpty())
                val savedBitmap = requireNotNull(BitmapFactory.decodeByteArray(savedPng, 0, savedPng.size))
                try { assertEquals("stored pixels must preserve the selected image", color, savedBitmap.getPixel(128, 128)) }
                finally { savedBitmap.recycle() }
                oldValues.forEach { previous -> assertFalse("unused prior image retained: $previous", assetFile(previous).exists()) }
                oldValues += value
            } finally { controller.pause().stop().destroy() }
        }
        assertEquals(3, oldValues.size)
    }

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun manualCleanupChecksAllAuthoritiesAndRemovesOnlyUnreferencedImages() {
        val values = background {
            val generated = listOf(0xffaa0033.toInt(), 0xff00bb44.toInt(), 0xff3355cc.toInt(), 0xff775511.toInt())
                .map { SearchIconAssets.commit(app, SearchIconAssets.prepare(png(it))) }
            SearchIconOverrides.update(app, key, null, generated[0])
            val ruleId = NativeRouteStore.loadAll(app).first().id
            OmniUiPreferences.update(app) { it.copy(sourceIcons = it.sourceIcons + (ruleId to generated[1])) }
            SearchButtonIconStore.update(app, "button:clear", null, generated[2])
            generated
        }
        val controller = Robolectric.buildActivity(SearchIconSettingsActivity::class.java).setup()
        try {
            val activity = controller.get()
            button(activity, "清理未使用图片").performClick()
            await("manual cleanup completed") { views(activity.window.decorView).filterIsInstance<android.widget.TextView>()
                .any { it.text.toString().contains("已清理 1 张未使用图片") } }
            values.take(3).forEach { assertTrue("referenced asset removed", assetFile(it).isFile) }
            assertFalse(assetFile(values.last()).exists())
            assertEquals(values[0], background { SearchIconOverrides.read(app)[key] })
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun cleanupFailureDoesNotRollbackOrMisreportASuccessfulSave() {
        val controller = editor()
        try {
            val activity = controller.get()
            button(activity, "文字 / Emoji").performClick()
            field(activity, "文字、数字或完整 Emoji").setText("存")
            // An unrelated corrupt authority makes cleanup fail closed before deleting any asset.
            background { File(app.filesDir, "search_button_icons_v1.json").writeText("broken fixture") }
            button(activity, "保存").performClick()
            await("successful save despite cleanup failure") { activity.isFinishing }
            assertEquals(Activity.RESULT_OK, shadowOf(activity).resultCode)
            assertEquals("存", SearchIconTextSpec.parse(requireNotNull(background { SearchIconOverrides.read(app)[key] }))?.text)
            assertTrue(ShadowToast.getTextOfLatestToast().toString().startsWith("已保存；图片清理暂未完成"))
            assertEquals("broken fixture", File(app.filesDir, "search_button_icons_v1.json").readText())
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun controlAndCategoryDefaultsMatchListEditorPreviewAndRestoredStorage() {
        val defaults = linkedMapOf<String, String?>("button:clear" to "close", "button:menu" to "more",
            "button:manage" to "settings", "button:ai" to "sparkle") + SearchButtonIconPolicy.categories.keys.associateWith { null }
        background { NativeRouteStore.save(app, NativeRouteStore.defaults().take(1)) }
        val manager = Robolectric.buildActivity(SearchIconSettingsActivity::class.java).setup()
        try {
            await("icon management directory") { ReflectionHelpers.getField<Any?>(manager.get(), "snapshot") != null }
            defaults.forEach { (target, expectedGlyph) ->
                assertGlyph(rowImage(iconRow(manager.get(), SearchButtonIconPolicy.targets.getValue(target))), expectedGlyph)
            }
            manager.pause()
            background { defaults.keys.forEach { SearchButtonIconStore.update(app, it, null, "chat") } }
            manager.resume()
            await("custom button icons loaded") {
                val image = rowImage(iconRow(manager.get(), SearchButtonIconPolicy.targets.getValue("button:clear")))
                image.drawable is OmniGlyph && ReflectionHelpers.getField<String>(image.drawable, "name") == "chat"
            }
            defaults.forEach { (target, expectedGlyph) ->
                assertTrue(iconRow(manager.get(), SearchButtonIconPolicy.targets.getValue(target)).performClick())
                val editIntent = requireNotNull(shadowOf(manager.get()).nextStartedActivity)
                assertEquals(expectedGlyph, editIntent.getStringExtra("fallback_icon"))
                val editor = Robolectric.buildActivity(SearchAppearanceEditorActivity::class.java, editIntent).setup()
                try {
                    val activity = editor.get(); ready(activity)
                    val image = ReflectionHelpers.getField<ImageView>(activity, "iconPreview")
                    assertGlyph(image, "chat")
                    button(activity, "恢复默认图标").performClick()
                    assertGlyph(image, expectedGlyph)
                    assertEquals("chat", background { SearchButtonIconStore.read(app)[target] })
                    button(activity, "保存").performClick()
                    await("default control icon saved") { activity.isFinishing }
                    assertNull(background { SearchButtonIconStore.read(app)[target] })
                } finally { editor.pause().stop().destroy() }
            }
            manager.pause().resume()
            await("restored icon directory") {
                val image = rowImage(iconRow(manager.get(), SearchButtonIconPolicy.targets.getValue("button:clear")))
                image.drawable is OmniGlyph && ReflectionHelpers.getField<String>(image.drawable, "name") == "close"
            }
            defaults.forEach { (target, expectedGlyph) ->
                assertGlyph(rowImage(iconRow(manager.get(), SearchButtonIconPolicy.targets.getValue(target))), expectedGlyph)
            }
        } finally { manager.pause().stop().destroy() }
    }

    @Test fun builtInRuleDefaultMatchesManagementNavigationAndRestorePreview() {
        background {
            val rule = NativeRouteStore.defaults().first().copy(id = "google", name = "Google", packageName = null, iconKey = "globe")
            NativeRouteStore.save(app, listOf(rule))
            OmniUiPreferences.update(app) { it.copy(sourceIcons = mapOf(rule.id to "chat")) }
        }
        val manager = Robolectric.buildActivity(SearchIconSettingsActivity::class.java).setup()
        try {
            await("rule icon directory") { ReflectionHelpers.getField<Any?>(manager.get(), "snapshot") != null }
            assertTrue(iconRow(manager.get(), "Google").performClick())
            val editIntent = requireNotNull(shadowOf(manager.get()).nextStartedActivity)
            assertEquals("google", editIntent.getStringExtra("fallback_icon"))
            val editor = Robolectric.buildActivity(SearchAppearanceEditorActivity::class.java, editIntent).setup()
            try {
                val activity = editor.get(); ready(activity)
                button(activity, "恢复默认图标").performClick()
                assertGlyph(ReflectionHelpers.getField(activity, "iconPreview"), "google")
                button(activity, "保存").performClick()
                await("rule default restored") { activity.isFinishing }
                assertNull(background { OmniUiPreferences.read(app).sourceIcons["google"] })
            } finally { editor.pause().stop().destroy() }
            manager.pause().resume()
            await("rule default repainted") {
                val image = rowImage(iconRow(manager.get(), "Google"))
                image.drawable is OmniGlyph && ReflectionHelpers.getField<String>(image.drawable, "name") == "google"
            }
        } finally { manager.pause().stop().destroy() }
    }

    @Test fun settingsListsVisibleAppsWithoutPriorCustomizationAndKeepsHiddenAppsRecoverable() {
        val info = ResolveInfo().apply {
            nonLocalizedLabel = "新安装应用"
            activityInfo = ActivityInfo().apply {
                name = "$pkg.Main"; packageName = pkg; enabled = true; exported = true
                applicationInfo = ApplicationInfo().apply { packageName = pkg; enabled = true }
            }
        }
        @Suppress("DEPRECATION")
        shadowOf(app.packageManager).addResolveInfoForIntent(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), info)
        val controller = Robolectric.buildActivity(SearchPersonalActivity::class.java,
            Intent(app, SearchPersonalActivity::class.java).putExtra("page","apps")).setup()
        try {
            val activity=controller.get()
            await("all visible app directory") { views(activity.window.decorView).filterIsInstance<android.widget.TextView>().any { it.text.toString()=="新安装应用" } }
            button(activity,"编辑别名、隐藏与图标").performClick()
            assertEquals(SearchAppearanceEditorActivity::class.java.name, shadowOf(activity).nextStartedActivity.component?.className)
            controller.pause()
            background { SearchAppChoices.update(app,null,SearchPersonalPolicy.AppChoice(pkg,"新安装应用",hidden=true)) }
            controller.resume()
            await("hidden app remains manageable") { views(activity.window.decorView).filterIsInstance<android.widget.TextView>().any { it.text.toString().contains("应用已隐藏") } }
            assertTrue(button(activity,"编辑别名、隐藏与图标").isEnabled)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun changedSourceRuleCannotReceiveAStaleIconDraftEvenAfterRotation() {
        val rule = background { NativeRouteStore.loadAll(app).first() }
        val controller = Robolectric.buildActivity(SearchAppearanceEditorActivity::class.java,
            SearchAppearanceEditorActivity.intent(app, SearchProductPolicy.routeKey(rule.id), rule.name,
                rule.packageName, SearchIconTarget.fallback(rule))).setup()
        try {
            var activity = controller.get(); ready(activity)
            button(activity, "文字 / Emoji").performClick()
            field(activity, "文字、数字或完整 Emoji").setText("原")
            background {
                NativeRouteStore.update(app) { rows -> rows.map { if (it.id == rule.id) it.copy(name = "另一页面更新") else it } }
            }
            controller.recreate()
            activity = controller.get(); ready(activity)
            button(activity, "保存").performClick()
            await("changed rule rejected") { !ReflectionHelpers.getField<Boolean>(activity, "busy") }
            assertFalse(activity.isFinishing)
            assertNull(background { OmniUiPreferences.read(app).sourceIcons[rule.id] })
            assertEquals("另一页面更新", background { NativeRouteStore.loadAll(app).first { it.id == rule.id }.name })
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun everyPublicDataRouteUsesUnifiedBackupAndLegacyRestoreDoesNotReplayNavigation() {
        SearchSettingsNavigation.product(app, "data")
        assertEquals(SearchBackupActivity::class.java.name, shadowOf(app).nextStartedActivity.component?.className)
        val legacy = Intent(app, SearchProductActivity::class.java).putExtra("page","data")
        val first = Robolectric.buildActivity(SearchProductActivity::class.java,legacy).create().start().resume()
        val saved=Bundle()
        try {
            assertTrue(first.get().isFinishing)
            assertEquals(SearchBackupActivity::class.java.name,shadowOf(first.get()).nextStartedActivity.component?.className)
            first.saveInstanceState(saved)
            assertEquals("data",saved.getString("page"))
        } finally { first.pause().stop().destroy() }
        val restored=Robolectric.buildActivity(SearchProductActivity::class.java,legacy).create(saved).start().resume()
        try {
            assertTrue(restored.get().isFinishing)
            assertNull(shadowOf(restored.get()).nextStartedActivity)
        } finally { restored.pause().stop().destroy() }
    }
}

