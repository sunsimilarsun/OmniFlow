package dev.omniflow.omniflow

import java.net.URI

/** Parsing is not authorization. A ContentResolver grant is still required. */
internal object MediaLocalSourcePolicy {
    fun contentUri(raw: String): String? {
        if (raw.length !in 1..8192 || raw.any { it.isISOControl() } || raw != raw.trim()) return null
        val parsed = runCatching { URI(raw) }.getOrNull() ?: return null
        if (!parsed.scheme.equals("content", true) || parsed.rawAuthority.isNullOrBlank() ||
            parsed.rawUserInfo != null || parsed.rawFragment != null || parsed.rawPath.isNullOrEmpty()) return null
        return raw
    }

    fun resumePosition(positionMs: Long, durationMs: Long): Long = when {
        positionMs < 0 -> 0
        durationMs > 0 && positionMs >= (durationMs - 3000L).coerceAtLeast(0L) -> 0
        else -> positionMs
    }
}
