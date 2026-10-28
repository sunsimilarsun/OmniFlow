package dev.omniflow.omniflow

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri

/**
 * Core capability: delegates media URLs to user-selected installed players.
 * The chooser is always explicit; never auto-falls back to another app.
 */
internal object ExternalMediaLauncher {
    enum class Result { STARTED_CHOOSER, INVALID_URL, NO_HANDLER, BLOCKED }

    fun launch(activity: Activity, rawUrl: String, kind: String?): Result {
        val request = ExternalMediaRoutePolicy.prepare(rawUrl, kind)
            ?: return Result.INVALID_URL
        val view = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(Uri.parse(request.url), request.mimeType)
            addCategory(Intent.CATEGORY_DEFAULT)
            // Do not attach browser cookies, signed headers, credentials or files.
        }
        return try {
            activity.startActivity(Intent.createChooser(view, "选择第三方播放器"))
            Result.STARTED_CHOOSER
        } catch (_: ActivityNotFoundException) {
            Result.NO_HANDLER
        } catch (_: SecurityException) {
            Result.BLOCKED
        } catch (_: IllegalArgumentException) {
            Result.INVALID_URL
        }
    }
}
