package dev.omniflow.media

import android.content.Context
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInfo
import android.content.pm.Signature
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import androidx.media3.common.Player
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class MediaTrialPlayerTest {
    private val app: Context get() = RuntimeEnvironment.getApplication()
    private val engines = mutableListOf<FakeEngine>()
    private val factory = MediaTrialPlayerOwner.EngineFactory { _, candidate, events ->
        FakeEngine(candidate, events).also(engines::add)
    }
    private class FakeEngine(val candidate: MediaTrialPlaybackContract.Candidate, val events: MediaTrialPlayerOwner.Events) : MediaTrialPlayerOwner.Engine {
        override val player: Player? = null
        override val position = 456L
        var prepared = false
        var closed = false
        var startPosition = -1L
        override fun prepare(position: Long) { prepared = true; startPosition = position }
        override fun close() { closed = true }
    }
    private fun request(count: Int = 2) = MediaTrialPlaybackContract.prepare("https://page.example/watch", (1..count).map {
        MediaTrialPlaybackContract.Candidate("https://cdn.example/$it.mp4", "视频 $it", requestContext =
            MediaTrialPlaybackContract.RequestContext("https://cdn.example/", mapOf("Cookie" to "sid=synthetic$it",
                "Referer" to "https://page.example/watch?id=private")))
    })
    private fun drain() = shadowOf(Looper.getMainLooper()).idle()
    @After fun cleanup() { MediaTrialPlayerActivity.engineFactory = null; MediaTrialSessionStore.clearForTests() }

    @Test fun directPrepareAndErrorCallbacksTryEachExplicitCandidateOnce() {
        val owner = MediaTrialPlayerOwner(app, request(3), {}, factory)
        try {
            owner.begin()
            assertTrue(engines.single().prepared)
            for (i in 0..2) {
                assertEquals("sid=synthetic${i + 1}", engines[i].candidate.requestContext!!.headers["Cookie"])
                engines[i].events.failed("http_error"); drain()
                assertTrue(engines[i].closed)
            }
            assertEquals(3, engines.size)
            assertEquals(MediaTrialPlaybackState.Phase.FAILED, owner.state.phase)
            assertTrue(owner.message().contains("返回网页"))
        } finally { owner.close() }
    }
    @Test fun watchdogBoundsInitialBufferingAndIgnoresOldCallbacks() {
        val owner = MediaTrialPlayerOwner(app, request(), {}, factory)
        try {
            owner.begin()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(12))
            assertEquals(2, engines.size)
            engines[0].events.playing(); engines[0].events.failed("http_error")
            assertEquals(1, owner.state.index)
            assertFalse(owner.state.started)
            engines[1].events.playing()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(20))
            assertEquals(MediaTrialPlaybackState.Phase.PLAYING, owner.state.phase)
            assertEquals(2, engines.size)
        } finally { owner.close() }
    }
    @Test fun successfulPlaybackNeverSilentlySwitchesAfterNetworkError() {
        val owner = MediaTrialPlayerOwner(app, request(), {}, factory)
        try {
            owner.begin(); engines[0].events.playing(); engines[0].events.failed("network_error"); drain()
            assertEquals(1, engines.size)
            assertTrue(owner.message().contains("不自动切换"))
        } finally { owner.close() }
    }
    @Test fun pauseAndCloseCancelTimeoutsAndPendingFallback() {
        val owner = MediaTrialPlayerOwner(app, request(), {}, factory)
        owner.begin(); engines[0].events.failed("http_error")
        owner.pause()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(30))
        assertEquals(1, engines.size)
        owner.close(); engines[0].events.playing(); engines[0].events.failed("http_error"); drain()
        assertEquals(MediaTrialPlaybackState.Phase.CLOSED, owner.state.phase)
        assertEquals(1, engines.size)
    }
    @Test fun explicitResumeKeepsSuccessAndPositionAndDoesNotRetryAnotherVideo() {
        val owner = MediaTrialPlayerOwner(app, request(), {}, factory)
        try {
            owner.begin(); engines[0].events.playing(); engines[0].events.pausedByUser()
            assertTrue(engines[0].closed)
            owner.resume()
            assertEquals(456L, engines[1].startPosition)
            engines[1].events.failed("network_error"); drain()
            assertEquals(2, engines.size)
            assertEquals(0, owner.state.index)
        } finally { owner.close() }
    }
    @Test fun emptyResourceFallsBackButCompletedPlaybackDoesNot() {
        val owner = MediaTrialPlayerOwner(app, request(3), {}, factory)
        try {
            owner.begin(); engines[0].events.ended(); drain()
            engines[1].events.playing(); engines[1].events.ended(); drain()
            assertEquals(2, engines.size)
            assertEquals(MediaTrialPlaybackState.Phase.COMPLETE, owner.state.phase)
        } finally { owner.close() }
    }
    @Test fun realMedia3ErrorsReachBoundedQueueAndActualPlayerPauseCancelsPreparation() {
        val denied = MediaTrialPlaybackContract.prepare("https://page.example/", listOf(
            MediaTrialPlaybackContract.Candidate("http://127.0.0.1:9/one.mp4"),
            MediaTrialPlaybackContract.Candidate("http://127.0.0.1:9/two.mp4")))
        val owner = MediaTrialPlayerOwner(app, denied, {})
        try {
            owner.begin()
            val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(8)
            while (owner.state.phase != MediaTrialPlaybackState.Phase.FAILED && System.nanoTime() < deadline) {
                org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(10))
                drain(); Thread.sleep(10)
            }
            assertEquals(MediaTrialPlaybackState.Phase.FAILED, owner.state.phase)
            assertEquals(1, owner.state.index)
            assertEquals("network_error", owner.state.reason)
        } finally { owner.close() }
        val paused = MediaTrialPlayerOwner(app, denied, {})
        try {
            paused.begin(); paused.player!!.pause(); drain()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(20))
            assertEquals(MediaTrialPlaybackState.Phase.PAUSED, paused.state.phase)
            assertEquals(0, paused.state.index)
        } finally { paused.close() }
    }
    @Test fun memorySessionIsOneUseBoundedAndExpiresWithoutDiskRecovery() {
        val r = request()
        val token = MediaTrialSessionStore.offer(r, 100)!!
        assertNull(MediaTrialSessionStore.offer(r, 101))
        assertEquals(r, MediaTrialSessionStore.claim(token, 200))
        assertNull(MediaTrialSessionStore.claim(token, 201))
        MediaTrialSessionStore.release(token)
        assertNull(MediaTrialSessionStore.claim(token, 202))
        val expired = MediaTrialSessionStore.offer(request(), 100)!!
        assertNull(MediaTrialSessionStore.claim(expired, 120101))
    }
    @Suppress("DEPRECATION")
    private fun configureCaller(activity: MediaHandoffActivity, caller: String, matching: Boolean = true) {
        shadowOf(activity).setCallingPackage(caller)
        val packages = shadowOf(app.packageManager)
        for ((name, cert) in listOf(app.packageName to "aabb", caller to if (matching) "aabb" else "ccdd"))
            packages.installPackage(PackageInfo().apply { packageName = name; signatures = arrayOf(Signature(cert)) })
    }
    private fun intent(r: MediaTrialPlaybackContract.Request = request()) = Intent(MediaHandoffContract.ACTION)
        .putExtra(MediaHandoffContract.EXTRA_REQUEST, MediaTrialPlaybackContract.encode(r))

    @Test fun authenticatedHandoffCreatesOnlyTokenAndNeverPersistsContext() {
        val controller = Robolectric.buildActivity(MediaHandoffActivity::class.java, intent())
        configureCaller(controller.get(), "dev.omniflow.browser")
        controller.create()
        try {
            val activity = controller.get()
            val receipt = JSONObject(shadowOf(activity).resultIntent.getStringExtra(MediaHandoffContract.EXTRA_RECEIPT)!!)
            assertEquals("accepted", receipt.getString("status"))
            val next = shadowOf(activity).nextStartedActivity
            assertEquals(MediaTrialPlayerActivity::class.java.name, next.component!!.className)
            assertEquals(setOf(MediaTrialPlayerActivity.EXTRA_SESSION), next.extras!!.keySet())
            assertFalse(activity.intent.hasExtra(MediaHandoffContract.EXTRA_REQUEST))
            val saved = Bundle(); controller.saveInstanceState(saved)
            assertNull(saved.getString("selectedRequest"))
            val decoded = MediaTrialSessionStore.claim(next.getStringExtra(MediaTrialPlayerActivity.EXTRA_SESSION)!!)
            assertEquals("sid=synthetic1", decoded!!.candidates[0].requestContext!!.headers["Cookie"])
        } finally { controller.destroy() }
    }
    @Test fun untrustedOrDifferentlySignedCallerCannotReceiveCredentialTrialSession() {
        for ((caller, signed) in listOf("other.browser" to true, "dev.omniflow.browser" to false)) {
            val controller = Robolectric.buildActivity(MediaHandoffActivity::class.java, intent())
            configureCaller(controller.get(), caller, signed)
            controller.create()
            try {
                assertNull(shadowOf(controller.get()).nextStartedActivity)
                val receipt = JSONObject(shadowOf(controller.get()).resultIntent.getStringExtra(MediaHandoffContract.EXTRA_RECEIPT)!!)
                assertEquals("rejected", receipt.getString("status"))
            } finally { controller.destroy() }
        }
    }
    @Test fun activityButtonsLifecycleAndProcessDeathDoNotSerializePlaybackContext() {
        MediaTrialPlayerActivity.engineFactory = factory
        val token = MediaTrialSessionStore.offer(request())!!
        val intent = Intent(app, MediaTrialPlayerActivity::class.java).putExtra(MediaTrialPlayerActivity.EXTRA_SESSION, token)
        val controller = Robolectric.buildActivity(MediaTrialPlayerActivity::class.java, intent).setup()
        val saved = Bundle()
        try {
            assertEquals(1, engines.size)
            val pause = descendants(controller.get().window.decorView).filterIsInstance<Button>().single { it.text == "暂停" }
            pause.performClick(); assertTrue(engines[0].closed)
            pause.performClick(); assertEquals(2, engines.size)
            controller.saveInstanceState(saved)
            assertFalse(saved.toString().contains("synthetic"))
            controller.pause().stop()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(20))
            assertTrue(engines[1].closed)
            assertEquals(2, engines.size)
        } finally { controller.destroy() }
        MediaTrialSessionStore.clearForTests()
        val restored = Robolectric.buildActivity(MediaTrialPlayerActivity::class.java, intent).create(saved)
        try {
            assertTrue(descendants(restored.get().window.decorView).filterIsInstance<TextView>().any { it.text.contains("请返回网页") })
            assertEquals(2, engines.size)
        } finally { restored.destroy() }
    }
    @Test fun failedPlayerCanCopyExactCurrentUrlAndOpenChooserWithoutRequestHeaders() {
        MediaTrialPlayerActivity.engineFactory = factory
        val externalPlayer = ComponentName("test.externalplayer", "test.externalplayer.PlayerActivity")
        shadowOf(app.packageManager).addActivityIfNotPresent(externalPlayer).apply {
            exported = true; enabled = true
            applicationInfo.enabled = true
        }
        shadowOf(app.packageManager).addIntentFilterForActivity(externalPlayer, IntentFilter(Intent.ACTION_VIEW).apply {
            addCategory(Intent.CATEGORY_DEFAULT); addDataScheme("https"); addDataType("application/vnd.apple.mpegurl")
        })
        val url = "https://cdn.example/play?token=%2B&item=1&item=2&empty=&plus=a+b"
        val request = MediaTrialPlaybackContract.prepare("https://page.example/", listOf(
            MediaTrialPlaybackContract.Candidate(url, mimeType = "application/vnd.apple.mpegurl",
                requestContext = MediaTrialPlaybackContract.RequestContext("https://cdn.example/", mapOf("Cookie" to "sid=private")))))
        val token = MediaTrialSessionStore.offer(request)!!
        val controller = Robolectric.buildActivity(MediaTrialPlayerActivity::class.java,
            Intent(app, MediaTrialPlayerActivity::class.java).putExtra(MediaTrialPlayerActivity.EXTRA_SESSION, token)).setup()
        try {
            engines.single().events.failed("invalid_media"); drain()
            val activity = controller.get()
            val views = descendants(activity.window.decorView)
            assertTrue(views.filterIsInstance<TextView>().any { it.text.contains("未能识别返回的媒体内容") })
            views.filterIsInstance<Button>().single { it.text == "复制链接" }.performClick()
            val clipboard = activity.getSystemService(ClipboardManager::class.java)
            assertEquals(url, clipboard.primaryClip!!.getItemAt(0).text.toString())
            assertTrue(clipboard.primaryClipDescription!!.extras!!.getBoolean("android.content.extra.IS_SENSITIVE"))
            assertNotNull("Registered external player must resolve from the Activity", MediaTrialExternalPlayer.chooser(activity, request.candidates.single()))
            views.filterIsInstance<Button>().single { it.text == "其他播放器" }.performClick()
            drain()
            val chooser = shadowOf(activity).nextStartedActivity
            assertEquals(Intent.ACTION_CHOOSER, chooser.action)
            @Suppress("DEPRECATION")
            val external = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
            assertEquals(url, external.dataString)
            assertEquals(externalPlayer, external.component)
            assertTrue(external.extras == null || external.extras!!.isEmpty)
        } finally { controller.pause().stop().destroy() }
    }
    private fun descendants(view: View): List<View> = listOf(view) + if (view is ViewGroup)
        (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else emptyList()
}
