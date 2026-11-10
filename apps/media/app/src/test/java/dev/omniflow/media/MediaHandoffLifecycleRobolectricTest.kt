package dev.omniflow.media

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ScrollView
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class MediaHandoffLifecycleRobolectricTest {
    private fun intent() = Intent(Intent.ACTION_SEND).setType("text/plain")
        .putExtra(Intent.EXTRA_TEXT, "https://fixture.invalid/audio.mp3")
    private fun field(target: Any, name: String): Any? = target.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(target)
    private fun request(activity: MediaHandoffActivity) = field(activity, "request") as MediaHandoffContract.Request
    private fun clickDownload(activity: MediaHandoffActivity) = descendants(activity.window.decorView).filterIsInstance<Button>()
        .single { it.text.toString() == "接受并下载（持久保存）" }.performClick()

    @Test fun notificationGateAndGeneratedRequestSurviveConfigurationRecreationWithoutNewDispatch() {
        val controller = Robolectric.buildActivity(MediaHandoffActivity::class.java, intent()).setup()
        try {
            val old = controller.get()
            assertTrue(descendants(old.window.decorView).any { it is ScrollView })
            clickDownload(old)
            val operation = checkNotNull(field(old, "operation"))
            assertEquals(true, field(operation, "notificationPending"))
            assertEquals(false, field(operation, "submitted"))
            val id = request(old).requestId
            controller.recreate()
            val restored = controller.get()
            assertSame(operation, field(restored, "operation"))
            assertEquals(id, request(restored).requestId)
            assertEquals(MediaHandoffContract.Operation.DOWNLOAD, request(restored).operation)
            assertEquals(false, field(operation, "recreatedPreparation"))
            assertTrue(descendants(restored.window.decorView).filterIsInstance<Button>().all { !it.isEnabled })
            // A completion arriving through the original Activity must reach the
            // new visible instance, without a second confirmation or enqueue.
            val receipt = MediaHandoffContract.Receipt(id, "accepted", "a".repeat(64))
            old.javaClass.getDeclaredMethod("finishWith", MediaHandoffContract.Receipt::class.java)
                .apply { isAccessible = true }.invoke(old, receipt)
            assertEquals(Activity.RESULT_OK, shadowOf(restored).resultCode)
            assertTrue(restored.isFinishing)
            assertEquals(id, JSONObject(shadowOf(restored).resultIntent.getStringExtra(MediaHandoffContract.EXTRA_RECEIPT)!!).getString("requestId"))
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun processRecreationKeepsOriginalIdAndRequiresExplicitReconciliation() {
        val first = Robolectric.buildActivity(MediaHandoffActivity::class.java, intent()).setup()
        val saved = Bundle()
        val id: String
        try {
            clickDownload(first.get())
            id = request(first.get()).requestId
            first.saveInstanceState(saved)
        } finally { first.pause().stop().destroy() }
        val second = Robolectric.buildActivity(MediaHandoffActivity::class.java, intent()).create(saved)
        try {
            val restored = second.get()
            assertEquals(id, request(restored).requestId)
            assertEquals(true, field(restored, "recoveredUnknown"))
            assertEquals(false, field(checkNotNull(field(restored, "operation")), "submitted"))
            assertTrue(descendants(restored.window.decorView).filterIsInstance<Button>().any { it.text.toString() == "使用原请求核对" && it.isEnabled })
            restored.javaClass.getDeclaredMethod("handleBackNavigation").apply { isAccessible = true }.invoke(restored)
            val receipt = JSONObject(shadowOf(restored).resultIntent.getStringExtra(MediaHandoffContract.EXTRA_RECEIPT)!!)
            assertEquals(MediaHandoffContract.Reason.RESULT_UNKNOWN, receipt.getString("reason"))
        } finally { second.destroy() }
    }
    private fun descendants(view: View): List<View> = listOf(view) + if (view is ViewGroup)
        (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else emptyList()
}
