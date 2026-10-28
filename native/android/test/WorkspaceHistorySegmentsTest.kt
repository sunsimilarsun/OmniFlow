package dev.omniflow.omniflow.content

import org.junit.Assert.*
import org.junit.Test

/** Source-only until B10 registers Host sync and Android/JUnit is executed. */
class WorkspaceHistorySegmentsTest {
    private val digestA = "a".repeat(64)
    private val digestB = "b".repeat(64)

    private fun target(revision: Long) = WorkspaceFileLedger.Target(
        "notes", "original-business-id", "Notes/note-original-business-id.md",
        revision, digestA, "note.v2")

    @Test fun boundaryAfter256RetainsOldLayoutAndCreatesNewWindows() {
        assertEquals(1, WorkspaceHistorySegments.index(1))
        assertEquals(1, WorkspaceHistorySegments.index(256))
        assertEquals(2, WorkspaceHistorySegments.index(257))
        assertEquals(2, WorkspaceHistorySegments.index(512))
        assertEquals(3, WorkspaceHistorySegments.index(513))
        assertEquals(64, WorkspaceHistorySegments.index(16384))
        assertEquals("seg-0002", WorkspaceHistorySegments.name(2))
        assertEquals("seg-0064", WorkspaceHistorySegments.name(64))
        assertNull(WorkspaceHistorySegments.parse("seg-0001"))
        assertNull(WorkspaceHistorySegments.parse("seg-2"))
        assertEquals(2, WorkspaceHistorySegments.parse("seg-0002"))
        try {
            WorkspaceHistorySegments.index(16385)
            fail("Must reject beyond documented bounded capacity")
        } catch (_: IllegalArgumentException) {}
    }

    @Test fun missingDuplicateAndMalformedSegmentsFailClosed() {
        assertEquals(listOf(2, 3),
            WorkspaceHistorySegments.validateLayout(listOf("seg-0003", "seg-0002")))
        for (bad in listOf(
            listOf("seg-0003"), listOf("seg-0002", "seg-0002"),
            listOf("seg-0002", "seg-0004"),
            listOf("seg-0000"), listOf("evil"),
            listOf("seg-0065"))) {
            try {
                WorkspaceHistorySegments.validateLayout(bad)
                fail("Invalid archive layout must be rejected: $bad")
            } catch (_: IllegalArgumentException) {}
        }
    }

    @Test fun observedHeadChainCrosses256And512WithoutRewritingOldMarkers() {
        val windows = mutableMapOf<Int, MutableList<WorkspaceFileLedger.FileRecord>>()
        var parent: WorkspaceFileLedger.Head? = null
        for (i in 1L..513L) {
            val next = WorkspaceFileLedger.next(target(i), parent, digestB)
            val file = WorkspaceFileLedger.FileRecord(
                WorkspaceFileLedger.headName(next), WorkspaceFileLedger.encode(next))
            windows.getOrPut(WorkspaceHistorySegments.index(i)) { mutableListOf() }
                .add(file)
            parent = WorkspaceFileLedger.decode(file)
        }
        assertEquals(256, windows.getValue(1).size)
        assertEquals(256, windows.getValue(2).size)
        assertEquals(1, windows.getValue(3).size)
        var tip: WorkspaceFileLedger.Head? = null
        for (segment in 1..3) {
            tip = WorkspaceHistorySegments.resolve(
                target(513), tip, segment, windows.getValue(segment))
        }
        assertEquals(513L, tip?.entry?.generation)
        assertEquals(513L, tip?.entry?.sourceRevision)
        assertEquals(513L, parent?.entry?.generation)
        // The original root still starts with exactly the same v1 marker.
        assertEquals("head-g1-", windows.getValue(1).first().name.take(8))
    }

    @Test fun branchForkMissingParentAndIncompletePreviousWindowAreRejected() {
        val first = WorkspaceFileLedger.next(target(1), null, digestA)
        val head = WorkspaceFileLedger.decode(WorkspaceFileLedger.FileRecord(
            WorkspaceFileLedger.headName(first), WorkspaceFileLedger.encode(first)))
        val second = WorkspaceFileLedger.next(target(2), head, digestB)
        val record = WorkspaceFileLedger.FileRecord(
            WorkspaceFileLedger.headName(second), WorkspaceFileLedger.encode(second))
        try {
            WorkspaceHistorySegments.resolve(target(2), null, 2, listOf(record))
            fail("Window 2 cannot appear before generation 256")
        } catch (_: IllegalArgumentException) {}
        try {
            WorkspaceHistorySegments.resolve(target(2), null, 1, listOf(record))
            fail("Generation 2 cannot replace a missing first generation")
        } catch (_: IllegalArgumentException) {}
        val duplicate = listOf(
            WorkspaceFileLedger.FileRecord(
                WorkspaceFileLedger.headName(first), WorkspaceFileLedger.encode(first)),
            WorkspaceFileLedger.FileRecord(
                WorkspaceFileLedger.headName(first), WorkspaceFileLedger.encode(first)))
        try {
            WorkspaceHistorySegments.resolve(target(2), null, 1, duplicate)
            fail("Duplicate generation must not elect a winner")
        } catch (_: IllegalArgumentException) {}
    }
}

class WorkspaceRecoveryPolicyTest {
    private val digest = "a".repeat(64)
    @Test fun filenameAndFingerprintCannotPromoteUntrustedFiles() {
        val file = WorkspaceRecoveryPolicy.candidate(2, "data-r257-$digest.blob")
        assertNotNull(file)
        assertEquals(257L, file!!.revision)
        assertEquals(2, file.segment)
        assertTrue(WorkspaceRecoveryPolicy.mayPreserveOrphan(file, digest, emptySet()))
        assertFalse(WorkspaceRecoveryPolicy.mayPreserveOrphan(
            file, "b".repeat(64), emptySet()))
        assertFalse(WorkspaceRecoveryPolicy.mayPreserveOrphan(
            file, digest, setOf(file.reference)))
        assertNull(WorkspaceRecoveryPolicy.candidate(2, "data-r257-fake.blob"))
        assertNull(WorkspaceRecoveryPolicy.candidate(0, "data-r257-$digest.blob"))
        val a = WorkspaceRecoveryPolicy.fingerprint(null, listOf("1:a", "2:b"))
        val b = WorkspaceRecoveryPolicy.fingerprint(null, listOf("2:b", "1:a"))
        assertEquals(a, b)
        assertNotEquals(a, WorkspaceRecoveryPolicy.fingerprint(
            null, listOf("1:a", "2:c")))
    }

    @Test fun recoveryCopiesAreContentAddressedAndCannotOverwriteHistory() {
        assertEquals("preserved-$digest.blob",
            WorkspaceRecoveryPolicy.evidenceName(digest))
        assertTrue(WorkspaceRecoveryPolicy.stableConflictMayPreserve(
            "STABLE_CHANGED_CONFLICT"))
        assertFalse(WorkspaceRecoveryPolicy.stableConflictMayPreserve(null))
        assertFalse(WorkspaceRecoveryPolicy.stableConflictMayPreserve("STALE_HEAD"))
        try {
            WorkspaceRecoveryPolicy.evidenceName("../bad")
            fail("Invalid digest should reject")
        } catch (_: IllegalArgumentException) {}
    }
}
