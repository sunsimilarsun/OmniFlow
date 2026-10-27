package dev.omniflow.omniflow.content

/** User-controlled text received from Android Sharesheet. No permissions or network. */
internal data class ContentShareCandidate(
    val title: String,
    val content: Map<String, Any?>,
    val source: Map<String, Any?>?
)

internal object ContentSharePayload {
    // Keep external Intent payload well below the Binder limit; never silently truncate body.
    const val MAX_SHARED_BYTES = 256 * 1024

    private fun firstTitle(text: String): String {
        val first = text.lineSequence().firstOrNull { it.isNotBlank() }?.trim() ?: "分享文本"
        val points = first.codePointCount(0, first.length).coerceAtMost(300)
        return first.substring(0, first.offsetByCodePoints(0, points))
    }

    fun parse(raw: String): ContentShareCandidate {
        ContentContract.requireUnicode(raw)
        val text = raw.trim()
        if (text.isEmpty()) throw ContentRejected("EMPTY_SHARE")
        if (text.toByteArray(Charsets.UTF_8).size > MAX_SHARED_BYTES) {
            throw ContentRejected("SHARE_TOO_LARGE")
        }
        // Treat only an entire, syntactically valid HTTP(S) URL as a link. Mixed
        // prose containing a URL remains user-authored text, not a fake extraction.
        val url = if (text.startsWith("https://", ignoreCase = true) ||
                      text.startsWith("http://", ignoreCase = true)) {
            try { ContentContract.canonicalUrl(text) } catch (_: ContentRejected) { null }
        } else null
        val title = firstTitle(text)
        val draft = if (url != null) {
            ContentDraft(
                kind = ContentKind.WEB, title = title,
                bodyState = BodyState.LINK_ONLY, coverage = BodyCoverage.NONE,
                originUrl = url, sourceLabel = "系统分享"
            )
        } else {
            ContentDraft(
                kind = ContentKind.NOTE, title = title, body = text,
                bodyState = BodyState.USER_AUTHORED, coverage = BodyCoverage.FULL,
                sourceLabel = "系统分享"
            )
        }
        ContentContract.validate(draft)
        val values = mapOf<String, Any?>(
            "kind" to draft.kind.name.lowercase(),
            "title" to draft.title,
            "body" to draft.body,
            "bodyState" to draft.bodyState.name.lowercase(),
            "bodyCoverage" to draft.coverage.name.lowercase(),
            "originUrl" to draft.originUrl,
            "sourceLabel" to draft.sourceLabel,
            "tags" to emptyList<String>()
        )
        return ContentShareCandidate(
            title = title,
            content = values,
            source = url?.let { mapOf("owner" to "share", "sourceKey" to it) }
        )
    }
}
