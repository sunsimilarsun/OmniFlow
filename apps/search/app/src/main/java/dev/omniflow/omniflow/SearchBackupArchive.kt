package dev.omniflow.omniflow

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONObject

internal object SearchBackupArchive {
    private const val FORMAT = "omniflow.search.archive"
    private const val MANIFEST = "manifest.json"
    private const val MANIFEST_LIMIT = 128 * 1024
    const val MAX_BYTES = 48 * 1024 * 1024
    private val assetPath = Regex("assets/[a-f0-9]{64}\\.png")

    fun write(bundle: SearchBackupStore.Bundle, destination: OutputStream) {
        val contents = JSONArray()
        var expanded = 0L
        forEachFile(bundle) { path, bytes ->
            expanded += bytes.size
            require(expanded <= MAX_BYTES) { "备份超过 48 MiB，请减少分区或图片" }
            contents.put(JSONObject().put("path", path).put("bytes", bytes.size).put("sha256", sha(bytes)))
        }
        val manifest = JSONObject().put("format", FORMAT).put("version", 1)
            .put("createdAt", bundle.createdAt).put("appVersion", bundle.appVersion).put("versionCode", bundle.versionCode)
            .put("sectionCounts", JSONObject(bundle.sections.keys.associateWith(bundle::count)))
            .put("files", contents).toString(2).toByteArray(Charsets.UTF_8)
        require(manifest.size <= MANIFEST_LIMIT && expanded + manifest.size <= MAX_BYTES) { "备份清单或总容量过大" }
        ZipOutputStream(BoundedOutput(destination)).use { zip ->
            fun entry(path: String, bytes: ByteArray) {
                val record = ZipEntry(path).apply { time = bundle.createdAt }
                if (path.startsWith("assets/")) {
                    record.method = ZipEntry.STORED
                    record.size = bytes.size.toLong()
                    record.compressedSize = record.size
                    record.crc = CRC32().apply { update(bytes) }.value
                }
                zip.putNextEntry(record)
                zip.write(bytes)
                zip.closeEntry()
            }
            entry(MANIFEST, manifest)
            forEachFile(bundle, ::entry)
        }
    }

    private inline fun forEachFile(bundle: SearchBackupStore.Bundle, block: (String, ByteArray) -> Unit) {
        bundle.sections.forEach { (key, payload) -> block("sections/$key.json", payload.toByteArray(Charsets.UTF_8)) }
        bundle.assets.forEach { (hash, png) -> block("assets/$hash.png", png) }
    }

    /** Includes ZIP headers and central directory in the size limit. The caller owns the destination. */
    private class BoundedOutput(private val destination: OutputStream) : OutputStream() {
        private var written = 0
        private fun reserve(length: Int) {
            require(length <= MAX_BYTES - written) { "备份文件超过 48 MiB" }
            written += length
        }
        override fun write(value: Int) {
            reserve(1)
            destination.write(value)
        }
        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            reserve(length)
            destination.write(bytes, offset, length)
        }
        override fun close() = destination.flush()
    }

    // SAF streams need not be seekable. The temporary file allows a ZIP central directory check
    // (including truncation) without retaining a second copy of every image in memory.
    fun decode(input: InputStream, directory: File?): SearchBackupStore.Bundle {
        val temp = File.createTempFile("search-restore-", ".zip", directory)
        try {
            temp.outputStream().use { copyBounded(input, it, MAX_BYTES) }
            val entryCount = checkDirectoryBounds(temp)
            return try {
                ZipFile(temp).use { zip ->
                    require(zip.size() == entryCount) { "ZIP 目录条数不符" }
                    read(zip)
                }
            } catch (error: java.util.zip.ZipException) {
                throw IllegalArgumentException("文件不是完整的 OmniFlow Search 原生备份包", error)
            }
        } finally {
            temp.delete()
        }
    }

    // ZipFile indexes the directory in its constructor. Bound its allocation before opening it.
    // Native exports use a single disk, a classic end-of-central-directory record and no comment.
    private fun checkDirectoryBounds(file: File): Int = RandomAccessFile(file, "r").use { input ->
        val length = input.length()
        require(length >= 22) { "备份缺少 ZIP 目录" }
        input.seek(length - 22)
        val tail = ByteArray(22).also(input::readFully)
        val end = ByteBuffer.wrap(tail).order(ByteOrder.LITTLE_ENDIAN)
        require(end.int == 0x06054b50 && end.int == 0) { "需要完整的 Search 原生备份包" }
        val count = end.short.toInt()
        require(count in 2..(1 + SearchBackupStore.titles.size + SearchIconAssets.MAX_ASSETS) &&
            end.short.toInt() == count) { "备份文件数量无效" }
        val size = end.int
        val start = end.int
        require(size in (count * 46)..MANIFEST_LIMIT && start >= 0 &&
            start.toLong() + size == length - 22 && end.short.toInt() == 0) { "ZIP 目录大小无效" }
        count
    }

    private fun read(zip: ZipFile): SearchBackupStore.Bundle {
        val sectionPaths = SearchBackupStore.titles.keys.associateBy { "sections/$it.json" }
        val entries = linkedMapOf<String, ZipEntry>()
        var expanded = 0L
        var imageBytes = 0L
        var imageCount = 0
        for (entry in zip.entries().asSequence()) {
            val path = entry.name
            val limit = when {
                path == MANIFEST -> MANIFEST_LIMIT
                path in sectionPaths -> SearchImportPolicy.MAX_BYTES
                assetPath.matches(path) -> {
                    imageCount++
                    imageBytes += entry.size
                    SearchIconAssets.MAX_PNG_BYTES
                }
                else -> error("备份包含未知文件路径")
            }
            require(!entry.isDirectory && entry.size in 1L..limit.toLong()) { "备份条目大小无效" }
            require(entries.put(path, entry) == null) { "备份包含重复文件" }
            expanded += entry.size
            require(expanded <= MAX_BYTES && imageCount <= SearchIconAssets.MAX_ASSETS &&
                imageBytes <= SearchIconAssets.MAX_TOTAL_BYTES) { "备份展开后超过大小上限" }
        }
        fun bytes(entry: ZipEntry): ByteArray {
            val output = ByteArrayOutputStream(entry.size.toInt())
            zip.getInputStream(entry).use { copyBounded(it, output, entry.size.toInt()) }
            require(output.size().toLong() == entry.size) { "备份条目不完整" }
            return output.toByteArray().also { bytes ->
                require(CRC32().apply { update(bytes) }.value == entry.crc) { "ZIP 条目校验失败" }
            }
        }
        val root = JSONObject(text(bytes(requireNotNull(entries.remove(MANIFEST)) { "缺少备份清单" })))
        require(root.keys().asSequence().toSet() == setOf("format", "version", "createdAt", "appVersion", "versionCode", "sectionCounts", "files") &&
            root.get("format") == FORMAT && root.get("version") == 1) { "不支持此原生备份格式" }
        val created = SearchValuePolicy.nonNegativeLong(root.get("createdAt"), "备份时间")
        val appVersion = SearchValuePolicy.text(root.get("appVersion"), "应用版本", 80)
        val versionCode = root.get("versionCode")
        require(versionCode is Int && versionCode > 0) { "应用版本号无效" }
        val sections = linkedMapOf<String, String>()
        val assets = linkedMapOf<String, ByteArray>()
        val files = root.getJSONArray("files")
        require(files.length() == entries.size) { "清单与备份文件数量不符" }
        for (index in 0 until files.length()) {
            val row = files.getJSONObject(index)
            require(row.keys().asSequence().toSet() == setOf("path", "bytes", "sha256")) { "清单文件字段无效" }
            val path = row.get("path") as? String ?: error("清单路径无效")
            val entry = requireNotNull(entries.remove(path)) { "清单含重复或缺失的文件" }
            require(row.get("bytes") == entry.size.toInt()) { "清单与文件大小不符" }
            val content = bytes(entry)
            val hash = sha(content)
            require(row.get("sha256") == hash) { "备份文件校验失败" }
            val section = sectionPaths[path]
            if (section == null) {
                require(path == "assets/$hash.png") { "备份图片身份不符" }
                assets[hash] = content
            } else {
                sections[section] = text(content)
            }
        }
        require(sections.isNotEmpty() && entries.isEmpty()) { "缺少配置分区或清单不完整" }
        val bundle = SearchBackupStore.Bundle(sections, assets, created, appVersion, versionCode)
        val counts = root.getJSONObject("sectionCounts")
        require(counts.keys().asSequence().toSet() == sections.keys &&
            sections.keys.all { counts.get(it) == bundle.count(it) }) { "清单与分区项目数不符" }
        return bundle
    }

    private fun text(bytes: ByteArray): String =
        Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString().also { SearchImportPolicy.checkShape(it) }

    private fun sha(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }

    private fun copyBounded(input: InputStream, output: OutputStream, limit: Int) {
        val buffer = ByteArray(8192)
        var total = 0
        while (true) {
            if (Thread.currentThread().isInterrupted) throw java.util.concurrent.CancellationException()
            val count = input.read(buffer)
            if (count < 0) return
            require(count > 0) { "读取备份时未返回数据" }
            total += count
            require(total <= limit) { "备份数据超过大小上限" }
            output.write(buffer, 0, count)
        }
    }
}
