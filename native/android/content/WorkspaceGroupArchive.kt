package dev.omniflow.omniflow.content

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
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
