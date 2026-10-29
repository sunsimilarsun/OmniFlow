package dev.omniflow.omniflow.content

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Pure ZIP-codec policy tests; no Android SAF/Provider assumptions. */
internal class FreshNotesBackupArchiveTest {
    private val id = "550e8400-e29b-41d4-a716-446655440301"
    private val mdName = "note-$id-v1-" + "a".repeat(12) + ".md"
    private val headName = "note-$id-primary-g1-" + "b".repeat(16) + ".json"

    @Test fun canonicalBackupIsDeterministicAndLossless() {
        val members = linkedMapOf(
            headName to """{"format":"illustrative","kind":"commit"}""".toByteArray(),
            mdName to "---\ntitle: \"笔记\"\n---\n\n函数与导数".toByteArray()
        )
        val first = FreshNotesBackupArchive.encode(members)
        val second = FreshNotesBackupArchive.encode(members.toList().reversed().toMap())
        assertArrayEquals(first, second)
        val decoded = FreshNotesBackupArchive.decode(first)
        assertEquals(members.keys, decoded.keys.toSet())
        for ((name, bytes) in members) assertArrayEquals(bytes, decoded[name])
    }

    @Test fun credentialBearingMarkdownIsNeverIncluded() {
        val raw = "---\norigin_url: \"https://site.test/?access_token=secret12345\"\n---\n"
        try {
            FreshNotesBackupArchive.encode(mapOf(mdName to raw.toByteArray()))
            fail("The token-bearing note must not be exported")
        } catch (expected: IllegalArgumentException) {
            assertEquals("FRESH_BACKUP_POSSIBLE_CREDENTIAL", expected.message)
        }
    }

    @Test fun zipSlipAndForeignMembersAreRejectedWithoutExtraction() {
        val payload = "x".toByteArray()
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            val entry = ZipEntry("Notes/Fresh/../secrets.txt").apply {
                method = ZipEntry.STORED
                size = payload.size.toLong()
                compressedSize = size
                crc = CRC32().also { it.update(payload) }.value
                time = 0L
            }
            zip.putNextEntry(entry)
            zip.write(payload)
            zip.closeEntry()
        }
        try {
            FreshNotesBackupArchive.decode(output.toByteArray())
            fail("Unsafe ZIP path must be rejected")
        } catch (expected: IllegalArgumentException) {
            assertEquals("FRESH_BACKUP_INVALID_ENTRY", expected.message)
        }
    }

    @Test fun invalidMetadataOrCorruptBytesFailClosed() {
        val archive = FreshNotesBackupArchive.encode(mapOf(mdName to "plain body".toByteArray()))
        val mutated = archive.copyOf()
        mutated[mutated.size / 2] = (mutated[mutated.size / 2].toInt() xor 1).toByte()
        try {
            FreshNotesBackupArchive.decode(mutated)
            fail("Damaged ZIP must not verify")
        } catch (_: IllegalArgumentException) { /* expected */ }
        try {
            FreshNotesBackupArchive.encode(mapOf("../escape.md" to "x".toByteArray()))
            fail("Invalid name must not enter ZIP")
        } catch (expected: IllegalArgumentException) {
            assertEquals("FRESH_BACKUP_INVALID_NAME", expected.message)
        }
    }
}
