package dev.omniflow.media

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.net.toUri
import androidx.media3.common.MimeTypes
import java.net.URI
import java.util.Locale

/** Explicit external targets receive the selected URL only, never its private request context. */
internal object MediaTrialExternalPlayer {
    private const val HLS = "application/vnd.apple.mpegurl"
    private const val DASH = "application/dash+xml"
    private val ordinaryMediaMime = Regex("(?:audio|video)/[a-z0-9!#$&^_.+*-]+")

    fun chooser(context: Context, candidate: MediaTrialPlaybackContract.Candidate): Intent? {
        if (!MediaTrialPlaybackContract.validHttpUri(candidate.uri)) return null
        val type = mimeType(candidate)
        var targets = externalTargets(context, candidate.uri, type)
        if (targets.isEmpty() && type in setOf(HLS, DASH)) {
            targets = externalTargets(context, candidate.uri, "video/*")
        }
        if (targets.isEmpty()) return null
        return Intent.createChooser(targets.first(), "选择播放器").apply {
            if (targets.size > 1) putExtra(Intent.EXTRA_INITIAL_INTENTS, targets.drop(1).toTypedArray())
        }
    }

    private fun externalTargets(context: Context, uri: String, mimeType: String): List<Intent> {
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri.toUri(), mimeType)
        val manager = context.packageManager
        val matches = runCatching {
            if (Build.VERSION.SDK_INT >= 33) {
                manager.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()))
            } else {
                @Suppress("DEPRECATION")
                manager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
            }
        }.getOrDefault(emptyList())
        val excluded = setOf(context.packageName, "dev.omniflow.media", "dev.omniflow.browser")
        return matches.mapNotNull { match ->
            val activity = match.activityInfo ?: return@mapNotNull null
            val packageName = activity.packageName?.takeIf(String::isNotBlank) ?: return@mapNotNull null
            val className = activity.name?.takeIf(String::isNotBlank) ?: return@mapNotNull null
            if (packageName in excluded || !activity.exported || !activity.enabled || activity.applicationInfo?.enabled == false) {
                return@mapNotNull null
            }
            val permission = activity.permission
            if (!permission.isNullOrBlank() && context.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
                return@mapNotNull null
            }
            Intent(intent).setComponent(ComponentName(packageName, className))
        }.distinctBy { it.component }
    }

    private fun mimeType(candidate: MediaTrialPlaybackContract.Candidate): String {
        when (MediaTrialContentType.mimeType(candidate.uri, candidate.mimeType)) {
            MimeTypes.APPLICATION_M3U8 -> return HLS
            MimeTypes.APPLICATION_MPD -> return DASH
        }
        val declared = candidate.mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
        if (declared != null && ordinaryMediaMime.matches(declared)) return declared
        val path = try { URI(candidate.uri).path?.lowercase(Locale.ROOT) } catch (_: Exception) { null }
        return when (path?.substringAfterLast('.', "")) {
            "mp3" -> "audio/mpeg"
            "m4a" -> "audio/mp4"
            "aac" -> "audio/aac"
            "ogg" -> "audio/ogg"
            "flac" -> "audio/flac"
            "wav" -> "audio/wav"
            "opus" -> "audio/opus"
            else -> "video/*"
        }
    }
}
