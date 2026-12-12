package dev.omniflow.omniflow

import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.net.toUri
import java.net.URI
import java.util.Locale

/** User-selected external players receive only the URL, or a local content URI read grant. */
internal object MediaExternalPlayer {
    private const val HLS = "application/vnd.apple.mpegurl"
    private const val DASH = "application/dash+xml"
    private val hlsAliases = setOf(HLS, "application/x-mpegurl", "application/mpegurl", "audio/mpegurl", "audio/x-mpegurl")
    private val ordinaryMediaMime = Regex("(?:audio|video)/[a-z0-9!#$&^_.+*-]+")

    fun chooser(context: Context, url: String, mime: String? = null, isLocal: Boolean = false): Intent? {
        val safe = if (isLocal) MediaLocalSourcePolicy.contentUri(url) else MediaSourcePolicy.safeHttpUrl(url)
        if (safe == null) return null
        val type = mimeType(url, mime)
        var targets = externalTargets(context, url, type, isLocal)
        if (targets.isEmpty() && type in setOf(HLS, DASH)) {
            targets = externalTargets(context, url, "video/*", isLocal)
        }
        if (targets.isEmpty()) return null
        return Intent.createChooser(targets.first(), "选择播放器").apply {
            if (targets.size > 1) putExtra(Intent.EXTRA_INITIAL_INTENTS, targets.drop(1).toTypedArray())
            if (isLocal) {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                clipData = ClipData.newRawUri("media", url.toUri())
            }
        }
    }

    private fun externalTargets(context: Context, url: String, mime: String, isLocal: Boolean): List<Intent> {
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(url.toUri(), mime).apply {
            if (isLocal) {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                clipData = ClipData.newRawUri("media", url.toUri())
            }
        }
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

    private fun mimeType(url: String, declaredMime: String?): String {
        val declared = declaredMime?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
        if (declared in hlsAliases) return HLS
        if (declared == DASH) return DASH
        val path = try { URI(url).path?.lowercase(Locale.ROOT) } catch (_: Exception) { null }
        if (path?.endsWith(".m3u8") == true) return HLS
        if (path?.endsWith(".mpd") == true) return DASH
        if (declared != null && ordinaryMediaMime.matches(declared)) return declared
        return when (path?.substringAfterLast('.', "")) {
            "mp3" -> "audio/mpeg"
            "m4a" -> "audio/mp4"
            "aac" -> "audio/aac"
            "ogg", "oga" -> "audio/ogg"
            "flac" -> "audio/flac"
            "wav" -> "audio/wav"
            "opus" -> "audio/opus"
            else -> "video/*"
        }
    }
}
