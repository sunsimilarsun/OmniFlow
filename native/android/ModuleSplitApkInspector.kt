package dev.omniflow.omniflow

import java.io.File
import java.util.zip.ZipFile

/** Reads the compiled APK manifest; does NOT verify the APK's cryptographic signature.
 * PackageInstaller verifies actual signing certificates against the installed base.
 */
object ModuleSplitApkInspector {
    private const val MAX_MANIFEST = 1024 * 1024
    private const val NO_INDEX = -1
    data class Identity(val packageName: String, val splitName: String?, val versionCode: Long)

    fun read(apk: File): Identity {
        require(apk.isFile && apk.length() in 1..ModuleSplitInstallPolicy.MAX_APK_BYTES) {
            "Invalid or oversized APK"
        }
        ZipFile(apk).use { archive ->
            val entries = archive.entries().asSequence().filter { it.name == "AndroidManifest.xml" }.toList()
            require(entries.size == 1 && !entries[0].isDirectory) { "APK manifest missing or duplicate" }
            val entry = entries.single()
            require(entry.size in 1..MAX_MANIFEST.toLong()) { "Oversized manifest" }
            val bytes = archive.getInputStream(entry).use { stream ->
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val n = stream.read(buffer)
                    if (n < 0) break
                    require(output.size() + n <= MAX_MANIFEST) { "Oversized manifest" }
                    output.write(buffer, 0, n)
                }
                output.toByteArray()
            }
            return parse(bytes)
        }
    }

    /** Limited AXML parsing: only the first root <manifest> and its attributes. */
    fun parse(data: ByteArray): Identity {
        val b = Bits(data)
        require(data.size >= 8 && b.u16(0) == 0x0003 && b.u16(2) == 8 &&
            b.u32(4) == data.size.toLong()) { "Not a compiled Android manifest" }
        var offset = 8
        var strings: List<String>? = null
        var chunks = 0
        while (offset < data.size) {
            require(++chunks <= 256) { "Too many manifest chunks" }
            val type = b.u16(offset)
            val header = b.u16(offset + 2)
            val length = b.int32(offset + 4)
            require(header >= 8 && length >= header && offset.toLong() + length <= data.size) {
                "Invalid manifest chunk"
            }
            when (type) {
                0x0001 -> {
                    require(strings == null) { "Duplicate string pool" }
                    strings = readStrings(b, offset, header, length)
                }
                0x0102 -> {
                    val values = strings ?: error("Missing manifest strings")
                    require(header >= 16 && length >= 36) { "Invalid XML start element" }
                    val tag = values.value(b.int32(offset + 20))
                    require(tag == "manifest") { "APK must start with manifest" }
                    val attrStart = b.u16(offset + 24)
                    val attrSize = b.u16(offset + 26)
                    val attrCount = b.u16(offset + 28)
                    require(attrSize >= 20 && attrCount in 1..64) { "Invalid manifest attributes" }
                    val start = offset.toLong() + 16 + attrStart
                    require(start >= offset + header &&
                        start + attrCount.toLong() * attrSize <= offset.toLong() + length) {
                        "Malformed attributes"
                    }
                    val attrs = linkedMapOf<String, String>()
                    for (i in 0 until attrCount) {
                        val at = (start + i.toLong() * attrSize).toInt()
                        val ns = values.valueOrNull(b.int32(at))
                        val name = values.value(b.int32(at + 4))
                        val raw = b.int32(at + 8)
                        val valueType = b.u8(at + 15)
                        val typed = b.int32(at + 16)
                        val value = when {
                            raw != NO_INDEX -> values.value(raw)
                            valueType == 0x03 -> values.value(typed)
                            valueType == 0x10 || valueType == 0x11 ->
                                (typed.toLong() and 0xffffffffL).toString()
                            else -> continue
                        }
                        val key = if (ns == "http://schemas.android.com/apk/res/android")
                            "android:$name" else if (ns == null) name else continue
                        require(attrs.put(key, value) == null) { "Duplicate manifest attribute" }
                    }
                    val pkg = attrs["package"].orEmpty()
                    val split = attrs["split"]?.takeIf { it.isNotEmpty() }
                    val low = attrs["android:versionCode"]?.toLongOrNull()
                    val high = attrs["android:versionCodeMajor"]?.toLongOrNull() ?: 0L
                    require(pkg.length in 1..255 && pkg.all {
                        it.isLetterOrDigit() || it == '_' || it == '.'
                    } && low != null && low in 1..0xffffffffL && high in 0..0x7fffffffL &&
                        split != null && split.length in 1..64 &&
                        split.all { it.isLetterOrDigit() || it == '_' }) {
                        "Invalid split manifest identity"
                    }
                    return Identity(pkg, split, (high shl 32) or low)
                }
            }
            offset += length
        }
        error("Manifest root missing")
    }

    private fun readStrings(b: Bits, offset: Int, header: Int, length: Int): List<String> {
        require(header >= 28) { "Short string pool" }
        val count = b.int32(offset + 8)
        val flags = b.int32(offset + 16)
        val start = b.int32(offset + 20)
        require(count in 1..4096 && start >= header && header.toLong() + count * 4L <= length &&
            start < length) { "Invalid string pool" }
        val utf8 = (flags and 0x100) != 0
        return List(count) { n ->
            val relative = b.int32(offset + header + n * 4)
            require(relative >= 0 && start.toLong() + relative < length) { "Invalid string offset" }
            val at = offset + start + relative
            if (utf8) {
                val (_, a) = b.length8(at)
                val (bytes, next) = b.length8(a)
                require(bytes in 0..8192 && next.toLong() + bytes + 1 <= offset.toLong() + length &&
                    b.u8(next + bytes) == 0) { "Invalid UTF8 string" }
                String(b.data, next, bytes, Charsets.UTF_8)
            } else {
                val (units, next) = b.length16(at)
                val bytes = units.toLong() * 2L
                require(bytes <= 8192 && next.toLong() + bytes + 2 <= offset.toLong() + length &&
                    b.u16(next + bytes.toInt()) == 0) { "Invalid UTF16 string" }
                String(b.data, next, bytes.toInt(), Charsets.UTF_16LE)
            }
        }
    }

    private fun List<String>.value(index: Int): String =
        getOrNull(index) ?: throw IllegalArgumentException("Invalid manifest string reference")
    private fun List<String>.valueOrNull(index: Int): String? =
        if (index == NO_INDEX) null else value(index)

    private class Bits(val data: ByteArray) {
        fun u8(at: Int): Int {
            require(at in data.indices) { "Truncated manifest" }
            return data[at].toInt() and 0xff
        }
        fun u16(at: Int): Int = u8(at) or (u8(at + 1) shl 8)
        fun int32(at: Int): Int = u16(at) or (u16(at + 2) shl 16)
        fun u32(at: Int): Long = int32(at).toLong() and 0xffffffffL
        fun length8(at: Int): Pair<Int, Int> {
            val first = u8(at)
            return if (first and 0x80 == 0) first to at + 1 else
                (((first and 0x7f) shl 8) or u8(at + 1)) to at + 2
        }
        fun length16(at: Int): Pair<Int, Int> {
            val first = u16(at)
            return if (first and 0x8000 == 0) first to at + 2 else
                (((first and 0x7fff) shl 16) or u16(at + 2)) to at + 4
        }
    }
}
