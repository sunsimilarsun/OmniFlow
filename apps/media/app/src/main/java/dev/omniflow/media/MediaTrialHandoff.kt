package dev.omniflow.media

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import org.json.JSONObject

/** V2 has no durable receipt ledger, download preparation or serialized internal credentials. */
internal object MediaTrialHandoff {
    fun handle(activity: Activity): Boolean {
        val incoming = activity.intent ?: return false
        if (incoming.action != MediaHandoffContract.ACTION) return false
        val raw = try { incoming.getStringExtra(MediaHandoffContract.EXTRA_REQUEST) } catch (_: RuntimeException) { null }
            ?: return false
        if (raw.length > MediaTrialPlaybackContract.MAX_JSON_BYTES) return false
        // Routing only. The strict codec below rejects duplicates, coercions and unknown fields.
        val hint = runCatching { JSONObject(raw) }.getOrNull() ?: return false
        if (!hint.has("candidates") && hint.optInt("version") != 2) return false
        incoming.removeExtra(MediaHandoffContract.EXTRA_REQUEST)
        var requestId = hint.optString("requestId").takeIf { it.matches(Regex("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")) }.orEmpty()
        var token: String? = null
        val reason = try {
            val request = MediaTrialPlaybackContract.decodeRequest(raw)
            requestId = request.requestId
            val caller = activity.callingPackage
            if (caller != "dev.omniflow.browser" ||
                activity.packageManager.checkSignatures(caller, activity.packageName) != PackageManager.SIGNATURE_MATCH) {
                "CONTEXT_UNSUPPORTED"
            } else {
                token = MediaTrialSessionStore.offer(request)
                if (token == null) "BUSY" else {
                    activity.startActivity(Intent(activity, MediaTrialPlayerActivity::class.java)
                        .putExtra(MediaTrialPlayerActivity.EXTRA_SESSION, token))
                    null
                }
            }
        } catch (error: MediaTrialPlaybackContract.InvalidRequest) {
            error.reasonCode.uppercase(java.util.Locale.ROOT)
        } catch (_: RuntimeException) {
            token?.let(MediaTrialSessionStore::release)
            "PLAYBACK_UNAVAILABLE"
        }
        val receipt = MediaHandoffContract.Receipt(requestId, if (reason == null) "accepted" else "rejected", reason = reason).toJson()
        activity.setResult(Activity.RESULT_OK, Intent().putExtra(MediaHandoffContract.EXTRA_RECEIPT, receipt)
            .putExtra(MediaHandoffContract.EXTRA_REQUEST, receipt))
        activity.finish()
        return true
    }
}
