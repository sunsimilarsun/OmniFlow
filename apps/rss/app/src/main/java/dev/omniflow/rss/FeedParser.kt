package dev.omniflow.rss

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.StringReader
import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.util.Locale
import javax.xml.parsers.ParserConfigurationException
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler

/** Only these bundled sources can be opened. No URI supplied by a feed is dereferenced. */
enum class Source(val code: String, val asset: String) {
    COAST("coast", "feeds/coast.rss"),
    CITY("city", "feeds/city.atom"),
}

data class Article(
    val key: String,
    val source: Source,
    val publication: String,
    val title: String,
    val summary: String,
    val body: String,
    val publishedAt: Long?,
    val address: String?,
)

data class Subscription(val source: Source, val title: String, val format: String, val items: List<Article>)

class FeedException(val problem: Problem) : SAXException(problem.name) {
    enum class Problem { BLOCKED, LIMIT, MALFORMED, UNSUPPORTED, INCOMPLETE, UNAVAILABLE }
}

/** A bounded UTF-8 / plain-text subset of RSS 2.0 and Atom 1.0 for local fixtures. */
object FeedParser {
    private const val ATOM = "http://www.w3.org/2005/Atom"
    private const val CONTENT = "http://purl.org/rss/1.0/modules/content/"
    private const val MAX_BYTES = 96 * 1024
    private const val MAX_NODES = 1024
    private const val MAX_DEPTH = 16
    private const val MAX_ITEMS = 64
    private val declarations = Regex("<!(?!--|\\[CDATA\\[)")
    private val spaces = Regex("\\s+")

    fun parse(source: Source, input: InputStream): Subscription {
        val root = try {
            val xml = readBounded(input)
            // Reject declarations before native parsing, including internal entities and external DTDs.
            if (declarations.containsMatchIn(xml)) fail(FeedException.Problem.BLOCKED)
            val handler = TreeHandler()
            val factory = SAXParserFactory.newInstance().apply {
                isNamespaceAware = true
                isValidating = false
            }
            val reader = factory.newSAXParser().xmlReader
            for (kind in listOf("external-general-entities", "external-parameter-entities")) {
                val name = "http://xml.org/sax/features/$kind"
                reader.setFeature(name, false)
                if (reader.getFeature(name)) fail(FeedException.Problem.BLOCKED)
            }
            reader.entityResolver = handler
            reader.contentHandler = handler
            reader.errorHandler = handler
            // Intentionally provide neither a URL nor a base system ID.
            reader.parse(InputSource(StringReader(xml)))
            handler.root ?: fail(FeedException.Problem.MALFORMED)
        } catch (_: CharacterCodingException) {
            fail(FeedException.Problem.MALFORMED)
        } catch (failure: FeedException) {
            throw failure
        } catch (failure: SAXException) {
            // Preserve an application rejection even when the SAX driver wraps the callback.
            (failure.cause as? FeedException)?.let { throw it }
            fail(FeedException.Problem.MALFORMED)
        } catch (_: ParserConfigurationException) {
            fail(FeedException.Problem.UNAVAILABLE)
        } catch (_: IOException) {
            fail(FeedException.Problem.UNAVAILABLE)
        }

        val atom = root.matches(ATOM, "feed")
        val container = when {
            atom -> root
            root.matches("", "rss") && root.version == "2.0" ->
                root.children.singleOrNull { it.matches("", "channel") }
                    ?: fail(FeedException.Problem.INCOMPLETE)
            else -> fail(FeedException.Problem.UNSUPPORTED)
        }
        val ns = if (atom) ATOM else ""
        val name = container.value(ns, "title").heading()
        val entries = container.children.filter { it.matches(ns, if (atom) "entry" else "item") }
        if (entries.size > MAX_ITEMS) fail(FeedException.Problem.LIMIT)

        val ids = mutableSetOf<String>()
        val items = entries.map { item ->
            val title = item.value(ns, "title").heading()
            val summary = item.value(ns, if (atom) "summary" else "description")
            val body = if (atom) item.value(ATOM, "content") else item.value(CONTENT, "encoded")
            val address = if (atom) {
                item.children.asSequence()
                    .filter { it.matches(ATOM, "link") && it.rel in listOf(null, "", "alternate") }
                    .mapNotNull { displayAddress(it.href) }.firstOrNull()
            } else {
                displayAddress(item.value("", "link"))
            }
            val externalId = item.value(ns, if (atom) "id" else "guid").ifBlank { address.orEmpty() }
            if (externalId.isBlank() || externalId.length > 512 || !ids.add(externalId)) {
                fail(FeedException.Problem.INCOMPLETE)
            }
            val stamp = if (atom) item.value(ns, "published").ifBlank { item.value(ns, "updated") }
                else item.value(ns, "pubDate")
            Article(
                key = "${source.code}:$externalId", source = source, publication = name,
                title = title, summary = summary, body = body,
                publishedAt = parseDate(stamp, atom), address = address,
            )
        }
        return Subscription(source, name, if (atom) "Atom 1.0" else "RSS 2.0", items)
    }

    private fun readBounded(input: InputStream): String {
        val bytes = ByteArrayOutputStream()
        val chunk = ByteArray(4096)
        while (true) {
            val count = input.read(chunk)
            if (count == -1) break
            if (count == 0) fail(FeedException.Problem.UNAVAILABLE)
            if (bytes.size() + count > MAX_BYTES) fail(FeedException.Problem.LIMIT)
            bytes.write(chunk, 0, count)
        }
        return Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes.toByteArray()))
            .toString().removePrefix("\uFEFF")
    }

    private fun String.heading(): String {
        if (isBlank()) fail(FeedException.Problem.INCOMPLETE)
        if (length > 240) fail(FeedException.Problem.LIMIT)
        return replace(spaces, " ")
    }

    private fun displayAddress(raw: String?): String? {
        if (raw.isNullOrBlank() || raw.length > 512) return null
        val uri = try { URI(raw) } catch (_: java.net.URISyntaxException) { return null }
        return raw.takeIf {
            uri.scheme == "https" && uri.host?.endsWith(".example.invalid") == true &&
                uri.rawUserInfo == null && uri.port == -1
        }
    }

    private fun parseDate(stamp: String, atom: Boolean): Long? {
        if (stamp.isBlank() || stamp.length > 80) return null
        val pattern = if (atom) "yyyy-MM-dd'T'HH:mm:ssXXX" else "EEE, dd MMM yyyy HH:mm:ss Z"
        val parser = SimpleDateFormat(pattern, Locale.US).also { it.isLenient = false }
        val position = ParsePosition(0)
        return parser.parse(stamp, position)?.time?.takeIf { position.index == stamp.length }
    }

    private fun fail(reason: FeedException.Problem): Nothing = throw FeedException(reason)

    private class Node(val uri: String, val local: String, attrs: Attributes) {
        val children = mutableListOf<Node>()
        val text = StringBuilder()
        val version: String? = attrs.getValue("", "version")
        val rel: String? = attrs.getValue("", "rel")
        val href: String? = attrs.getValue("", "href")
        val type: String? = attrs.getValue("", "type")
        fun matches(ns: String, name: String) = uri == ns && local == name

        fun value(ns: String, name: String): String {
            val child = children.firstOrNull { it.matches(ns, name) } ?: return ""
            if (child.children.isNotEmpty()) fail(FeedException.Problem.UNSUPPORTED)
            if (ns == ATOM && child.type !in listOf(null, "text", "text/plain")) {
                fail(FeedException.Problem.UNSUPPORTED)
            }
            return child.text.toString().trim()
        }
    }

    private class TreeHandler : DefaultHandler() {
        private val stack = mutableListOf<Node>()
        private var count = 0
        var root: Node? = null
            private set

        override fun startElement(uri: String, local: String, qName: String, attrs: Attributes) {
            if (++count > MAX_NODES || stack.size >= MAX_DEPTH || attrs.length > 24) {
                fail(FeedException.Problem.LIMIT)
            }
            if (uri == "http://www.w3.org/2001/XInclude" ||
                (uri == ATOM && local == "content" && attrs.getValue("", "src") != null)
            ) fail(FeedException.Problem.BLOCKED)
            val node = Node(uri, local, attrs)
            if (stack.isEmpty()) root = node else stack.last().children.add(node)
            stack.add(node)
        }

        override fun characters(chars: CharArray, start: Int, length: Int) {
            val node = stack.lastOrNull() ?: return
            if (node.text.length + length > 16_384) fail(FeedException.Problem.LIMIT)
            node.text.append(chars, start, length)
        }

        override fun endElement(uri: String, local: String, qName: String) {
            stack.removeAt(stack.lastIndex)
        }

        override fun processingInstruction(target: String?, data: String?) = fail(FeedException.Problem.BLOCKED)

        override fun resolveEntity(publicId: String?, systemId: String?): InputSource =
            fail(FeedException.Problem.BLOCKED)
    }
}
