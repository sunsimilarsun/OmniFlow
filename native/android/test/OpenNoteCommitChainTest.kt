package dev.omniflow.omniflow.content

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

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
    @Test fun noteCandidateVersion257ContinuesWithoutRewritingOriginalHistory() {
        val old = mutableListOf<OpenNoteCommitChain.FileRecord>()
        var prior: OpenNoteCommitChain.Head? = null
        for (revision in 1L..256L) {
            val entry = OpenNoteCommitChain.next(id, prior, revision,
                "note-" + id + "-migration-r" + revision + "-" + a.take(12) + ".md",
                a, b)
            val record = OpenNoteCommitChain.FileRecord(
                OpenNoteCommitChain.fileName(entry),
                OpenNoteCommitChain.encode(entry))
            prior = OpenNoteCommitChain.decode(record)
            old.add(record)
        }
        val base = OpenNoteCommitChain.resolve(id, old)!!
        assertEquals(256L, base.entry.generation)
        val next = OpenNoteCommitChain.next(id, base, 257L,
            "note-" + id + "-migration-r257-" + c.take(12) + ".md", c, b)
        assertEquals(257L, next.generation)
        assertEquals(base.sha256, next.parentCommitSha256)
        val newFile = OpenNoteCommitChain.FileRecord(
            OpenNoteCommitChain.fileName(next), OpenNoteCommitChain.encode(next))
        val head = OpenNoteCommitChain.resolveOverflow(
            id, 1, base, listOf(newFile))
        assertEquals(257L, head!!.entry.generation)
        assertEquals(256, old.size)
        assertEquals(old.last().name, base.fileName)
    }

    @Test fun noteArchiveOverflowRejectsBrokenParentAndFork() {
        var prior: OpenNoteCommitChain.Head? = null
        for (revision in 1L..256L) {
            val e = OpenNoteCommitChain.next(id, prior, revision,
                "note-" + id + "-migration-r" + revision + "-" + a.take(12) + ".md",
                a, b)
            prior = OpenNoteCommitChain.decode(OpenNoteCommitChain.FileRecord(
                OpenNoteCommitChain.fileName(e), OpenNoteCommitChain.encode(e)))
        }
        val base = prior!!
        val entry = OpenNoteCommitChain.next(id, base, 257L,
            "note-" + id + "-migration-r257-" + c.take(12) + ".md", c, b)
        val file = OpenNoteCommitChain.FileRecord(
            OpenNoteCommitChain.fileName(entry), OpenNoteCommitChain.encode(entry))
        assertThrows(IllegalArgumentException::class.java) {
            OpenNoteCommitChain.resolveOverflow(id, 1, base, listOf(file, file))
        }
        assertThrows(IllegalArgumentException::class.java) {
            OpenNoteCommitChain.resolveOverflow(id, 2, base, listOf(file))
        }
        assertThrows(IllegalArgumentException::class.java) {
            OpenNoteCommitChain.resolveOverflow(id, 1, base,
                listOf(file.copy(body = file.body + " ")))
        }
    }

}
