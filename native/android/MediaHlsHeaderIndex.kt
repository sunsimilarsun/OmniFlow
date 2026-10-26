package dev.omniflow.omniflow

/**
 * Parsed, immutable HLS request-header scopes for a media playback/download
 * session. Unlike the old per-segment SharedPreferences.all/JSONObject scan,
 * construction happens lazily once and only after explicit media use.
 *
 * Scope metadata contains HTTPS origin + directory and filtered UA/Referer,
 * never signed URLs, cookies, Authorization, or media bodies.
 */
class MediaHlsHeaderIndex(entries: List<Entry>) {
    data class Entry(val scope: MediaHlsScope.Scope, val headers: Map<String, String>)

    private val byOrigin: Map<String, List<Entry>> = entries
        .filter { validScope(it.scope) }
        .map { entry ->
            Entry(entry.scope, entry.headers.filterKeys {
                it == "Referer" || it == "User-Agent"
            }.toMap())
        }
        .groupBy { it.scope.origin }
        .mapValues { (_, scoped) ->
            scoped.sortedByDescending { it.scope.directory.length }
        }

    /** A cached scope must itself have been authorized by the HLS parser. */
    private fun validScope(scope: MediaHlsScope.Scope): Boolean {
        if (!scope.directory.startsWith("/") || scope.directory == "/" ||
            !scope.directory.endsWith("/")) return false
        val probe = scope.origin.removeSuffix("/") + scope.directory + "__scope_check__.ts"
        return MediaHlsScope.scopeForManifest(probe) == scope
    }

    /**
     * A child uses the most specific matching directory. Conflicting headers
     * at that exact depth fail closed; we do not silently pick a random entry.
     * Invalid/traversal URLs never inherit a page's request headers.
     */
    fun headersFor(url: String): Map<String, String> {
        val location = MediaHlsScope.locationFor(url) ?: return emptyMap()
        val scoped = byOrigin[location.origin] ?: return emptyMap()
        var longest = -1
        var selected: Map<String, String>? = null
        var ambiguous = false
        for (entry in scoped) {
            val directory = entry.scope.directory
            if (directory.length < longest) break
            if (location.path.length <= directory.length ||
                !location.path.startsWith(directory)) continue
            if (directory.length > longest) {
                longest = directory.length
                selected = entry.headers
                ambiguous = false
            } else if (selected != entry.headers) {
                ambiguous = true
            }
        }
        return if (ambiguous) emptyMap() else selected ?: emptyMap()
    }
}
