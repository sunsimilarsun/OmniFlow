package dev.omniflow.media

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.Signature
import android.os.Bundle
import dev.omniflow.omniflow.MediaBrowserSessions
import dev.omniflow.omniflow.MediaPlayerActivity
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

/** The V2 gateway keeps its authentication contract while routing to the shared full player. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class MediaTrialPlayerTest {
    private val app: Context get() = RuntimeEnvironment.getApplication()
    private fun request() = MediaTrialPlaybackContract.prepare("https://page.example/watch", (1..2).map {
        MediaTrialPlaybackContract.Candidate("https://cdn.example/$it.mp4", "视频 $it", requestContext =
            MediaTrialPlaybackContract.RequestContext("https://cdn.example/", mapOf("Cookie" to "sid=synthetic$it",
                "Referer" to "https://page.example/watch?id=private")))
    })
    @After fun cleanup() { MediaBrowserSessions.clearForTests() }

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
            assertEquals(MediaPlayerActivity::class.java.name, next.component!!.className)
            assertEquals(setOf(MediaPlayerActivity.EXTRA_BROWSER_SESSION), next.extras!!.keySet())
            assertFalse(activity.intent.hasExtra(MediaHandoffContract.EXTRA_REQUEST))
            val saved = Bundle(); controller.saveInstanceState(saved)
            assertNull(saved.getString("selectedRequest"))
            val session = MediaBrowserSessions.claim(next.getStringExtra(MediaPlayerActivity.EXTRA_BROWSER_SESSION)!!)
            assertEquals("sid=synthetic1", session!!.candidates[0].headers["Cookie"])
            assertEquals("sid=synthetic2", session.candidates[1].headers["Cookie"])
            assertEquals("", session.candidates[0].item.referer)
            assertEquals("", session.candidates[0].item.userAgent)
        } finally { controller.destroy() }
    }

    @Test fun untrustedOrDifferentlySignedCallerCannotReceiveCredentialPlaybackSession() {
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

    @Test fun authenticatedV3PageDirectoryRetainsIndependentGroupsBehindOneOpaqueToken() {
        val wire = javaClass.getResource("/media-trial-v3/page-request.json")!!.readText().trim()
        val controller = Robolectric.buildActivity(MediaHandoffActivity::class.java,
            Intent(MediaHandoffContract.ACTION).putExtra(MediaHandoffContract.EXTRA_REQUEST, wire))
        configureCaller(controller.get(), "dev.omniflow.browser")
        controller.create()
        try {
            val next = shadowOf(controller.get()).nextStartedActivity
            assertEquals(setOf(MediaPlayerActivity.EXTRA_BROWSER_SESSION), next.extras!!.keySet())
            val session = MediaBrowserSessions.claim(next.getStringExtra(MediaPlayerActivity.EXTRA_BROWSER_SESSION)!!)!!
            assertEquals("video", session.resource.id)
            assertEquals(2, session.candidates.size)
            assertEquals(2, session.resources.size)
            val audio = session.resources.single { it.id == "audio" }.candidates.single()
            assertTrue(audio.item.isAudio())
            assertEquals("audio=synthetic-only", audio.headers["Cookie"])
            assertEquals("", audio.item.referer)
        } finally { controller.destroy() }
    }
}
