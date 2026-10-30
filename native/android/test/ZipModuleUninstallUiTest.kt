package dev.omniflow.omniflow

import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.After
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlertDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class ZipModuleUninstallUiTest {
    @After fun resetDeclaration() { ModuleBuildProfile.invalidate() }

    private fun buttons(view: View): List<Button> = when (view) {
        is Button -> listOf(view)
        is ViewGroup -> (0 until view.childCount).flatMap { buttons(view.getChildAt(it)) }
        else -> emptyList()
    }

    @Test fun cancellationKeepsRegistrationAndDoesNotStartBackgroundRemoval() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        ModuleProfileAssets.configure(context, coreOnly = true)
        val identity = "1-${"d".repeat(64)}.jar"
        context.getSharedPreferences("omniflow_zip_probe_v1_notes", Context.MODE_PRIVATE)
            .edit().putString("active", identity).commit()
        val controller = Robolectric.buildActivity(ZipProbeInstallActivity::class.java,
            Intent().putExtra("moduleId", "notes")).setup()
        try {
            val remove = buttons(controller.get().window.decorView).single { it.text == "卸载此模块 ZIP" }
            assertTrue(remove.isEnabled)
            remove.performClick()
            assertEquals(identity, ZipProbeRuntime.registrationIdentity(context, "notes"))
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            assertNotNull(dialog)
            dialog.getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
            assertEquals(identity, ZipProbeRuntime.registrationIdentity(context, "notes"))
            assertEquals(false, ZipProbeOperation.state(context)["busy"])
        } finally { controller.pause().stop().destroy() }
    }
}
