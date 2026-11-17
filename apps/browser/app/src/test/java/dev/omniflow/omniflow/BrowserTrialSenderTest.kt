package dev.omniflow.omniflow

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.ResolveInfo
import android.content.pm.Signature
import android.os.Bundle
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
    private fun installReceiver(activity: Activity, sameSignature: Boolean = true, capability: Any? = null, pageCapability: Any? = null) {
        val pm = activity.packageManager
        val shadow = shadowOf(pm)
        val own = pm.getPackageInfo(activity.packageName, 0)
        own.signatures = arrayOf(Signature(byteArrayOf(1, 2, 3)))
        shadow.installPackage(own)
        val app = ApplicationInfo().apply { packageName = target; enabled = true }
        val info = ActivityInfo().apply {
            packageName = target; name = "dev.omniflow.media.MediaHandoffActivity"
            enabled = true; exported = true; applicationInfo = app
            metaData = Bundle().apply {
                val key = BrowserMediaHandoffSender.PLAY_CACHE_EXPORT_CAPABILITY
                when (capability) {
                    is Int -> putInt(key, capability)
                    is Long -> putLong(key, capability)
                    is String -> putString(key, capability)
                    is Boolean -> putBoolean(key, capability)
                }
                val pageKey = BrowserMediaHandoffSender.PAGE_RESOURCE_QUEUE_CAPABILITY
                when (pageCapability) {
                    is Int -> putInt(pageKey, pageCapability)
                    is String -> putString(pageKey, pageCapability)
                }
            }
        }
        shadow.installPackage(PackageInfo().apply {
            packageName = target; applicationInfo = app; activities = arrayOf(info)
            signatures = arrayOf(Signature(if (sameSignature) byteArrayOf(1, 2, 3) else byteArrayOf(4, 5, 6)))
        })
        val intent = Intent(BrowserMediaHandoffContract.ACTION).setPackage(target).addCategory(Intent.CATEGORY_DEFAULT)
        shadow.removeResolveInfosForIntent(intent, target)
        shadow.addResolveInfoForIntent(intent, ResolveInfo().apply { activityInfo = info })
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

    @Test fun pageDirectoryIsNegotiatedAndOldMediaReceivesOnlyTheSelectedV2Group() {
        val selected = request()
        val other = BrowserTrialPlaybackContract.Candidate("https://cdn.example/song.mp3", "Audio", "audio/mpeg")
        val directory = BrowserTrialPlaybackContract.withPageResources(selected, listOf(
            BrowserTrialPlaybackContract.PageResource("selected", selected.pageUrl, selected.candidates),
            BrowserTrialPlaybackContract.PageResource("other", selected.pageUrl, listOf(other))), "selected")
        for (capability in listOf(null, "1", 1)) {
            val controller = Robolectric.buildActivity(Activity::class.java).setup()
            try {
                val activity = controller.get()
                installReceiver(activity, capability = 1, pageCapability = capability)
                val result = BrowserMediaHandoffSender.launchTrial(activity, directory, 71)
                assertEquals(BrowserMediaHandoffSender.LaunchStatus.STARTED, result.status)
                val received = BrowserTrialPlaybackContract.decodeRequest(shadowOf(activity).nextStartedActivityForResult.intent
                    .getStringExtra(BrowserMediaHandoffContract.EXTRA_REQUEST)!!)
                if (capability is Int) assertEquals(directory, received)
                else {
                    assertEquals(selected, received)
                    assertTrue(result.message.contains("仅接收所选资源"))
                }
            } finally { controller.pause().stop().destroy() }
        }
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

    @Test fun savingRequiresTheExactIntegerCapabilityAndNeverSilentlyBecomesPlayback() {
        for (capability in listOf(null, "1", true, 1L, 0, 1)) {
            val controller = Robolectric.buildActivity(Activity::class.java).setup()
            try {
                val activity = controller.get()
                installReceiver(activity, capability = capability)
                val save = request().copy(operation = "save")
                val result = BrowserMediaHandoffSender.launchTrial(activity, save, 71)
                if (capability is Int && capability == 1) {
                    assertEquals(BrowserMediaHandoffSender.LaunchStatus.STARTED, result.status)
                    val payload = shadowOf(activity).nextStartedActivityForResult.intent
                        .getStringExtra(BrowserMediaHandoffContract.EXTRA_REQUEST)!!
                    assertEquals("save", BrowserTrialPlaybackContract.decodeRequest(payload).operation)
                } else {
                    assertEquals(BrowserMediaHandoffSender.LaunchStatus.INCOMPATIBLE, result.status)
                    assertNull(shadowOf(activity).nextStartedActivity)
                }
            } finally { controller.pause().stop().destroy() }
        }
    }

    @Test fun saveReceiptAcknowledgesHandoffWithoutClaimingTheFileWasSaved() {
        val data = Intent().putExtra(BrowserMediaHandoffContract.EXTRA_REQUEST,
            "{\"requestId\":\"trial-1\",\"status\":\"accepted\"}")
        val accepted = BrowserMediaHandoffSender.receiveTrial(Activity.RESULT_OK, data, "trial-1", "save")
        assertTrue(accepted.message.contains("保存请求已交给"))
        assertFalse(accepted.message.contains("试播"))
        assertFalse(accepted.message.contains("保存成功"))
        val unknown = BrowserMediaHandoffSender.receiveTrial(Activity.RESULT_OK, null, "trial-1", "save")
        assertTrue(unknown.message.contains("保存状态"))
        assertEquals(BrowserMediaHandoffSender.ReceiptStatus.UNKNOWN_RESULT, unknown.status)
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
