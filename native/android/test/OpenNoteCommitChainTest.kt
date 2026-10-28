package dev.omniflow.omniflow.content

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class OpenNoteCommitChainTest {
    private val id = "550e8400-e29b-41d4-a716-446655440000"
    private val a = "a".repeat(64)
    private val b = "b".repeat(64)
    private val c = "c".repeat(64)

    private fun initial() = OpenNoteCommitChain.next(id, null, 3,
        "note-$id-migration-r3-${a.take(12)}.md", a, b)

    @Test fun survivesReorderedDirectoryAndLinksFullParentDigest() {
        val first = initial()
        val firstFile = OpenNoteCommitChain.FileRecord(
            OpenNoteCommitChain.fileName(first), OpenNoteCommitChain.encode(first))
        val one = OpenNoteCommitChain.resolve(id, listOf(firstFile))
        assertNotNull(one)
        val second = OpenNoteCommitChain.next(id, one, 4,
            "note-$id-migration-r4-${c.take(12)}.md", c, a)
        val secondFile = OpenNoteCommitChain.FileRecord(
            OpenNoteCommitChain.fileName(second), OpenNoteCommitChain.encode(second))
        val resolved = OpenNoteCommitChain.resolve(id, listOf(secondFile, firstFile))
        assertEquals(2L, resolved?.entry?.generation)
        assertEquals(one?.sha256, resolved?.entry?.parentCommitSha256)
        assertEquals(OpenNoteCommitChain.sha256(second), resolved?.sha256)
    }

    @Test fun rejectsForkBrokenHistoryTamperingOrWrongOwner() {
        val first = initial()
        val original = OpenNoteCommitChain.FileRecord(
            OpenNoteCommitChain.fileName(first), OpenNoteCommitChain.encode(first))
        val one = OpenNoteCommitChain.resolve(id, listOf(original))
        val alternate = first.copy(candidateSha256 = c,
            candidateName = "note-$id-migration-r3-${c.take(12)}.md")
        val fork = OpenNoteCommitChain.FileRecord(
            OpenNoteCommitChain.fileName(alternate), OpenNoteCommitChain.encode(alternate))
        assertThrows(IllegalArgumentException::class.java) {
            OpenNoteCommitChain.resolve(id, listOf(original, fork))
        }
        val child = OpenNoteCommitChain.next(id, one, 4,
            "note-$id-migration-r4-${c.take(12)}.md", c, b)
        val childFile = OpenNoteCommitChain.FileRecord(
            OpenNoteCommitChain.fileName(child), OpenNoteCommitChain.encode(child))
        assertThrows(IllegalArgumentException::class.java) {
            OpenNoteCommitChain.resolve(id, listOf(childFile))
        }
        assertThrows(IllegalArgumentException::class.java) {
            OpenNoteCommitChain.decode(original.copy(body = original.body + " "))
        }
        assertThrows(IllegalArgumentException::class.java) {
            OpenNoteCommitChain.resolve("00000000-0000-0000-0000-000000000000",
                listOf(original))
        }
    }

    @Test fun malformedRevisionAndWrongCandidateCannotAdvance() {
        assertNull(OpenNoteCommitChain.resolve(id, emptyList()))
        assertThrows(IllegalArgumentException::class.java) {
            OpenNoteCommitChain.next(id, null, 0,
                "note-$id-migration-r0-a.md", a, b)
        }
        val first = initial()
        val one = OpenNoteCommitChain.resolve(id, listOf(OpenNoteCommitChain.FileRecord(
            OpenNoteCommitChain.fileName(first), OpenNoteCommitChain.encode(first))))
        assertThrows(IllegalArgumentException::class.java) {
            OpenNoteCommitChain.next(id, one, 3,
                "note-$id-migration-r3-${c.take(12)}.md", c, b)
        }
    }
}
