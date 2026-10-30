package dev.omniflow.omniflow

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager

/**
 * Stable Core -> optional Android feature component contract.
 *
 * This file must never reference optional implementation classes. In the
 * eventual split build, unresolved features simply have no Activity installed.
 * A stopped/absent feature is never replaced with a different target app.
 */
object FeatureEntryPoints {
    const val BROWSER = "browser"
    const val MEDIA = "media"
    const val HOME = "home"

    const val BROWSER_ACTIVITY = "dev.omniflow.omniflow.BrowserActivity"
    const val MEDIA_PLAYER_ACTIVITY = "dev.omniflow.omniflow.MediaPlayerActivity"
    const val MEDIA_LIBRARY_ACTIVITY = "dev.omniflow.omniflow.MediaDownloadsActivity"
    const val HOME_ACTIVITY = "dev.omniflow.omniflow.OmniHomeActivity"

    const val BROWSER_URL = "omniflow.browserUrl"
    const val BROWSER_READER = "omniflow.browser.openReader"
    const val MEDIA_RESUME_SESSION = "omniflow.media.resumeSession"
    const val HOME_PREVIEW = "dev.omniflow.home.PREVIEW"

    private val activityByModule = mapOf(
        BROWSER to BROWSER_ACTIVITY,
        MEDIA to MEDIA_PLAYER_ACTIVITY,
        HOME to HOME_ACTIVITY
    )

    fun isAvailable(context: Context, moduleId: String): Boolean {
        if (moduleId == BROWSER && ModuleBuildProfile.isCoreOnlyHost(context)) return ModulePreferences.isEnabled(context, BROWSER)
        val className = activityByModule[moduleId] ?: return false
        return try {
            @Suppress("DEPRECATION")
            context.packageManager.getActivityInfo(
                ComponentName(context.packageName, className), 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    fun browser(context: Context, url: String? = null, reader: Boolean = false,
                newDocument: Boolean = true): Intent =
        Intent(Intent.ACTION_VIEW).setClassName(context.packageName,
            if (ModuleBuildProfile.isCoreOnlyHost(context)) "dev.omniflow.omniflow.BrowserHostActivity" else BROWSER_ACTIVITY).apply {
            url?.let {
                data = android.net.Uri.parse(it)
                putExtra(BROWSER_URL, it)
            }
            if (reader) putExtra(BROWSER_READER, true)
            if (newDocument) addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
        }

    fun mediaResume(context: Context): Intent =
        Intent().setClassName(context.packageName, MEDIA_PLAYER_ACTIVITY).apply {
            putExtra(MEDIA_RESUME_SESSION, true)
            addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        }

    fun mediaLibrary(context: Context): Intent =
        Intent().setClassName(context.packageName, MEDIA_LIBRARY_ACTIVITY)

    fun homePreview(context: Context): Intent =
        Intent().setClassName(context.packageName, HOME_ACTIVITY).apply {
            putExtra(HOME_PREVIEW, true)
        }
}
