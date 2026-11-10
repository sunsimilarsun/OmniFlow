package dev.omniflow.omniflow

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.ResolveInfo
import android.content.pm.Signature
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(org.robolectric.RobolectricTestRunner::class)
@Config(sdk = [33])
class BrowserTrialSenderTest {
    private val target = BrowserMediaHandoffContract.TARGET_PACKAGE
    private fun request() = BrowserTrialPlaybackContract.prepare("https://page.example/watch", listOf(
        BrowserTrialPlaybackContract.Candidate("https://cdn.example/video.mp4?sig=synthetic", requestContext =
            BrowserTrialPlaybackContract.RequestContext("https://cdn.example/", mapOf("Cookie" to "sid=synthetic")))), "trial-1")

    @Suppress("DEPRECATION")
    private fun installReceiver(activity: Activity, sameSignature: Boolean = true) {
        val pm = activity.packageManager
        val shadow = shadowOf(pm)
        val own = pm.getPackageInfo(activity.packageName, 0)
        own.signatures = arrayOf(Signature(byteArrayOf(1, 2, 3)))
        shadow.installPackage(own)
        val app = ApplicationInfo().apply { packageName = target; enabled = true }
        val info = ActivityInfo().apply {
            packageName = target; name = "dev.omniflow.media.MediaHandoffActivity"
            enabled = true; exported = true; applicationInfo = app
        }
        shadow.installPackage(PackageInfo().apply {
            packageName = target; applicationInfo = app; activities = arrayOf(info)
            signatures = arrayOf(Signature(if (sameSignature) byteArrayOf(1, 2, 3) else byteArrayOf(4, 5, 6)))
        })
        shadow.addResolveInfoForIntent(Intent(BrowserMediaHandoffContract.ACTION).setPackage(target)
            .addCategory(Intent.CATEGORY_DEFAULT), ResolveInfo().apply { activityInfo = info })
    }

    @Test fun sameSignedExplicitMediaReceivesV2TrialWithoutVerificationFetch() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val activity = controller.get()
            installReceiver(activity)
            val result = BrowserMediaHandoffSender.launchTrial(activity, request(), 71)
            assertEquals(BrowserMediaHandoffSender.LaunchStatus.STARTED, result.status)
            val started = shadowOf(activity).nextStartedActivityForResult
            assertEquals(71, started.requestCode)
            assertEquals(ComponentName(target, "dev.omniflow.media.MediaHandoffActivity"), started.intent.component)
            val payload = started.intent.getStringExtra(BrowserMediaHandoffContract.EXTRA_REQUEST)!!
            assertEquals(request(), BrowserTrialPlaybackContract.decodeRequest(payload))
            assertNull(started.intent.data)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun differentSignatureNeverReceivesCookieAndDoesNotFallBackToAnotherApp() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val activity = controller.get()
            installReceiver(activity, sameSignature = false)
            val result = BrowserMediaHandoffSender.launchTrial(activity, request(), 71)
            assertEquals(BrowserMediaHandoffSender.LaunchStatus.BLOCKED, result.status)
            assertTrue(result.message.contains("签名不一致"))
            assertNull(shadowOf(activity).nextStartedActivity)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun oldReceiverVersionRejectionExplainsV2UpgradeInsteadOfV1Failure() {
        val data = Intent().putExtra(BrowserMediaHandoffContract.EXTRA_REQUEST,
            "{\"requestId\":\"trial-1\",\"status\":\"rejected\",\"reason\":\"unsupported_version\"}")
        val result = BrowserMediaHandoffSender.receiveTrial(Activity.RESULT_CANCELED, data, "trial-1")
        assertEquals(BrowserMediaHandoffSender.ReceiptStatus.REJECTED, result.status)
        assertTrue(result.message.contains("V2"))
        assertTrue(result.message.contains("新版"))
    }

    @Test fun acceptedReceiptIsNotMisreportedAsPlaybackSuccessAndMismatchedReceiptIsUnknown() {
        val data = Intent().putExtra(BrowserMediaHandoffContract.EXTRA_REQUEST,
            "{\"requestId\":\"trial-1\",\"status\":\"accepted\"}")
        val result = BrowserMediaHandoffSender.receiveTrial(Activity.RESULT_OK, data, "trial-1")
        assertEquals(BrowserMediaHandoffSender.ReceiptStatus.ACCEPTED, result.status)
        assertTrue(result.message.contains("实际播放结果"))
        assertFalse(result.message.contains("下载"))
        assertEquals(BrowserMediaHandoffSender.ReceiptStatus.UNKNOWN_RESULT,
            BrowserMediaHandoffSender.receiveTrial(Activity.RESULT_OK, data, "other-request").status)
    }
}
