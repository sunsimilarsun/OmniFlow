package dev.omniflow.media

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import java.util.UUID

/** Receiver lifecycle tests only; no substituted downloader and no Android service claim. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class MediaHandoffActivityRobolectricTest {
    @Test fun confirmedRequestSurvivesRecreationWithoutFalseCancellationOrNewIdentity() {
        val incoming = Intent(Intent.ACTION_VIEW, Uri.parse("https://fixture.invalid/video.mp4?token=fixture"))
        val original = Robolectric.buildActivity(MediaHandoffActivity::class.java, incoming).create().start().resume()
        val gate = CountDownLatch(1)
        val blocked = CountDownLatch(1)
        val executor = receiptExecutor()
        // Hold the real receipt queue until the old Activity has been destroyed. This avoids
        // preparing a download and makes the before-dispatch recreation race deterministic.
        executor.execute { blocked.countDown(); gate.await(5, TimeUnit.SECONDS) }
        assertTrue(blocked.await(5, TimeUnit.SECONDS))
        val state = Bundle()
        var replacement: org.robolectric.android.controller.ActivityController<MediaHandoffActivity>? = null
        try {
            buttons(original.get()).single { it.text == "接受并下载（持久保存）" }.performClick()
            original.saveInstanceState(state).pause().stop().destroy()
            val requestId = checkNotNull(state.getString("media.handoff.request_id"))
            replacement = Robolectric.buildActivity(MediaHandoffActivity::class.java, incoming)
                .create(state).start().resume()
            val restored = replacement.get()
            val restoredState = Bundle()
            replacement.saveInstanceState(restoredState)
            assertEquals(requestId, restoredState.getString("media.handoff.request_id"))
            assertEquals("download", restoredState.getString("media.handoff.operation"))
            assertEquals(listOf("检查原请求结果", "关闭"), buttons(restored).map { it.text.toString() })
            restored.onBackPressed()
            val result = JSONObject(shadowOf(restored).resultIntent.getStringExtra(MediaHandoffContract.EXTRA_REQUEST)!!)
            assertEquals(Activity.RESULT_CANCELED, shadowOf(restored).resultCode)
            assertEquals(requestId, result.getString("requestId"))
            assertEquals(MediaHandoffContract.Reason.RESULT_UNKNOWN, result.getString("reason"))
            replacement.pause().stop().destroy()
            replacement = null
            gate.countDown()
            drainReceiverWork()
            assertNull(shadowOf(original.get()).nextStartedActivity)

            // The destroyed receiver's late begin callback releases only its own reservation.
            // A later original request can reconcile; it is not stuck as REQUEST_IN_PROGRESS.
            val request = MediaHandoffContract.Request(requestId, MediaHandoffContract.Operation.DOWNLOAD, incoming.dataString)
            val claim = executor.submit<MediaRequestLedger.Claim> {
                MediaReceiptStore.get(original.get().applicationContext).begin("unattributed", request)
            }.get(5, TimeUnit.SECONDS)
            assertTrue(claim is MediaRequestLedger.Claim.New)
            executor.submit {
                MediaReceiptStore.get(original.get().applicationContext)
                    .abandon("unattributed", requestId, claim as MediaRequestLedger.Claim.New)
            }.get(5, TimeUnit.SECONDS)
        } finally {
            gate.countDown()
            replacement?.pause()?.stop()?.destroy()
            drainReceiverWork()
        }
    }

    @Test fun unconfirmedRequestCanStillBeCancelledAfterRecreation() {
        val incoming = Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_TEXT, "https://fixture.invalid/audio.mp3")
            .setType("text/plain")
        val original = Robolectric.buildActivity(MediaHandoffActivity::class.java, incoming).create().start().resume()
        val state = Bundle()
        original.saveInstanceState(state).pause().stop().destroy()
        val restored = Robolectric.buildActivity(MediaHandoffActivity::class.java, incoming).create(state).start().resume()
        try {
            assertTrue(buttons(restored.get()).any { it.text == "取消" })
            restored.get().onBackPressed()
            val receipt = JSONObject(shadowOf(restored.get()).resultIntent.getStringExtra(MediaHandoffContract.EXTRA_REQUEST)!!)
            assertEquals(state.getString("media.handoff.request_id"), receipt.getString("requestId"))
            assertEquals(MediaHandoffContract.Reason.USER_CANCELLED, receipt.getString("reason"))
            assertNull(shadowOf(restored.get()).nextStartedActivity)
        } finally {
            restored.pause().stop().destroy()
        }
    }

    @Test fun playIsNeitherLaunchedNorAcceptedUntilTheReceiverResumes() {
        val request = MediaHandoffContract.Request(UUID.randomUUID().toString(), MediaHandoffContract.Operation.PLAY,
            "https://fixture.invalid/resume.mp4")
        val incoming = Intent(MediaHandoffContract.ACTION).putExtra(MediaHandoffContract.EXTRA_REQUEST, request.toJson())
        val controller = Robolectric.buildActivity(MediaHandoffActivity::class.java, incoming).create().start().resume()
        val gate = blockReceiptQueue()
        try {
            buttons(controller.get()).single { it.text == "接受并播放（临时缓存）" }.performClick()
            controller.pause()
            gate.countDown()
            drainReceiverWork()
            assertNull(shadowOf(controller.get()).nextStartedActivity)
            assertNull(shadowOf(controller.get()).resultIntent)
            assertFalse(controller.get().isFinishing)
            assertEquals(MediaRequestLedger.Claim.Busy, receiptExecutor().submit<MediaRequestLedger.Claim> {
                MediaReceiptStore.get(controller.get().applicationContext).begin("unattributed", request)
            }.get(5, TimeUnit.SECONDS))
            controller.resume()
            drainReceiverWork()
            assertEquals("dev.omniflow.omniflow.MediaPlayerActivity",
                shadowOf(controller.get()).nextStartedActivity.component!!.className)
            val receipt = JSONObject(shadowOf(controller.get()).resultIntent.getStringExtra(MediaHandoffContract.EXTRA_REQUEST)!!)
            assertEquals(request.requestId, receipt.getString("requestId"))
            assertEquals("accepted", receipt.getString("status"))
        } finally {
            gate.countDown()
            controller.pause().stop().destroy()
            drainReceiverWork()
        }
    }

    @Test fun destroyingAPausedUnlaunchedPlayReleasesOnlyItsPendingReservation() {
        val request = MediaHandoffContract.Request(UUID.randomUUID().toString(), MediaHandoffContract.Operation.PLAY,
            "https://fixture.invalid/leave.mp4")
        val incoming = Intent(MediaHandoffContract.ACTION).putExtra(MediaHandoffContract.EXTRA_REQUEST, request.toJson())
        val controller = Robolectric.buildActivity(MediaHandoffActivity::class.java, incoming).create().start().resume()
        val gate = blockReceiptQueue()
        try {
            buttons(controller.get()).single { it.text == "接受并播放（临时缓存）" }.performClick()
            controller.pause()
            gate.countDown()
            drainReceiverWork()
            assertNull(shadowOf(controller.get()).nextStartedActivity)
            assertNull(shadowOf(controller.get()).resultIntent)
            controller.stop().destroy()
            drainReceiverWork()
            val executor = receiptExecutor()
            val claim = executor.submit<MediaRequestLedger.Claim> {
                MediaReceiptStore.get(controller.get().applicationContext).begin("unattributed", request)
            }.get(5, TimeUnit.SECONDS)
            assertTrue(claim is MediaRequestLedger.Claim.New)
            executor.submit {
                MediaReceiptStore.get(controller.get().applicationContext)
                    .abandon("unattributed", request.requestId, claim as MediaRequestLedger.Claim.New)
            }.get(5, TimeUnit.SECONDS)
            assertNull(shadowOf(controller.get()).nextStartedActivity)
        } finally {
            gate.countDown()
            if (!controller.get().isDestroyed) controller.stop().destroy()
            drainReceiverWork()
        }
    }

    private fun buttons(activity: Activity): List<Button> {
        fun descend(view: View): List<Button> = when (view) {
            is Button -> listOf(view)
            is ViewGroup -> (0 until view.childCount).flatMap { descend(view.getChildAt(it)) }
            else -> emptyList()
        }
        return descend(activity.findViewById(android.R.id.content))
    }

    private fun receiptExecutor(): ExecutorService = MediaHandoffActivity::class.java
        .getDeclaredField("io").apply { isAccessible = true }.get(null) as ExecutorService

    private fun blockReceiptQueue(): CountDownLatch {
        val gate = CountDownLatch(1)
        val started = CountDownLatch(1)
        receiptExecutor().execute { started.countDown(); gate.await(5, TimeUnit.SECONDS) }
        assertTrue(started.await(5, TimeUnit.SECONDS))
        return gate
    }

    private fun drainReceiverWork() {
        repeat(3) {
            receiptExecutor().submit {}.get(5, TimeUnit.SECONDS)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
