package dev.omniflow.omniflow

import android.content.Context
import android.app.Activity
import android.content.Intent
import android.os.Looper
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Exercises the actual Activity lifecycle, without loading fixture DEX code. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class ZipProbeInstallActivityTest {
    @Test fun resultFinishingAfterRecreationAppearsOnTheNewActivity() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("omniflow_zip_probe_ui_v1", Context.MODE_PRIVATE)
            .edit().clear().commit()
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val completed = CountDownLatch(1)
        val controller = Robolectric.buildActivity(ZipProbeInstallActivity::class.java).setup()
        try {
            val before = controller.get()
            ZipProbeInstallActivity::class.java.getDeclaredField("eligible").apply {
                isAccessible = true
                setBoolean(before, true)
            }
            val action: () -> ZipProbeRuntime.Result = {
                started.countDown()
                check(release.await(5, TimeUnit.SECONDS))
                completed.countDown()
                ZipProbeRuntime.Result("TEST_FINISHED", "旋转后仍应显示的结果")
            }
            ZipProbeInstallActivity::class.java
                .getDeclaredMethod("work", String::class.java, kotlin.jvm.functions.Function0::class.java)
                .apply { isAccessible = true }
                .invoke(before, "INSTALL", action)
            assertTrue(started.await(5, TimeUnit.SECONDS))
            controller.recreate()
            assertNotSame(before, controller.get())
            release.countDown()
            assertTrue(completed.await(5, TimeUnit.SECONDS))
            // Wait for the actual terminal receipt, then deliver main-loop notifications.
            val preferences = context.getSharedPreferences("omniflow_zip_probe_ui_v1", Context.MODE_PRIVATE)
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (preferences.getString("result_code", "") != "TEST_FINISHED" && System.nanoTime() < deadline) {
                Thread.yield()
            }
            val shown = ZipProbeInstallActivity::class.java.getDeclaredField("status").apply {
                isAccessible = true
            }.get(controller.get()) as TextView
            val uiDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            do {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.yield()
            } while (!shown.text.contains("TEST_FINISHED") && System.nanoTime() < uiDeadline)
            assertTrue("New Activity lost completed result: ${shown.text}",
                shown.text.contains("TEST_FINISHED"))
        } finally {
            release.countDown()
            controller.pause().stop().destroy()
        }
    }

    @Test fun finishingAndReopeningInstallerObservesTheSameRunningOperation() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val first = Robolectric.buildActivity(ZipProbeInstallActivity::class.java).setup()
        var firstDestroyed = false
        var reopened: org.robolectric.android.controller.ActivityController<ZipProbeInstallActivity>? = null
        try {
            assertTrue(ZipProbeOperation.start(context, "INSTALL") {
                started.countDown()
                check(release.await(5, TimeUnit.SECONDS))
                ZipProbeRuntime.Result("REOPEN_FINISHED", "重新打开也可查看结果")
            })
            assertTrue(started.await(5, TimeUnit.SECONDS))
            first.pause().stop().destroy()
            firstDestroyed = true
            reopened = Robolectric.buildActivity(ZipProbeInstallActivity::class.java).setup()
            assertTrue(ZipProbeOperation.state(context)["busy"] == true)
            assertFalse(ZipProbeOperation.start(context, "VERIFY") {
                ZipProbeRuntime.Result("DUPLICATE", "不应执行")
            })
            release.countDown()
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (ZipProbeOperation.state(context)["busy"] == true && System.nanoTime() < deadline) Thread.yield()
            shadowOf(Looper.getMainLooper()).idle()
            val shown = ZipProbeInstallActivity::class.java.getDeclaredField("status").apply {
                isAccessible = true
            }.get(reopened.get()) as TextView
            assertTrue(shown.text.contains("REOPEN_FINISHED"))
        } finally {
            release.countDown()
            if (!firstDestroyed) first.pause().stop().destroy()
            reopened?.pause()?.stop()?.destroy()
        }
    }

    @Test fun pickerCancellationAndMissingUriProduceVisibleDurableResults() {
        val controller = Robolectric.buildActivity(ZipProbeInstallActivity::class.java).setup()
        try {
            val activity = controller.get()
            val callback = ZipProbeInstallActivity::class.java.getDeclaredMethod("onActivityResult",
                Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Intent::class.java)
                .apply { isAccessible = true }
            callback.invoke(activity, 6159, Activity.RESULT_CANCELED, null)
            assertEquals("PICK_CANCELLED", ZipProbeOperation.state(activity)["code"])
            callback.invoke(activity, 6159, Activity.RESULT_OK, Intent())
            assertEquals("PICKER_NO_CONTENT_URI", ZipProbeOperation.state(activity)["code"])
            val shown = ZipProbeInstallActivity::class.java.getDeclaredField("status").apply {
                isAccessible = true
            }.get(activity) as TextView
            assertTrue(shown.text.contains("PICKER_NO_CONTENT_URI"))
            assertEquals("PICKER_NO_CONTENT_URI", activity
                .getSharedPreferences("omniflow_zip_probe_ui_v1", Context.MODE_PRIVATE)
                .getString("result_code", null))
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
