package dev.omniflow.omniflow.content

import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** File-only codec fixture, independent of the removed Room integration tests. */
internal object WorkspaceGroupNoteFixture {
    val id = "550e8400-e29b-41d4-a716-446655440000"
    fun note() = S01LegacyNoteAudit.Note(id, 7, "完整笔记 🧮", "正文\r\n保留换行 🌐", "markdown",
        "user_authored", "full", "https://example.org/note", "明确来源", "",
        1, 8, 4, true, false, 6, null,
        listOf(S01LegacyNoteAudit.Tag("tag-original-id", "数学", "数学", 0)),
        listOf(S01LegacyNoteAudit.Source("browser", "original-owner-key", 3, "remote-v2", "https://example.org/note")),
        emptyList(), emptyList()).let { it.copy(storedBodyHash = ContentContract.sha256(it.body)) }
    fun payload(note: S01LegacyNoteAudit.Note = note()): WorkspaceGroupCandidate.Payload {
        val bundle = S01LegacyNoteContinuityCodec.encode(note)
        return WorkspaceGroupCandidate.prepare(bundle.markdown.toByteArray(Charsets.UTF_8),
            bundle.supplement.toByteArray(Charsets.UTF_8))
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class WorkspaceGroupArchiveTest {
    companion object {
        internal fun archiveWith(name: String, bytes: ByteArray): ByteArray {
            return archiveEntries(listOf(name to bytes))
        }
        internal fun archiveEntries(entries: List<Pair<String, ByteArray>>): ByteArray {
            val output = ByteArrayOutputStream()
            ZipOutputStream(output).use { zip ->
                for ((name, bytes) in entries) {
                    zip.putNextEntry(ZipEntry(name).apply {
                        method = ZipEntry.STORED; size = bytes.size.toLong(); compressedSize = size
                        crc = CRC32().also { it.update(bytes) }.value; time = 0L
                    })
                    zip.write(bytes); zip.closeEntry()
                }
            }
            return output.toByteArray()
        }
    }

    @Test fun realStandardZipRoundTripIsDeterministicAndLossless() {
        val payload = WorkspaceGroupNoteFixture.payload()
        val first = WorkspaceGroupArchive.encode(payload)
        assertEquals('P'.code.toByte(), first[0])
        assertEquals('K'.code.toByte(), first[1])
        val restored = WorkspaceGroupArchive.decode(first)
        assertEquals(payload.note, restored.note)
        assertArrayEquals(payload.markdown, restored.markdown)
        assertArrayEquals(payload.metadata, restored.metadata)
        assertArrayEquals(first, WorkspaceGroupArchive.encode(restored))
    }

    @Test fun zipSlipAbsoluteBackslashAndUnknownEntriesAreRejected() {
        listOf("../note.md", "/note.md", "C:\\note.md", "payload/../note.md", "unknown.json").forEach { path ->
            val error = assertThrows(IllegalArgumentException::class.java) { WorkspaceGroupArchive.decode(archiveWith(path, byteArrayOf(1))) }
            assertEquals("GROUP_ARCHIVE_ENTRY_REJECTED", error.message)
        }
    }

    @Test fun missingMembersTruncatedZipAndTrailingHiddenDataAreRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceGroupArchive.decode(archiveWith("manifest.json", "{}".toByteArray()))
        }
        val original = WorkspaceGroupArchive.encode(WorkspaceGroupNoteFixture.payload())
        assertThrows(IllegalArgumentException::class.java) { WorkspaceGroupArchive.decode(original.dropLast(10).toByteArray()) }
        assertThrows(IllegalArgumentException::class.java) { WorkspaceGroupArchive.decode(original + "hidden second payload".toByteArray()) }
    }

    @Test fun unknownManifestVersionWrongSourceAndExcerptOrRelationsNeverBecomeSupportedCopies() {
        val payload = WorkspaceGroupNoteFixture.payload()
        assertThrows(IllegalArgumentException::class.java) { WorkspaceGroupCandidate.validate(
            WorkspaceGroupProtocol.encode(payload.manifest).replace(WorkspaceGroupProtocol.FORMAT, "omniflow.workspace-group.candidate.v9"),
            payload.markdown, payload.metadata) }
        assertThrows(IllegalArgumentException::class.java) { WorkspaceGroupCandidate.validate(
            WorkspaceGroupProtocol.encode(payload.manifest.copy(source = payload.manifest.source.copy(fingerprintSha256 = "f".repeat(64)))),
            payload.markdown, payload.metadata) }
        val excerpt = WorkspaceGroupNoteFixture.note().copy(sources = listOf(
            S01LegacyNoteAudit.Source("b10_excerpt", "original-excerpt", 2, null, null)))
        assertThrows(IllegalArgumentException::class.java) { WorkspaceGroupNoteFixture.payload(excerpt) }
        val related = WorkspaceGroupNoteFixture.note().copy(outgoing = listOf(S01LegacyNoteAudit.Edge(
            WorkspaceGroupNoteFixture.id, "550e8400-e29b-41d4-a716-446655440001", "references", "note", "note", null, null)))
        assertThrows(IllegalArgumentException::class.java) { WorkspaceGroupNoteFixture.payload(related) }
        assertThrows(IllegalArgumentException::class.java) { WorkspaceGroupCandidate.validate(
            WorkspaceGroupProtocol.encode(payload.manifest.copy(generation = 2, parentCommitSha256 = payload.commitSha256)),
            payload.markdown, payload.metadata) }
    }

    @Test fun duplicateNamesAndValidCrcWithWrongMemberHashesAreRejected() {
        val duplicate = archiveEntries(listOf("note.md" to byteArrayOf(1), "note.xx" to byteArrayOf(2)))
            .toString(Charsets.ISO_8859_1).replace("note.xx", "note.md").toByteArray(Charsets.ISO_8859_1)
        val duplicateError = assertThrows(IllegalArgumentException::class.java) { WorkspaceGroupArchive.decode(duplicate) }
        assertEquals("GROUP_ARCHIVE_ENTRY_REJECTED", duplicateError.message)
        val payload = WorkspaceGroupNoteFixture.payload()
        val changed = payload.markdown.also { it[it.lastIndex] = (it.last() + 1).toByte() }
        val archive = archiveEntries(listOf(
            "manifest.json" to WorkspaceGroupProtocol.encode(payload.manifest).toByteArray(Charsets.UTF_8),
            "note.md" to changed, "legacy-metadata.json" to payload.metadata))
        val hashError = assertThrows(IllegalArgumentException::class.java) { WorkspaceGroupArchive.decode(archive) }
        assertEquals("GROUP_READBACK_HASH_MISMATCH", hashError.message)
    }
}
