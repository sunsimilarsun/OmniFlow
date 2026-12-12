package dev.omniflow.omniflow

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.UriUtil

/** Inspect raw tags before Media3 can discard an unknown encryption method or key format. */
@OptIn(UnstableApi::class)
internal object MediaHlsAes128Policy {
    enum class Kind { MEDIA, MASTER }
    data class Inspection(val kind: Kind, val encrypted: Boolean, val keyUris: Set<String>,
        val childManifestUris: Set<String>, val baseUri: String, val segmentReferences: List<String>) {
        // Retain only bounded raw references. Long base paths must not be copied 20,000 times.
        fun resolvedSegmentUris(): Sequence<String> = segmentReferences.asSequence().map { resolve(baseUri, it) }
    }
    private data class Attribute(val value: String, val quoted: Boolean)
    const val MAX_AES_MANIFEST_BYTES = 2 * 1024 * 1024
    const val MAX_AES_SEGMENTS = 20_000
    const val MAX_AES_KEYS = 256
    private const val MAX_CHILD_MANIFESTS = 64
    private val hexIv = Regex("0[xX][0-9a-fA-F]{1,32}")
    private val attributeName = Regex("[A-Z0-9-]+")
    private val integer = Regex("[0-9]+")

    fun inspect(manifestUrl: String, text: String): Inspection {
        val base = MediaSourcePolicy.safeHttpUrl(manifestUrl) ?: invalid()
        val lines = text.removePrefix("\uFEFF").lineSequence().map(String::trim).filter(String::isNotEmpty)
        if (lines.firstOrNull() != "#EXTM3U") invalid()
        var master = false
        var awaitVariant = false
        var ended = false
        var sawEnd = false
        var sequence = 0L
        var sawSequence = false
        var pendingDuration: Double? = null
        var segments = 0
        var duration = 0.0
        var activeKey: String? = null
        var sawAes = false
        var sawLayoutRestriction = false
        var malformedStructure = false
        val keys = linkedSetOf<String>()
        val children = linkedSetOf<String>()
        val segmentReferences = arrayListOf<String>()
        fun addChild(value: String) {
            children += resolve(base, value)
            if (children.size > MAX_CHILD_MANIFESTS) layout()
        }
        for (line in lines.drop(1)) {
            if (line.any { it.code < 32 || it.code == 127 }) invalid()
            when {
                line.startsWith("#EXT-X-SESSION-KEY") -> unsupported()
                line.startsWith("#EXT-X-KEY:") -> {
                    val attributes = attributes(line.substringAfter(':'))
                    if (attributes.keys.any { it !in setOf("METHOD", "URI", "IV", "KEYFORMAT", "KEYFORMATVERSIONS") }) invalid()
                    val method = attributes["METHOD"]?.takeUnless { it.quoted }?.value ?: invalid()
                    when (method) {
                        "NONE" -> {
                            if (attributes.keys != setOf("METHOD")) invalid()
                            activeKey = null
                        }
                        "AES-128" -> {
                            if (!sawAes && (text.toByteArray(Charsets.UTF_8).size > MAX_AES_MANIFEST_BYTES ||
                                    segments > MAX_AES_SEGMENTS)) limit()
                            sawAes = true
                            attributes["KEYFORMAT"]?.let {
                                if (!it.quoted) invalid()
                                if (it.value != "identity") unsupported()
                            }
                            attributes["KEYFORMATVERSIONS"]?.let {
                                if (!it.quoted) invalid()
                                if (it.value != "1") unsupported()
                            }
                            val key = attributes["URI"]?.takeIf { it.quoted && it.value.isNotEmpty() }?.value ?: invalid()
                            activeKey = resolve(base, key)
                            attributes["IV"]?.let { if (it.quoted || !hexIv.matches(it.value)) invalid() }
                        }
                        else -> unsupported()
                    }
                }
                line.startsWith("#EXT-X-KEY") -> invalid()
                line.startsWith("#EXT-X-STREAM-INF:") -> { master = true; awaitVariant = true }
                line.startsWith("#EXT-X-MEDIA:") -> {
                    master = true
                    attributes(line.substringAfter(':'))["URI"]?.let { addChild(it.value) }
                }
                line.startsWith("#EXT-X-I-FRAME-STREAM-INF:") -> {
                    master = true; sawLayoutRestriction = true
                    attributes(line.substringAfter(':'))["URI"]?.let { addChild(it.value) }
                }
                line.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> {
                    val raw = line.substringAfter(':')
                    if (sawSequence || segments != 0 || pendingDuration != null || !integer.matches(raw)) invalid()
                    sequence = raw.toLongOrNull() ?: invalid()
                    sawSequence = true
                }
                line.startsWith("#EXTINF:") -> {
                    if (ended || pendingDuration != null) malformedStructure = true
                    val value = line.substringAfter(':').substringBefore(',').toDoubleOrNull()
                    if (value == null || !value.isFinite() || value < 0) invalid()
                    pendingDuration = value
                }
                line == "#EXT-X-ENDLIST" -> {
                    if (ended || pendingDuration != null) malformedStructure = true
                    ended = true; sawEnd = true
                }
                line.startsWith("#EXT-X-MAP:") || line.startsWith("#EXT-X-BYTERANGE:") ||
                    line.startsWith("#EXT-X-PART") || line.startsWith("#EXT-X-PRELOAD-HINT") ||
                    line.startsWith("#EXT-X-SERVER-CONTROL") || line.startsWith("#EXT-X-SKIP") ||
                    line.startsWith("#EXT-X-RENDITION-REPORT") || line.startsWith("#EXT-X-GAP") ||
                    line.startsWith("#EXT-X-DISCONTINUITY") || line.startsWith("#EXT-X-I-FRAMES-ONLY") -> sawLayoutRestriction = true
                line.startsWith('#') -> Unit
                awaitVariant -> { addChild(line); awaitVariant = false }
                else -> {
                    if (ended || pendingDuration == null) malformedStructure = true
                    resolve(base, line)
                    segmentReferences += line
                    duration += pendingDuration ?: 0.0
                    pendingDuration = null
                    if (sequence > Long.MAX_VALUE - segments) invalid()
                    segments++
                    activeKey?.let(keys::add)
                    if (sawAes && (segments > MAX_AES_SEGMENTS || keys.size > MAX_AES_KEYS)) limit()
                }
            }
        }
        if (sawAes) {
            if (master || sawLayoutRestriction || !sawEnd) layout()
            if (segments == 0 || malformedStructure || pendingDuration != null || awaitVariant ||
                !duration.isFinite() || duration <= 0) invalid()
        }
        return Inspection(if (master) Kind.MASTER else Kind.MEDIA, keys.isNotEmpty(), keys.toSet(),
            children.toSet(), base, segmentReferences.toList())
    }

    private fun resolve(base: String, value: String): String {
        if (value.isBlank() || value.any { it.code <= 32 || it.code == 127 }) invalid()
        val result = try { UriUtil.resolve(base, value) } catch (_: Exception) { invalid() }
        if (MediaSourcePolicy.safeHttpUrl(result) == null ||
            (base.startsWith("https://", true) && !result.startsWith("https://", true))) invalid()
        return result
    }

    private fun attributes(raw: String): Map<String, Attribute> {
        val result = linkedMapOf<String, Attribute>()
        var index = 0
        while (index < raw.length) {
            val equals = raw.indexOf('=', index)
            if (equals < 0) invalid()
            val name = raw.substring(index, equals)
            if (!attributeName.matches(name) || name in result) invalid()
            index = equals + 1
            val quoted = raw.getOrNull(index) == '"'
            val value: String
            if (quoted) {
                val end = raw.indexOf('"', ++index)
                if (end < 0) invalid()
                value = raw.substring(index, end)
                index = end + 1
                if (index < raw.length && raw[index] != ',') invalid()
            } else {
                val end = raw.indexOf(',', index).takeIf { it >= 0 } ?: raw.length
                value = raw.substring(index, end)
                index = end
            }
            if (value.isEmpty() || value.any { it.code < 32 || it.code == 127 }) invalid()
            result[name] = Attribute(value, quoted)
            if (index < raw.length) {
                index++
                if (index == raw.length) invalid()
            }
        }
        return result
    }

    private fun invalid(): Nothing = throw MediaTransferException("AES128_MANIFEST_INVALID")
    private fun layout(): Nothing = throw MediaTransferException("AES128_LAYOUT_UNSUPPORTED")
    private fun unsupported(): Nothing = throw MediaTransferException("ENCRYPTION_UNSUPPORTED")
    private fun limit(): Nothing = throw MediaTransferException("AES128_LIMIT_EXCEEDED")
}
