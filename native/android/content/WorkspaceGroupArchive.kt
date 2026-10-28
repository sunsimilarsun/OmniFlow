package dev.omniflow.omniflow.content

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** Narrow, deterministic standard ZIP for the explicit NOTE pair. Not S03 full-workspace backup. */
internal object WorkspaceGroupArchive {
    const val FORMAT = "omniflow.single-note-candidate-zip.v1"
    const val MAX_ARCHIVE_BYTES = 8 * 1024 * 1024
    private val names = listOf("manifest.json", "note.md", "legacy-metadata.json")

    fun encode(payload: WorkspaceGroupCandidate.Payload): ByteArray {
        val verified = WorkspaceGroupCandidate.validate(WorkspaceGroupProtocol.encode(payload.manifest),
            payload.markdown, payload.metadata)
        val contents = listOf(WorkspaceGroupProtocol.encode(verified.manifest).toByteArray(Charsets.UTF_8),
            verified.markdown, verified.metadata)
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            for (index in names.indices) {
                val content = contents[index]
                val entry = ZipEntry(names[index]).apply {
                    method = ZipEntry.STORED
                    size = content.size.toLong()
                    compressedSize = size
                    crc = CRC32().also { it.update(content) }.value
                    time = 0L
                }
                zip.putNextEntry(entry)
                zip.write(content)
                zip.closeEntry()
            }
        }
        return output.toByteArray().also {
            require(it.size <= MAX_ARCHIVE_BYTES) { "GROUP_ARCHIVE_SIZE_LIMIT" }
        }
    }

    /** Only this version's exact three STORED entries are supported. No paths are extracted to disk. */
    fun decode(archive: ByteArray): WorkspaceGroupCandidate.Payload {
        require(archive.size in 1..MAX_ARCHIVE_BYTES) { "GROUP_ARCHIVE_SIZE_LIMIT" }
        val contents = linkedMapOf<String, ByteArray>()
        try {
            ZipInputStream(ByteArrayInputStream(archive)).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    require(contents.size < names.size && entry.name in names &&
                        !contents.containsKey(entry.name) && !entry.isDirectory &&
                        entry.method == ZipEntry.STORED) { "GROUP_ARCHIVE_ENTRY_REJECTED" }
                    val limit = when (entry.name) {
                        "manifest.json" -> WorkspaceGroupProtocol.MAX_MANIFEST_BYTES
                        "legacy-metadata.json" -> 512 * 1024
                        else -> WorkspaceGroupProtocol.MAX_MEMBER_BYTES.toInt()
                    }
                    require(entry.size in 1..limit.toLong()) { "GROUP_ARCHIVE_ENTRY_SIZE_LIMIT" }
                    val bytes = ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    while (true) {
                        val count = zip.read(buffer)
                        if (count < 0) break
                        require(bytes.size().toLong() + count <= limit) { "GROUP_ARCHIVE_ENTRY_SIZE_LIMIT" }
                        bytes.write(buffer, 0, count)
                    }
                    require(bytes.size().toLong() == entry.size) { "GROUP_ARCHIVE_ENTRY_SIZE_MISMATCH" }
                    contents[entry.name] = bytes.toByteArray()
                    zip.closeEntry() // CRC/integrity validation also occurs before any SAF IO.
                }
            }
        } catch (error: IllegalArgumentException) { throw error }
        catch (_: Exception) { throw IllegalArgumentException("GROUP_INVALID_ARCHIVE") }
        require(contents.keys.toList() == names) { "GROUP_ARCHIVE_MEMBER_SET_MISMATCH" }
        val payload = WorkspaceGroupCandidate.validate(
            WorkspaceGroupCandidate.utf8(contents.getValue("manifest.json")),
            contents.getValue("note.md"), contents.getValue("legacy-metadata.json"))
        // Reject ambiguous central directories, hidden/trailing entries, comments and alternate encodings.
        require(encode(payload).contentEquals(archive)) { "GROUP_ARCHIVE_NON_CANONICAL" }
        return payload
    }
}


/**
 * Canonical, bounded ZIP codec for NEW Notes/Fresh files only.
 * Does not write SAF, does not restore old S01 candidates, and does not
 * export arbitrary Documents paths. The Notes owner calls the sole writer.
 */
internal object FreshNotesBackupArchive {
    const val FORMAT = "omniflow.fresh-notes-backup.v1"
    const val MAX_ARCHIVE_BYTES = 32 * 1024 * 1024
    const val MAX_MEMBER_BYTES = 6 * 1024 * 1024
    const val MAX_ENTRIES = 1800
    private const val MAX_MANIFEST_BYTES = 160 * 1024
    private const val PREFIX = "Notes/Fresh/"
    private const val MANIFEST = "manifest.txt"
    private val id = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"
    private val memberName = Regex("note-" + id +
        "(?:-v[1-9][0-9]*-[0-9a-f]{12}\\.md|-primary-g[1-9][0-9]*-[0-9a-f]{16}\\.json)")
    private val shaPattern = Regex("[0-9a-f]{64}")
    private val possibleCredential = Regex(
        "(?im)^\\s*(?:authorization|cookie|set-cookie|api[-_]?key|access[-_]?token|refresh[-_]?token|client[-_]?secret)\\s*[:=]" +
        "|(?i:bearer\\s+[a-z0-9._~+/=-]{12,})" +
        "|(?i:(?:[?&]|\\b)(?:access_token|refresh_token|api_key|apikey|auth_token|token|signature|x-amz-signature|sig)\\s*=\\s*[^&\\s\"']{4,})"
    )

    private fun digest(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun validated(files: Map<String, ByteArray>): List<Pair<String, ByteArray>> {
        require(files.size <= MAX_ENTRIES) { "FRESH_BACKUP_TOO_MANY_FILES" }
        var total = 0L
        val result = files.toSortedMap().map { (name, bytes) ->
            require(memberName.matches(name)) { "FRESH_BACKUP_INVALID_NAME" }
            val cap = if (name.endsWith(".json")) 4096 else MAX_MEMBER_BYTES
            require(bytes.isNotEmpty() && bytes.size <= cap) { "FRESH_BACKUP_MEMBER_SIZE" }
            total += bytes.size
            require(total <= MAX_ARCHIVE_BYTES) { "FRESH_BACKUP_TOTAL_SIZE" }
            if (name.endsWith(".md")) {
                val content = Charsets.UTF_8.newDecoder()
                    .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                    .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                    .decode(java.nio.ByteBuffer.wrap(bytes)).toString()
                require(!possibleCredential.containsMatchIn(content)) {
                    "FRESH_BACKUP_POSSIBLE_CREDENTIAL"
                }
            }
            name to bytes
        }
        return result
    }

    fun encode(files: Map<String, ByteArray>): ByteArray {
        val entries = validated(files)
        val manifest = buildString {
            append(FORMAT).append('\n')
            append(entries.size).append('\n')
            for ((name, content) in entries) {
                append(name).append('\t').append(digest(content)).append('\n')
            }
        }.toByteArray(Charsets.UTF_8)
        require(manifest.size <= MAX_MANIFEST_BYTES) { "FRESH_BACKUP_MANIFEST_TOO_LARGE" }
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            for ((name, content) in listOf(MANIFEST to manifest) +
                entries.map { (name, bytes) -> PREFIX + name to bytes }) {
                val entry = ZipEntry(name).apply {
                    method = ZipEntry.STORED
                    size = content.size.toLong()
                    compressedSize = size
                    crc = CRC32().also { it.update(content) }.value
                    time = 0L
                }
                zip.putNextEntry(entry)
                zip.write(content)
                zip.closeEntry()
            }
        }
        return output.toByteArray().also {
            require(it.size in 1..MAX_ARCHIVE_BYTES) { "FRESH_BACKUP_ARCHIVE_TOO_LARGE" }
        }
    }

    /** Rejects path escapes, duplicate names, truncated members, appended bytes and changed hashes. */
    fun decode(archive: ByteArray): Map<String, ByteArray> {
        require(archive.size in 1..MAX_ARCHIVE_BYTES) { "FRESH_BACKUP_ARCHIVE_TOO_LARGE" }
        val entries = linkedMapOf<String, ByteArray>()
        var total = 0L
        try {
            ZipInputStream(ByteArrayInputStream(archive)).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    require(entries.size <= MAX_ENTRIES && !entries.containsKey(entry.name) &&
                        !entry.isDirectory && entry.method == ZipEntry.STORED &&
                        (entry.name == MANIFEST || entry.name.startsWith(PREFIX) &&
                            memberName.matches(entry.name.removePrefix(PREFIX)))) {
                        "FRESH_BACKUP_INVALID_ENTRY"
                    }
                    val cap = when {
                        entry.name == MANIFEST -> MAX_MANIFEST_BYTES
                        entry.name.endsWith(".json") -> 4096
                        else -> MAX_MEMBER_BYTES
                    }
                    require(entry.size in 1..cap.toLong()) { "FRESH_BACKUP_MEMBER_SIZE" }
                    val bytes = ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    while (true) {
                        val count = zip.read(buffer)
                        if (count < 0) break
                        total += count
                        require(bytes.size().toLong() + count <= cap &&
                            total <= MAX_ARCHIVE_BYTES) { "FRESH_BACKUP_MEMBER_SIZE" }
                        bytes.write(buffer, 0, count)
                    }
                    require(bytes.size().toLong() == entry.size) { "FRESH_BACKUP_TRUNCATED" }
                    entries[entry.name] = bytes.toByteArray()
                    zip.closeEntry()
                }
            }
        } catch (error: IllegalArgumentException) { throw error }
        catch (_: Exception) { throw IllegalArgumentException("FRESH_BACKUP_BAD_ZIP") }
        val rawManifest = entries.remove(MANIFEST)
            ?: throw IllegalArgumentException("FRESH_BACKUP_NO_MANIFEST")
        val lines = rawManifest.toString(Charsets.UTF_8).split('\n')
        require(lines.size >= 3 && lines[0] == FORMAT &&
            lines[1] == entries.size.toString() && lines.last() == "") {
            "FRESH_BACKUP_INVALID_MANIFEST"
        }
        val result = linkedMapOf<String, ByteArray>()
        for (line in lines.drop(2).dropLast(1)) {
            val parts = line.split('\t')
            require(parts.size == 2 && memberName.matches(parts[0]) &&
                shaPattern.matches(parts[1]) && !result.containsKey(parts[0])) {
                "FRESH_BACKUP_INVALID_MANIFEST"
            }
            val content = entries[PREFIX + parts[0]]
                ?: throw IllegalArgumentException("FRESH_BACKUP_MISSING_MEMBER")
            require(digest(content) == parts[1]) { "FRESH_BACKUP_HASH_MISMATCH" }
            result[parts[0]] = content
        }
        require(result.size == entries.size && result.keys.toList() == result.keys.sorted()) {
            "FRESH_BACKUP_MEMBER_SET_MISMATCH"
        }
        require(encode(result).contentEquals(archive)) { "FRESH_BACKUP_NON_CANONICAL" }
        return result
    }
}
