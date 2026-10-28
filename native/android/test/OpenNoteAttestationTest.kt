package dev.omniflow.omniflow.content

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class OpenNoteAttestationTest {
    private val id = "550e8400-e29b-41d4-a716-446655440000"
    private val sha = "a".repeat(64)
    private val record = OpenNoteAttestation.Record(
        id, 3L, "note-$id-migration-r3-${sha.take(12)}.md", sha, "b".repeat(64)
    )
    @Test fun deterministicAttestationCanBeReadWithoutPrivateDatabase() {
        val raw = OpenNoteAttestation.encode(record)
        assertEquals(record, OpenNoteAttestation.decode(raw))
        assertEquals("note-$id-attest-r3-${sha.take(12)}.json",
            OpenNoteAttestation.fileName(record))
    }
    @Test fun rejectMutationToPortableReceipt() {
        val raw = OpenNoteAttestation.encode(record)
        assertThrows(IllegalArgumentException::class.java) {
            OpenNoteAttestation.decode(raw.replace("\"revision\":3", "\"revision\":4"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            OpenNoteAttestation.decode(raw + " ")
        }
        assertThrows(IllegalArgumentException::class.java) {
            OpenNoteAttestation.encode(record.copy(candidateSha256 = "bad"))
        }
    }
}
