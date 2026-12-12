package dev.omniflow.omniflow

import java.io.StringReader
import java.net.URI
import java.security.MessageDigest
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource

/** RSS-owned, Android-UI-independent models and bounded feed/OPML decoding. */
data class RssSubscription(
    val id: String, val title: String, val endpoint: String,
    val folder: String = "未分类", val refreshMinutes: Int = 30,
    val include: String = "", val exclude: String = "", val kind: String = "rss",
    val metricPath: String = "data.remaining"
)

data class RssArticle(
    val id: String, val sourceId: String, val title: String, val url: String,
    val body: String, val published: String
)

class RssDomainFailure(val code: String) : IllegalArgumentException(code)

object RssDomain {
    private const val MAX_XML = 512 * 1024
    private const val MAX_OPML = 256 * 1024
    private val forbidden = Regex("<!\\s*(?:DOCTYPE|ENTITY)", RegexOption.IGNORE_CASE)
    private val script = Regex("<\\s*(script|style|iframe|object|svg)\\b[^>]*>[\\s\\S]*?<\\s*/\\s*\\1\\s*>",
        RegexOption.IGNORE_CASE)
    private val tags = Regex("<[^>]*>")
    private val whitespace = Regex("\\s+")

    /** No insecure URI, credential-bearing authority, arbitrary port or URL fragment. */
    fun publicHttps(raw: String): URI {
        if (raw.length !in 1..2048 || raw.any { it.code < 32 || it.code == 127 })
            throw RssDomainFailure("INVALID_URL")
        val value = try { URI(raw.trim()).normalize() }
            catch (_: Exception) { throw RssDomainFailure("INVALID_URL") }
        val host = value.host ?: throw RssDomainFailure("INVALID_URL")
        if (!value.scheme.equals("https", true) || value.rawUserInfo != null ||
            value.rawFragment != null || host.isBlank() || value.port !in listOf(-1, 443) ||
            host.equals("localhost", true) ||
            host.endsWith(".local", true) || host.endsWith(".localhost", true) ||
            host.endsWith(".internal", true) || host.indexOf('%') >= 0)
            throw RssDomainFailure("INVALID_URL")
        // Preserve the exact encoded path/query while collapsing URI authority
        // case and the HTTPS default port for duplicate-subscription checks.
        val authority = value.rawAuthority.removeSuffix(":443").lowercase()
        val tail = value.rawPath.orEmpty() +
            (value.rawQuery?.let { "?" + it } ?: "")
        return URI("https://" + authority + tail)
    }

    fun source(input: RssSubscription): RssSubscription {
        val uri = publicHttps(input.endpoint)
        if (input.id.length !in 1..96 || !input.id.matches(Regex("[A-Za-z0-9_-]+")) ||
            input.title.isBlank() || input.title.length > 100 ||
            input.folder.length > 40 || input.include.length > 120 ||
            input.exclude.length > 120 || input.refreshMinutes !in setOf(0, 15, 30, 60) ||
            input.kind !in setOf("rss", "api") ||
            input.metricPath.length !in 1..120 ||
            !input.metricPath.matches(Regex("[A-Za-z0-9_.]+")))
            throw RssDomainFailure("INVALID_SOURCE")
        return input.copy(endpoint = uri.toASCIIString(), title = input.title.trim(),
            folder = input.folder.trim().ifBlank { "未分类" })
    }

    fun identity(endpoint: String): String {
        val hash = MessageDigest.getInstance("SHA-256").digest(
            publicHttps(endpoint).toASCIIString().toByteArray(Charsets.UTF_8))
        return hash.take(16).joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    fun articleIdentity(sourceId: String, link: String, fallback: String): String {
        val hash = MessageDigest.getInstance("SHA-256").digest(
            "$sourceId\u001f${link.ifBlank { fallback }}".toByteArray(Charsets.UTF_8))
        return hash.take(16).joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    fun cleanHtml(raw: String): String {
        val limited = raw.take(64 * 1024)
        return whitespace.replace(tags.replace(script.replace(limited, " "), " "), " ")
            .replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">")
            .replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&")
            .trim().take(12 * 1024)
    }

    private fun parseXml(xml: String, limit: Int): Element {
        val normalized = xml.removePrefix("\uFEFF")
        if (normalized.toByteArray(Charsets.UTF_8).size > limit ||
            forbidden.containsMatchIn(normalized))
            throw RssDomainFailure("XML_UNSAFE_OR_TOO_LARGE")
        try {
            val factory = DocumentBuilderFactory.newInstance()
            factory.isNamespaceAware = true
            factory.isXIncludeAware = false
            factory.setExpandEntityReferences(false)
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false)
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false)
            factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
            // Android's XMLConstants omits these JAXP constant fields. Keep the
            // same property URIs and fail closed if the parser rejects them.
            factory.setAttribute("http://javax.xml.XMLConstants/property/accessExternalDTD", "")
            factory.setAttribute("http://javax.xml.XMLConstants/property/accessExternalSchema", "")
            val builder = factory.newDocumentBuilder()
            builder.setEntityResolver { _, _ -> InputSource(StringReader("")) }
            builder.setErrorHandler(object : org.xml.sax.helpers.DefaultHandler() {
                override fun fatalError(error: org.xml.sax.SAXParseException) { throw error }
            })
            return builder.parse(InputSource(StringReader(normalized))).documentElement
        } catch (_: Exception) { throw RssDomainFailure("XML_INVALID_OR_UNSAFE") }
    }

    private fun local(node: Node) = (node.localName ?: node.nodeName.substringAfter(':')).lowercase()
    private fun children(node: Node, name: String): List<Element> {
        val result = ArrayList<Element>()
        val nodes = node.childNodes
        for (i in 0 until nodes.length) {
            val child = nodes.item(i)
            if (child is Element && local(child) == name) result.add(child)
        }
        return result
    }
    private fun first(node: Node, name: String): Element? = children(node, name).firstOrNull()
    private fun text(node: Node, name: String): String =
        first(node, name)?.textContent?.trim().orEmpty()

    fun decodeFeed(source: RssSubscription, xml: String): List<RssArticle> {
        val root = parseXml(xml, MAX_XML)
        val atom = local(root) == "feed"
        val entries = if (atom) children(root, "entry") else {
            if (local(root) != "rss" && local(root) != "rdf") throw RssDomainFailure("FEED_UNSUPPORTED")
            children(first(root, "channel") ?: root, "item")
        }
        val base = publicHttps(source.endpoint)
        val result = ArrayList<RssArticle>()
        for (entry in entries.take(200)) {
            val title = cleanHtml(text(entry, "title")).take(240)
            if (title.isBlank()) continue
            val rawLink = if (atom) {
                val links = children(entry, "link")
                (links.firstOrNull { it.getAttribute("rel").isEmpty() ||
                    it.getAttribute("rel") == "alternate" } ?: links.firstOrNull())
                    ?.getAttribute("href").orEmpty()
            } else text(entry, "link")
            val uri = if (rawLink.isBlank()) null else try {
                publicHttps(base.resolve(rawLink).toASCIIString())
            } catch (_: RssDomainFailure) { null }
            val body = cleanHtml(
                text(entry, "encoded").ifBlank {
                    text(entry, if (atom) "content" else "description")
                }.ifBlank { text(entry, "summary") })
            val published = (text(entry, "pubdate").ifBlank {
                text(entry, "published").ifBlank { text(entry, "updated") }
            }).take(96)
            val id = articleIdentity(source.id, uri?.toASCIIString().orEmpty(),
                text(entry, "guid").ifBlank { title + published })
            val haystack = "$title $body".lowercase()
            if (source.include.isNotBlank() &&
                source.include.split(',').map { it.trim().lowercase() }
                    .filter { it.isNotBlank() }.none { it in haystack }) continue
            if (source.exclude.split(',').map { it.trim().lowercase() }
                    .filter { it.isNotBlank() }.any { it in haystack }) continue
            result.add(RssArticle(id, source.id, title, uri?.toASCIIString().orEmpty(),
                body, published))
        }
        return result.distinctBy { it.id }.take(120)
    }

    fun decodeOpml(xml: String): List<RssSubscription> {
        val root = parseXml(xml, MAX_OPML)
        if (local(root) != "opml") throw RssDomainFailure("OPML_INVALID")
        val body = first(root, "body") ?: throw RssDomainFailure("OPML_INVALID")
        val output = ArrayList<RssSubscription>()
        val seen = HashSet<String>()
        var outlines = 0
        fun visit(node: Node, folder: String, depth: Int) {
            if (depth > 12) throw RssDomainFailure("OPML_TOO_DEEP")
            for (item in children(node, "outline")) {
                if (++outlines > 400) throw RssDomainFailure("OPML_TOO_MANY")
                val endpoint = item.getAttribute("xmlUrl").trim()
                val label = item.getAttribute("title").ifBlank {
                    item.getAttribute("text") }.trim()
                if (endpoint.isEmpty()) {
                    visit(item, label.take(40).ifBlank { folder }, depth + 1)
                } else {
                    val uri = try { publicHttps(endpoint) }
                        catch (_: RssDomainFailure) { continue }
                    if (seen.add(uri.toASCIIString())) {
                        if (output.size >= 200) throw RssDomainFailure("OPML_TOO_MANY")
                        output.add(source(RssSubscription(
                            id = identity(uri.toASCIIString()),
                            title = label.take(100).ifBlank { uri.host },
                            endpoint = uri.toASCIIString(), folder = folder.take(40))))
                    }
                }
            }
        }
        visit(body, "未分类", 0)
        return output
    }

    private fun escaped(raw: String): String =
        raw.replace("&", "&amp;").replace("\"", "&quot;")
            .replace("<", "&lt;").replace(">", "&gt;")

    fun encodeOpml(sources: Iterable<RssSubscription>): String {
        // OPML is a shareable file. Never export secret-bearing query URLs:
        // truncating a signed query would create a misleading broken subscription.
        val groups = sources.filter { it.kind == "rss" &&
            runCatching { publicHttps(it.endpoint).rawQuery == null }.getOrDefault(false)
        }.groupBy { it.folder }
        return buildString {
            append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
            append("<opml version=\"2.0\"><head><title>OmniFlow RSS</title></head><body>")
            for ((folder, records) in groups) {
                append("<outline text=\"").append(escaped(folder)).append("\">")
                for (item in records) {
                    append("<outline type=\"rss\" title=\"").append(escaped(item.title))
                        .append("\" xmlUrl=\"").append(escaped(item.endpoint)).append("\"/>")
                }
                append("</outline>")
            }
            append("</body></opml>")
        }
    }
}
