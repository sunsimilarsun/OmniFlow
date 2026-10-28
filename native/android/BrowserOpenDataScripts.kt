package dev.omniflow.omniflow

import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * B1 adapter for the EXISTING B08 user-script engine.
 *
 * No second script store/executor, no SAF writes and no automatic activation.
 * The future S00 manifest owns stable fileName -> B08 script ID mapping; the
 * .user.js body deliberately does not invent new GM grants or native bridges.
 */
internal object BrowserOpenDataScripts {
    const val FOLDER = "Browser/userscripts"
    // Legacy B08 requires only a nonblank ID, NOT a UUID. Never re-key it.
    fun nativeIdValid(id: String): Boolean =
        id.isNotBlank() && id.length <= 160 && id.none { it.isISOControl() }

    /** Full SHA-256 ID path avoids title/sanitized-filename collisions. */
    fun portablePath(nativeId: String): String? =
        if (nativeIdValid(nativeId))
            "$FOLDER/" + BrowserOpenDataBookmarks.sha256(nativeId) + ".user.js"
        else null

    /** Used only if B08's effective-header export rewrites the original source. */
    fun originalSourcePath(nativeId: String): String? =
        if (nativeIdValid(nativeId))
            "$FOLDER/original/" + BrowserOpenDataBookmarks.sha256(nativeId) + ".js.txt"
        else null
    private val markerPattern = Regex("""^\s*//\s*@([A-Za-z][A-Za-z0-9-]*)(?:\s+(.*))?$""")
    private val supportedMetadata = setOf(
        "name", "namespace", "version", "description", "author",
        "match", "exclude", "run-at", "grant", "noframes"
    )
    private val secretLiteral = Regex(
        """(?i)\b(?:api[_-]?key|access[_-]?token|refresh[_-]?token|authorization|bearer|client[_-]?secret|password|private[_-]?key|cookie)\b\s*[:=]\s*['"][^'"\r\n]{6,}['"]"""
    )
    private val bearer = Regex("""(?i)\bBearer\s+[A-Za-z0-9._~+/=-]{12,}""")

    enum class ReviewState {
        PENDING_REVIEW, BLOCKED, EXISTING_CONFLICT, UNCHANGED
    }

    data class Review(
        val state: ReviewState,
        val fileSha256: String,
        val candidate: BrowserUserScriptRules.Entry?,
        val requestedGrants: List<String>,
        val framePolicy: String,
        val notices: List<String>,
        val errors: List<String>,
        val existingId: String? = null
    ) {
        // A preview is never execution permission, even when errors is empty.
        val canAutoEnable: Boolean get() = false
    }

    data class Export(
        val filename: String?,
        val source: String?,
        val sha256: String?,
        val blockedReason: String?,
        /** Raw B08 source is required in a separate sidecar when transformed. */
        val originalSource: String? = null,
        val originalSourceSha256: String? = null,
        val sourceWasRewritten: Boolean = false
    )

    /** Untrusted file content: fail closed when it could contain a literal credential. */
    private fun secretRisk(source: String): Boolean =
        secretLiteral.containsMatchIn(source) || bearer.containsMatchIn(source) ||
            Regex("""(?i)(?:token|apikey|api_key|access_key|signature|client_secret)=""")
                .containsMatchIn(source)

    private fun headerIssues(source: String): List<String> {
        val lines = source.removePrefix("\uFEFF").lineSequence().take(150).toList()
        val start = lines.indexOfFirst { it.trim() == "// ==UserScript==" }
        if (start !in 0..19 || lines.take(start).any { it.isNotBlank() })
            return listOf("MISSING_HEADER")
        val end = (start + 1 until lines.size).firstOrNull {
            lines[it].trim() == "// ==/UserScript=="
        } ?: return listOf("UNCLOSED_HEADER")
        return buildList {
            for (line in lines.subList(start + 1, end)) {
                val marker = markerPattern.matchEntire(line) ?: continue
                val key = marker.groupValues[1].lowercase(Locale.ROOT)
                if (key !in supportedMetadata) add("UNSUPPORTED_META:" + key.take(40))
            }
        }
    }

    private fun normalizedIdentity(entry: BrowserUserScriptRules.Entry): Pair<String, String> {
        val meta = BrowserUserScriptRules.importSource(entry.source)
        // B08 name is an effective stored field; header may be stale or missing.
        return meta.namespace.trim() to entry.name.trim()
    }

    /**
     * No write occurs here. B10 must show permissions and original source to
     * the user; a separate explicit trust+site approval may then call B08 store.
     * portableId comes ONLY from a verified S00 manifest, never the HTML/JS text.
     */
    fun preview(
        source: String,
        existing: List<BrowserUserScriptRules.Entry> = emptyList(),
        portableId: String? = null
    ): Review {
        val hash = BrowserOpenDataBookmarks.sha256(source)
        val errors = mutableListOf<String>()
        val notices = mutableListOf<String>()
        if (source.toByteArray(StandardCharsets.UTF_8).size >
            BrowserUserScriptRules.MAX_SOURCE_BYTES) errors.add("SOURCE_TOO_LARGE")
        if (portableId != null && !nativeIdValid(portableId))
            errors.add("INVALID_PORTABLE_ID")
        if (source.startsWith("﻿")) errors.add("UTF8_BOM_UNSUPPORTED_BY_B08")
        if (existing.map { it.id }.distinct().size != existing.size)
            errors.add("CORRUPT_EXISTING_SCRIPT_IDS")
        errors.addAll(headerIssues(source))
        if (secretRisk(source)) errors.add("POSSIBLE_EMBEDDED_CREDENTIAL")
        if (errors.isNotEmpty()) {
            return Review(ReviewState.BLOCKED, hash, null,
                emptyList(), "TOP_FRAME_ONLY", notices, errors.distinct())
        }
        val imported = BrowserUserScriptRules.importSource(source)
        errors.addAll(imported.compatibilityIssues.map { "B08_INCOMPATIBLE:" + it })
        val candidate = BrowserUserScriptRules.Entry(
            id = portableId ?: "",
            name = imported.name,
            version = imported.version,
            matches = imported.matches,
            excludes = imported.excludes,
            runAt = imported.runAt,
            source = source,
            enabled = false
        )
        BrowserUserScriptRules.validate(candidate)?.let { errors.add("B08_INVALID:" + it) }
        if (imported.matches.any { !it.startsWith("https://", ignoreCase = true) })
            notices.add("HTTPS_ONLY_RUNTIME: HTTP and wildcard schemes never execute on HTTP")
        if (!imported.noframes)
            notices.add("TOP_FRAME_ONLY: iframe execution is not supported by B08")
        if (imported.grants.isNotEmpty()) notices.add("GRANTS_REQUIRE_EXPLICIT_REVIEW")
        if (errors.isNotEmpty()) return Review(ReviewState.BLOCKED, hash, null,
            imported.grants, "TOP_FRAME_ONLY", notices, errors.distinct())

        val sameId = portableId?.let { id -> existing.firstOrNull { it.id == id } }
        val matchingName = existing.firstOrNull {
            normalizedIdentity(it) == (imported.namespace.trim() to imported.name.trim())
        }
        val collision = sameId ?: matchingName
        if (collision == null) {
            if (existing.size >= BrowserUserScriptRules.MAX_SCRIPTS)
                return Review(ReviewState.BLOCKED, hash, null, imported.grants,
                    "TOP_FRAME_ONLY", notices, listOf("B08_SCRIPT_LIMIT"))
            val bytes = existing.sumOf { it.source.toByteArray(StandardCharsets.UTF_8).size.toLong() } +
                source.toByteArray(StandardCharsets.UTF_8).size.toLong()
            if (bytes > BrowserUserScriptRules.MAX_TOTAL_BYTES)
                return Review(ReviewState.BLOCKED, hash, null, imported.grants,
                    "TOP_FRAME_ONLY", notices, listOf("B08_SOURCE_BYTES_LIMIT"))
            notices.add("B08_PREVIOUS_VERSION_BACKUP_CAPACITY_REQUIRES_STORE_CHECK")
        }
        if (collision != null) {
            val effectiveSame = collision.name == candidate.name &&
                collision.version == candidate.version &&
                collision.matches == candidate.matches &&
                collision.excludes == candidate.excludes &&
                collision.runAt == candidate.runAt &&
                collision.source == candidate.source
            if (effectiveSame) {
                return Review(ReviewState.UNCHANGED, hash, null,
                    imported.grants, "TOP_FRAME_ONLY", notices, emptyList(), collision.id)
            }
            return Review(ReviewState.EXISTING_CONFLICT, hash, candidate,
                imported.grants, "TOP_FRAME_ONLY", notices,
                listOf("EXISTING_SCRIPT_MUST_NOT_BE_OVERWRITTEN"), collision.id)
        }
        return Review(ReviewState.PENDING_REVIEW, hash, candidate,
            imported.grants, "TOP_FRAME_ONLY", notices, emptyList())
    }

    /**
     * Uses B08's existing effective-header exporter. It must be reinportable,
     * with the same match/exclude/run-at and only B08-supported GM grants.
     * An incompatible legacy source is NOT silently exported as trusted.
     */
    fun export(entry: BrowserUserScriptRules.Entry): Export {
        val compatibility = BrowserUserScriptRules.compatibilityIssues(entry.source)
        if (BrowserUserScriptRules.validate(entry) != null || compatibility.isNotEmpty())
            return Export(null, null, null, "INCOMPATIBLE_B08_SCRIPT")
        // B08's manual editor permits plain JS without any header. Its exporter
        // adds a supported header; only a PRESENT but lossy header is blocked.
        val originalHasHeader = entry.source.lineSequence().take(20)
            .any { it.trim() == "// ==UserScript==" }
        if (secretRisk(entry.source) ||
            originalHasHeader && headerIssues(entry.source).isNotEmpty())
            return Export(null, null, null, "UNSAFE_OR_LOSSY_SOURCE")
        val source = BrowserUserScriptExport.source(entry)
        if (source.toByteArray(StandardCharsets.UTF_8).size >
            BrowserUserScriptRules.MAX_SOURCE_BYTES)
            return Export(null, null, null, "SOURCE_TOO_LARGE")
        val roundtrip = preview(source)
        val restored = roundtrip.candidate
        if (roundtrip.state != ReviewState.PENDING_REVIEW || restored == null ||
            restored.name != entry.name || restored.version != entry.version ||
            restored.matches != entry.matches || restored.excludes != entry.excludes ||
            restored.runAt != entry.runAt) {
            return Export(null, null, null, "METADATA_ROUNDTRIP_FAILED")
        }
        return Export(
            BrowserUserScriptExport.fileName(entry.name),
            source,
            BrowserOpenDataBookmarks.sha256(source),
            null,
            originalSource = if (source == entry.source) null else entry.source,
            originalSourceSha256 = BrowserOpenDataBookmarks.sha256(entry.source),
            sourceWasRewritten = source != entry.source
        )
    }

    /** On external edit, a stale snapshot must not overwrite either version. */
    fun revisionMatches(expectedSha256: String, actualSource: String): Boolean =
        BrowserOpenDataBookmarks.revisionMatches(expectedSha256, actualSource)
}

/**
 * Explicit ownership boundary: these are three different portable/nonportable
 * families. B10 reads S05-R's single showSourceLabels value; Browser must not
 * persist or export a second preference with that name.
 */
internal object BrowserOpenDataOwnership {
    val portable = setOf(
        "Browser/bookmarks.html", "Browser/userscripts/*.user.js",
        "Browser/filters/config.json", "Browser/filters/local/*.txt"
    )
    val notPortable = setOf(
        "WebView cookies", "WebView sessions", "history session state",
        "download cache", "compiled ABP provider cache",
        "B08 script previous-version backups", "credential references",
        "Router dock showSourceLabels"
    )
    const val sharedSourceLabelOwner = "S05-R"
}
