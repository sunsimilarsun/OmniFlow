package dev.omniflow.omniflow

import java.net.URI
import java.net.URL
import java.net.IDN
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

/**
 * B1 only: pure, bounded Netscape bookmarks.html codec and import preflight.
 * No SharedPreferences/SAF writes, no WebView, no HTML rendering.
 * An accepted preview is NOT authorization to overwrite existing bookmarks.
 */
internal object BrowserOpenDataBookmarks {
    const val LOGICAL_PATH = "Browser/bookmarks.html"
    private const val MAX_BOOKMARKS = 300
    private const val MAX_BYTES = 2 * 1024 * 1024
    private const val MAX_FOLDER_DEPTH = 8
    private val uuidPattern = Regex(
        """[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"""
    )
    private val attributePattern = Regex(
        """(?i)([a-z][a-z0-9-]*)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+))"""
    )
    private val entityPattern = Regex("""&(#(?:[xX][0-9a-fA-F]+|[0-9]+)|amp|quot|apos|lt|gt|nbsp);""",
        RegexOption.IGNORE_CASE)
    private val sensitiveQueryKey = Regex(
        """(?i)(token|access[_-]?token|refresh[_-]?token|api[_-]?key|client[_-]?secret|secret|password|passwd|authorization|auth|session|sid|signature|sig|x-amz-signature|x-goog-signature|credential|policy|expires|key)"""
    )

    data class Bookmark(
        val id: String,
        val title: String,
        val url: String,
        val folder: List<String> = emptyList(),
        val order: Int = 0,
        val tags: List<String> = emptyList()
    )
    data class Issue(val code: String, val index: Int, val detail: String)
    data class Preview(
        val ready: List<Bookmark>,
        val issues: List<Issue>,
        val unchanged: Int,
        val sourceSha256: String,
        val fatalError: String? = null
    ) {
        val canApply: Boolean get() = fatalError == null && issues.isEmpty() && ready.isNotEmpty()
    }

    fun sha256(text: String): String = MessageDigest.getInstance("SHA-256")
        .digest(text.toByteArray(StandardCharsets.UTF_8))
        .joinToString("") { "%02x".format(it.toInt() and 0xff) }

    /** Existing B08 store has URL/title only; derive ID from URL, not the mutable title/order. */
    fun fromLegacy(url: String, title: String, order: Int): Bookmark =
        Bookmark(stableId(url), title, url, order = order)

    fun stableId(url: String): String = UUID.nameUUIDFromBytes(
        ("omniflow.bookmark.v1\n" + url).toByteArray(StandardCharsets.UTF_8)
    ).toString()

    private fun decodeEntities(value: String): String = entityPattern.replace(value) { found ->
        when (val entity = found.groupValues[1].lowercase(Locale.ROOT)) {
            "amp" -> "&"
            "quot" -> "\""
            "apos" -> "'"
            "lt" -> "<"
            "gt" -> ">"
            "nbsp" -> " "
            else -> {
                val number = runCatching {
                    if (entity.startsWith("#x")) entity.drop(2).toInt(16)
                    else entity.drop(1).toInt()
                }.getOrNull()
                if (number == null || number == 0 || number > 0x10ffff ||
                    number in 0xd800..0xdfff || number < 32 && number !in listOf(9, 10, 13)
                ) "" else String(Character.toChars(number))
            }
        }
    }

    private fun escape(value: String): String = buildString {
        for (char in value) append(when (char) {
            '&' -> "&amp;"
            '<' -> "&lt;"
            '>' -> "&gt;"
            '"' -> "&quot;"
            '\'' -> "&#39;"
            else -> char.toString()
        })
    }

    private fun attributes(tag: String): Map<String, String> {
        val matches = attributePattern.findAll(tag).toList()
        require(matches.map { it.groupValues[1].lowercase(Locale.ROOT) }.distinct().size ==
            matches.size) { "DUPLICATE_ATTRIBUTE" }
        return matches.associate { match ->
            match.groupValues[1].lowercase(Locale.ROOT) to decodeEntities(
                match.groupValues.drop(2).firstOrNull { it.isNotEmpty() }.orEmpty()
            )
        }
    }

    /** Tokenizes HTML without evaluating scripts or interpreting arbitrary DOM. */
    private fun tokens(text: String): Sequence<Pair<Boolean, String>> = sequence {
        var position = 0
        while (position < text.length) {
            if (text.startsWith("<!--", position)) {
                val end = text.indexOf("-->", position + 4)
                require(end >= 0) { "HTML_COMMENT_UNCLOSED" }
                position = end + 3
                continue
            }
            if (text[position] != '<') {
                val next = text.indexOf('<', position).let { if (it < 0) text.length else it }
                yield(false to text.substring(position, next))
                position = next
                continue
            }
            var end = position + 1
            var quote: Char? = null
            while (end < text.length) {
                val char = text[end]
                if (quote != null) {
                    if (char == quote) quote = null
                } else if (char == '\'' || char == '"') {
                    quote = char
                } else if (char == '>') {
                    break
                }
                end++
            }
            require(end < text.length) { "HTML_TAG_UNCLOSED" }
            yield(true to text.substring(position, end + 1))
            position = end + 1
        }
    }

    private fun urlError(raw: String): String? {
        if (raw.isBlank() || raw.length > 16384 ||
            raw.any { it.isWhitespace() || it.isISOControl() }) return "INVALID_URL"
        if ('\\' in raw) return "INVALID_URL"
        // java.net.URI.host is null for an otherwise valid Unicode IDN.
        // URL + STD3 IDN validation accepts Chinese domains without relaxing
        // the HTTP(S), credential or port boundaries.
        val uri = runCatching { URI(raw) }.getOrNull()
        val url = try { URL(raw) } catch (_: Exception) { return "INVALID_URL" }
        val scheme = url.protocol.lowercase(Locale.ROOT)
        val authority = raw.substringAfter("://", "").substringBefore('/')
            .substringBefore('?').substringBefore('#')
        val host = url.host
        val asciiHost = runCatching {
            if (uri?.host?.contains(':') == true) uri.host
            else IDN.toASCII(host, IDN.USE_STD3_ASCII_RULES)
        }.getOrNull()
        if (scheme !in setOf("https", "http") || host.isBlank() ||
            asciiHost.isNullOrBlank() || '@' in authority ||
            uri?.rawUserInfo != null || url.port == 0 || url.port > 65535 ||
            uri?.isOpaque == true) return "UNSAFE_SCHEME"
        val sensitive = url.query.orEmpty().split('&', ';').any { item ->
            val rawKey = item.substringBefore('=')
            val key = runCatching {
                URLDecoder.decode(rawKey, StandardCharsets.UTF_8.name())
            }.getOrDefault(rawKey)
            sensitiveQueryKey.matches(key)
        }
        if (sensitive || Regex("""(?i)(token|signature|secret|password|credential)=""")
                .containsMatchIn(url.ref.orEmpty())) return "SENSITIVE_URL"
        return null
    }

    private fun validate(item: Bookmark): String? {
        if (!uuidPattern.matches(item.id)) return "INVALID_ID"
        urlError(item.url)?.let { return it }
        // Legacy BrowserBookmarkStore permits untitled bookmarks. The empty
        // string is a real value and must not be invented/replaced on migration.
        if (item.title.length > 300 ||
            item.title.any { it.isISOControl() }) return "INVALID_TITLE"
        if (item.order < 0 || item.folder.size > MAX_FOLDER_DEPTH ||
            item.folder.any { it.isBlank() || it.length > 120 ||
                it.any { char -> char.isISOControl() } }) return "INVALID_FOLDER"
        if (item.tags.size > 12 || item.tags.distinct().size != item.tags.size ||
            item.tags.any { it.isBlank() || it.length > 40 ||
                it.any { char -> char.isISOControl() } }) return "INVALID_TAGS"
        return null
    }

    /**
     * Strictly serializes a validated snapshot. Repeated folder headers preserve
     * a global order even when records alternate between folders.
     */
    fun encode(items: List<Bookmark>): String {
        require(items.size <= MAX_BOOKMARKS) { "BOOKMARK_LIMIT" }
        require(items.map { it.id }.distinct().size == items.size) { "DUPLICATE_ID" }
        require(items.map { it.url }.distinct().size == items.size) { "DUPLICATE_URL" }
        require(items.map { it.order }.distinct().size == items.size) { "DUPLICATE_ORDER" }
        items.forEach { require(validate(it) == null) { "BOOKMARK_" + validate(it) } }
        val result = StringBuilder(
            "<!DOCTYPE NETSCAPE-Bookmark-file-1>\n" +
            "<META HTTP-EQUIV=\"Content-Type\" CONTENT=\"text/html; charset=UTF-8\">\n" +
            "<TITLE>OmniFlow Bookmarks</TITLE>\n<H1>Bookmarks</H1>\n<DL><p>\n"
        )
        var folders = emptyList<String>()
        for (item in items.sortedBy { it.order }) {
            val shared = folders.zip(item.folder).takeWhile { it.first == it.second }.size
            repeat(folders.size - shared) { result.append("</DL><p>\n") }
            for (name in item.folder.drop(shared)) {
                result.append("<DT><H3>").append(escape(name)).append("</H3>\n<DL><p>\n")
            }
            result.append("<DT><A HREF=\"").append(escape(item.url))
                .append("\" DATA-OMNIFLOW-ID=\"").append(escape(item.id))
                .append("\" DATA-OMNIFLOW-ORDER=\"").append(item.order)
                .append("\" DATA-OMNIFLOW-TAGS=\"")
                .append(escape(item.tags.joinToString("|") {
                    URLEncoder.encode(it, StandardCharsets.UTF_8.name())
                }))
                .append("\">").append(escape(item.title)).append("</A>\n")
            folders = item.folder
        }
        repeat(folders.size) { result.append("</DL><p>\n") }
        result.append("</DL><p>\n")
        require(result.toString().toByteArray(StandardCharsets.UTF_8).size <= MAX_BYTES) {
            "BOOKMARK_FILE_TOO_LARGE"
        }
        return result.toString()
    }

    /**
     * Accepts typical Netscape DL/DT/H3/A HTML. Rejected/conflicting records
     * remain in issues, never merged, renamed or written automatically.
     */
    fun preview(html: String, existing: List<Bookmark> = emptyList()): Preview {
        val hash = sha256(html)
        if (html.toByteArray(StandardCharsets.UTF_8).size > MAX_BYTES)
            return Preview(emptyList(), emptyList(), 0, hash, "FILE_TOO_LARGE")
        val found = ArrayList<Bookmark>()
        val issues = ArrayList<Issue>()
        val folders = ArrayList<String>()
        val frames = ArrayList<Boolean>()
        var pendingFolder: String? = null
        var folderTitle: StringBuilder? = null
        var anchorAttrs: Map<String, String>? = null
        var anchorTitle: StringBuilder? = null
        try {
            for ((isTag, value) in tokens(html)) {
                if (!isTag) {
                    val safe = decodeEntities(value)
                    anchorTitle?.append(safe)
                    folderTitle?.append(safe)
                    continue
                }
                val nameMatch = Regex("""^<\s*(/?)\s*([a-zA-Z][a-zA-Z0-9]*)\b""")
                    .find(value) ?: continue
                val closing = nameMatch.groupValues[1] == "/"
                val name = nameMatch.groupValues[2].lowercase(Locale.ROOT)
                require(name !in setOf("script", "iframe", "object", "embed",
                    "style", "svg", "form")) { "ACTIVE_MARKUP" }
                when {
                    name == "h3" && !closing -> folderTitle = StringBuilder()
                    name == "h3" -> {
                        pendingFolder = folderTitle?.toString()?.takeIf { it.isNotEmpty() }
                        folderTitle = null
                    }
                    name == "dl" && !closing -> {
                        val pushed = pendingFolder != null
                        if (pushed) {
                            require(folders.size < MAX_FOLDER_DEPTH) { "FOLDER_DEPTH" }
                            folders.add(pendingFolder!!)
                        }
                        frames.add(pushed)
                        pendingFolder = null
                    }
                    name == "dl" -> {
                        require(frames.isNotEmpty()) { "UNBALANCED_DL" }
                        if (frames.removeAt(frames.lastIndex)) folders.removeAt(folders.lastIndex)
                    }
                    name == "a" && !closing -> {
                        require(anchorAttrs == null) { "NESTED_ANCHOR" }
                        anchorAttrs = attributes(value)
                        anchorTitle = StringBuilder()
                    }
                    name == "a" -> {
                        val attrs = anchorAttrs ?: throw IllegalArgumentException("ORPHAN_ANCHOR")
                        val url = attrs["href"].orEmpty()
                        val orderText = attrs["data-omniflow-order"]
                        val order = if (orderText == null) found.size + issues.size
                            else orderText.toIntOrNull()
                                ?: throw IllegalArgumentException("INVALID_ORDER")
                        val bookmark = Bookmark(
                            id = attrs["data-omniflow-id"] ?: stableId(url),
                            title = anchorTitle.toString(),
                            url = url,
                            folder = folders.toList(),
                            order = order,
                            tags = attrs["data-omniflow-tags"]?.takeIf { it.isNotEmpty() }
                                ?.split('|')?.map {
                                    URLDecoder.decode(it, StandardCharsets.UTF_8.name())
                                } ?: emptyList()
                        )
                        val error = validate(bookmark)
                        if (error != null) issues.add(Issue(error, found.size + issues.size,
                            "已拒绝无效书签；没有覆盖本机收藏"))
                        else found.add(bookmark)
                        anchorAttrs = null
                        anchorTitle = null
                        require(found.size + issues.size <= MAX_BOOKMARKS) { "BOOKMARK_LIMIT" }
                    }
                }
            }
            require(anchorAttrs == null && folderTitle == null && frames.isEmpty()) {
                "INCOMPLETE_HTML"
            }
        } catch (error: IllegalArgumentException) {
            return Preview(emptyList(), issues, 0, hash,
                error.message ?: "BAD_HTML")
        }
        val ready = mutableListOf<Bookmark>()
        val seenIds = HashSet<String>()
        val seenUrls = HashSet<String>()
        val seenOrders = HashSet<Int>()
        val currentIds = existing.associateBy { it.id }
        val currentUrls = existing.associateBy { it.url }
        var unchanged = 0
        for (item in found) {
            val position = ready.size + issues.size + unchanged
            if (!seenIds.add(item.id) || !seenUrls.add(item.url) ||
                !seenOrders.add(item.order)) {
                issues.add(Issue("DUPLICATE_IMPORT", position, "文件中存在重复 ID、URL 或顺序"))
                continue
            }
            val collision = currentIds[item.id] ?: currentUrls[item.url]
            if (collision != null) {
                if (collision == item) unchanged++
                else issues.add(Issue("EXISTING_CONFLICT", position,
                    "与原收藏身份或网址冲突，禁止同名覆盖"))
            } else ready.add(item)
        }
        return Preview(ready, issues, unchanged, hash)
    }

    /** Re-check the current bytes before any future B2 write; no timestamp-based wins. */
    fun revisionMatches(expectedSha256: String, actualText: String): Boolean =
        expectedSha256.matches(Regex("[a-f0-9]{64}")) && sha256(actualText) == expectedSha256
}
