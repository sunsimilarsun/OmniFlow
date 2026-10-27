package dev.omniflow.omniflow.content

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenNoteMigrationPolicyTest {
    private val id = "550e8400-e29b-41d4-a716-446655440000"
    private val a = "a".repeat(64)
    private val b = "b".repeat(64)

    @Test fun previousCandidatesOnlyAdvanceInRevisionOrder() {
        val p = OpenNoteMigrationPolicy
        assertEquals(OpenNoteMigrationPolicy.Decision.NEW, p.decide(null, null, 1, a))
        assertEquals(OpenNoteMigrationPolicy.Decision.RETRY, p.decide(1, a, 1, a))
        assertEquals(OpenNoteMigrationPolicy.Decision.ADVANCE, p.decide(1, a, 2, b))
        assertEquals(OpenNoteMigrationPolicy.Decision.STALE_REVISION, p.decide(3, a, 2, b))
        assertEquals(OpenNoteMigrationPolicy.Decision.REVISION_CONFLICT, p.decide(1, a, 1, b))
    }

    @Test fun malformedSavedStateIsNeverTreatedAsNew() {
        val p = OpenNoteMigrationPolicy
        assertThrows(IllegalArgumentException::class.java) { p.decide(null, a, 1, b) }
        assertThrows(IllegalArgumentException::class.java) { p.decide(0, a, 1, b) }
        assertThrows(IllegalArgumentException::class.java) { p.decide(1, "bad", 2, b) }
    }

    @Test fun candidateNamesAreStrictAndRecoverable() {
        val p = OpenNoteMigrationPolicy
        val filename = "note-$id-migration-r12-${a.take(12)}.md"
        assertTrue(p.verifyName(id, 12, a, filename))
        assertEquals(12L, p.parseName(filename)?.revision)
        assertNull(p.parseName("../" + filename))
        assertNull(p.parseName("note-$id-migration-r0-${a.take(12)}.md"))
        assertNull(p.parseName("note-$id-migration-r9999999999999999999999-${a.take(12)}.md"))
    }

    @Test fun sourceChecksAreExplicitlyNotAuthority() {
        val p = OpenNoteMigrationPolicy
        assertEquals(OpenNoteMigrationPolicy.SourceCheck.CURRENT, p.source(2, a, 2, a))
        assertEquals(OpenNoteMigrationPolicy.SourceCheck.CHANGED, p.source(2, a, 3, a))
        assertEquals(OpenNoteMigrationPolicy.SourceCheck.CHANGED, p.source(2, a, 2, b))
        assertEquals(OpenNoteMigrationPolicy.SourceCheck.UNVERIFIED, p.source(2, null, 2, a))
    }
}
