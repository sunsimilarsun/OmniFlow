package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.charset.StandardCharsets
import java.util.UUID

/** S04 B1 test SOURCE only. No SAF, SQLite, Alarm or Calendar Provider is invoked. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
internal class PortableTodoContinuityTest {
    private fun id(label: String): String =
        UUID.nameUUIDFromBytes(("S04-B1-3:" + label).toByteArray(
            StandardCharsets.UTF_8)).toString()
    private val fileA = PortableTodoRules.sha256Utf8("observed-file-A")
    private val fileB = PortableTodoRules.sha256Utf8("externally-edited-file-B")
    private val sourceA = PortableTodoRules.sha256Utf8("sqlite-snapshot-A")
    private val sourceB = PortableTodoRules.sha256Utf8("sqlite-snapshot-B")
    private val taskId = id("task")
    private val listId = id("list")
    private val externalNote = id("B05-note")

    private fun task(taskId: String = this.taskId) = PortableTodoTask(
        id = taskId, title = "几何练习", detail = "复习空间向量",
        listId = listId, priority = 3,
        linkedContentItemId = null,
        dueDate = "2031-01-05", dueTime = "17:30",
        zone = "Asia/Shanghai", remind = true,
        createdAt = 100, updatedAt = 200, revision = 1
    )
    private fun snapshot(
        tasks: List<PortableTodoTask> = listOf(task()),
        sourceHash: String = sourceA,
        sourceRev: String = "legacy-source-1",
        complete: Boolean = true
    ) = PortableTodoSnapshot(
        snapshotId = id("snapshot"), capturedAt = 300,
        source = PortableTodoSource("legacy_sqlite_v1", sourceRev, sourceHash, complete),
        lists = listOf(PortableTodoList(listId, "练习", 3, 100)),
        tasks = tasks
    )
    private fun inspect(
        incoming: PortableTodoSnapshot,
        old: PortableTodoSnapshot? = snapshot(),
        expected: String? = fileA,
        seen: String? = fileA,
        grant: String = "granted",
        verifiedLinked: Set<String>? = emptySet()
    ) = PortableTodoReconcile.inspect(old, incoming, expected, seen, grant, verifiedLinked)

    private fun reject(code: String, fn: () -> Unit) {
        try {
            fn()
            fail("Expected " + code)
        } catch (error: PortableTodoRejected) {
            assertEquals(code, error.code)
        }
    }

    @Test fun noChangeCandidateDoesNotEstablishAuthority() {
        val result = inspect(snapshot())
        assertEquals("CANDIDATE_FOR_S00_RECHECK", result.code)
        assertTrue(result.eligibleForS00Staging)
        assertFalse(result.authorityActivated)
        assertTrue(result.changedTaskIds.isEmpty())
        assertTrue(result.findings.isEmpty())
    }

    @Test fun changedTaskRequiresIncrementedRevisionAndDifferentSourceIdentity() {
        val old = snapshot()
        val item = old.tasks.single().copy(revision = 2, detail = "新增步骤", updatedAt = 500)
        val incoming = snapshot(listOf(item), sourceRev = "legacy-source-2", sourceHash = sourceB)
        val result = inspect(incoming, old)
        assertEquals(listOf(taskId), result.changedTaskIds)
        assertTrue(result.eligibleForS00Staging)
        assertFalse(result.authorityActivated)
    }

    @Test fun disappearanceCannotImpersonateExplicitTombstone() {
        val old = snapshot()
        val incoming = snapshot(emptyList(), sourceRev = "legacy-source-2", sourceHash = sourceB)
        val result = inspect(incoming, old)
        assertFalse(result.eligibleForS00Staging)
        assertTrue(result.findings.any {
            it.code == "OMITTED_EXISTING_TASK" && it.nativeId == taskId
        })
        val deleted = old.tasks.single().copy(deletedAt = 900, revision = 2, updatedAt = 900)
        val tombstoned = inspect(snapshot(listOf(deleted),
            sourceHash = sourceB, sourceRev = "legacy-source-2"), old)
        assertTrue(tombstoned.eligibleForS00Staging)
        assertEquals(listOf(taskId), tombstoned.tombstonedTaskIds)
    }

    @Test fun sameRevisionStaleRevisionAndResurrectionAreRefused() {
        val old = snapshot()
        val divergent = old.tasks.single().copy(title = "被外部改写")
        val conflict = inspect(snapshot(listOf(divergent),
            sourceHash = sourceB, sourceRev = "legacy-source-2"), old)
        assertTrue(conflict.findings.any { it.code == "SAME_REVISION_DIVERGENT_TASK" })
        val staleOld = snapshot(listOf(old.tasks.single().copy(revision = 2)))
        val stale = inspect(snapshot(sourceHash = sourceB, sourceRev = "legacy-source-2"),
            staleOld)
        assertTrue(stale.findings.any { it.code == "STALE_TASK_REVISION" })
        val tomb = snapshot(listOf(old.tasks.single().copy(deletedAt = 400, revision = 2)),
            sourceHash = sourceB, sourceRev = "legacy-source-2")
        val revived = inspect(snapshot(listOf(old.tasks.single().copy(revision = 3)),
            sourceHash = sourceA, sourceRev = "legacy-source-3"), tomb)
        assertTrue(revived.findings.any { it.code == "TOMBSTONE_RESURRECTION" })
        assertFalse(revived.eligibleForS00Staging)
    }

    @Test fun sameSourceRevisionWithDifferentRowsOrHashFailsClosed() {
        val old = snapshot()
        val changed = snapshot(
            listOf(old.tasks.single().copy(revision = 2, detail = "不可覆盖")),
            sourceHash = sourceA, sourceRev = old.source.revision
        )
        assertTrue(inspect(changed, old).findings.any {
            it.code == "UNCHANGED_SOURCE_REVISION_CHANGED_CONTENT"
        })
        val hashOnly = snapshot(sourceHash = sourceB, sourceRev = old.source.revision)
        assertTrue(inspect(hashOnly, old).findings.any {
            it.code == "SAME_SOURCE_REVISION_DIFFERENT_HASH"
        })
        val unexplained = snapshot(
            listOf(old.tasks.single().copy(revision = 2)), sourceRev = "legacy-source-2"
        )
        assertTrue(inspect(unexplained, old).findings.any {
            it.code == "SOURCE_HASH_UNCHANGED_BUT_CONTENT_CHANGED"
        })
    }

    @Test fun grantHeadAndExternalContentLinksAreRequired() {
        val rev = inspect(snapshot(), grant = "permission_lost")
        assertTrue(rev.findings.any { it.code == "PERMISSION_LOST" })
        val changed = inspect(snapshot(), expected = fileA, seen = fileB)
        assertTrue(changed.findings.any { it.code == "HEAD_CHANGED_EXTERNALLY" })
        val missing = inspect(snapshot(), expected = fileA, seen = null)
        assertTrue(missing.findings.any { it.code == "MISSING_EXISTING_HEAD" })
        val withContent = snapshot(listOf(task().copy(
            linkedContentItemId = externalNote)))
        val unknown = inspect(withContent, verifiedLinked = null)
        assertTrue(unknown.findings.any { it.code == "CONTENT_RELATION_NOT_AUDITED" })
        val dangling = inspect(withContent, verifiedLinked = emptySet())
        assertTrue(dangling.findings.any { it.code == "DANGLING_CONTENT_RELATION" })
        // Externally verified linkage is only a preflight input, never authority.
        val checked = inspect(withContent.copy(
            source = withContent.source.copy(revision = "legacy-source-2", sha256 = sourceB)),
            verifiedLinked = setOf(externalNote))
        assertTrue(checked.findings.any { it.code == "SAME_REVISION_DIVERGENT_TASK" })
        assertFalse(checked.authorityActivated)
    }

    @Test fun firstImportRejectsExistingHeadWithoutWipingExternalData() {
        val new = inspect(snapshot(), old = null, expected = null, seen = null)
        assertTrue(new.eligibleForS00Staging)
        assertEquals(listOf(taskId), new.addedTaskIds)
        assertFalse(new.authorityActivated)
        val occupied = inspect(snapshot(), old = null, expected = null, seen = fileB)
        assertTrue(occupied.findings.any { it.code == "UNEXPECTED_EXISTING_FILE" })
    }

    @Test fun legacyScheduleOnlyUpdateChangesFullCandidateFingerprint() {
        val scheduled = legacyCapture("scheduled_exact")
        val fired = legacyCapture("fired")
        val first = PortableTodoLegacyAudit.inspect(scheduled)
        val second = PortableTodoLegacyAudit.inspect(fired)
        assertTrue(first.blockers.isEmpty())
        assertTrue(second.blockers.isEmpty())
        assertEquals(first.previewHash, second.previewHash)
        assertNotEquals(first.privateScheduleHash, second.privateScheduleHash)
        assertNotEquals(first.captureFingerprint, second.captureFingerprint)
        assertFalse(first.safeToActivate)
        assertFalse(second.consistentReadProven)
        assertEquals(first.snapshotCandidate!!.tasks, second.snapshotCandidate!!.tasks)
        val reordered = PortableTodoLegacyAudit.inspect(scheduled)
        assertEquals(first.captureFingerprint, reordered.captureFingerprint)
    }

    @Test fun legacyJoinedScheduleDisagreementAndOrphanAreBlockers() {
        val base = legacyCapture("scheduled_exact")
        val staleJoin = base.copy(joinedTaskRows = listOf(
            base.joinedTaskRows.single() + ("scheduleState" to "fired")
        ))
        val inspect = PortableTodoLegacyAudit.inspect(staleJoin)
        assertTrue(inspect.blockers.contains("JOINED_SCHEDULE_MISMATCH"))
        assertNull(inspect.snapshotCandidate)
        val orphan = base.copy(scheduleRows = listOf(
            base.scheduleRows.single() + ("item_id" to id("nonexistent"))
        ))
        val orphaned = PortableTodoLegacyAudit.inspect(orphan)
        assertTrue(orphaned.blockers.contains("ORPHAN_LEGACY_SCHEDULE"))
        assertNull(orphaned.captureFingerprint)
    }

    @Test fun legacyScheduleRepeatAndInputCountsNeverPromoteSourceAuthority() {
        val base = legacyCapture("scheduled_exact")
        val duplicate = PortableTodoLegacyAudit.inspect(base.copy(
            declaredScheduleCount = 2,
            scheduleRows = base.scheduleRows + base.scheduleRows
        ))
        assertTrue(duplicate.blockers.contains("DUPLICATE_LEGACY_SCHEDULE_ID"))
        val mismatch = PortableTodoLegacyAudit.inspect(
            base.copy(declaredScheduleCount = 3))
        assertTrue(mismatch.blockers.contains("PARTIAL_SQLITE_CAPTURE"))
        val malformed = PortableTodoLegacyAudit.inspect(
            base.copy(scheduleRows = listOf(
                base.scheduleRows.single() + ("trigger_at" to "not-an-instant")
            ))
        )
        assertTrue(malformed.blockers.contains("INVALID_LEGACY_SCHEDULE_ROW"))
        assertNull(malformed.privateScheduleHash)
    }

    @Test fun s00EnvelopeMatchesActualBridgeKeysAndDisjointHashes() {
        val data = snapshot()
        val packet = PortableTodoS00Interop.prepare(data, auditedSourceSequence = 1,
            expectedParentCommitSha256 = null)
        assertEquals(PortableTodoS00Interop.LOGICAL_PATH, packet.targetArgs["logicalPath"])
        assertEquals(1L, packet.targetArgs["sourceRevision"])
        assertEquals("tasks-json-v1", packet.targetArgs["formatVersion"])
        assertEquals(data.source.sha256, packet.targetArgs["sourceHash"])
        assertEquals(packet.contentSha256, PortableTodoRules.sha256(packet.content))
        assertTrue((packet.stageArgs()["content"] as ByteArray).contentEquals(packet.content))
        assertEquals(false, packet.observedHeadArgs(userConfirmed = false)["confirmed"])
        assertNull(packet.observedHeadArgs(userConfirmed = false)["expectedParentSha256"])
        reject("S00_SOURCE_SEQUENCE_REQUIRED") {
            PortableTodoS00Interop.prepare(data, 0, null)
        }
        reject("INCOMPLETE_SOURCE_SNAPSHOT") {
            PortableTodoS00Interop.prepare(
                data.copy(source = data.source.copy(complete = false)), 1, null)
        }
        val parentHead = PortableTodoRules.sha256Utf8("previous-head")
        reject("PREVIOUS_SOURCE_SEQUENCE_REQUIRED") {
            PortableTodoS00Interop.prepare(data, 2, parentHead)
        }
        reject("SOURCE_SEQUENCE_NOT_MONOTONIC") {
            PortableTodoS00Interop.prepare(data, 2, parentHead, 2)
        }
        val increment = PortableTodoS00Interop.prepare(data, 2, parentHead, 1)
        assertEquals(2L, increment.targetArgs["sourceRevision"])
        assertEquals(parentHead, increment.expectedParentCommitSha256)
    }

    @Test fun s00ReceiptOnlyAttestsObservedStagedBytesNeverAuthority() {
        val packet = PortableTodoS00Interop.prepare(snapshot(), 1, null)
        val head = PortableTodoRules.sha256Utf8("S00-commit-marker-not-file-content")
        fun receipt(): Map<String, Any?> = mapOf(
            "protocolVersion" to 1, "protocolFormat" to "omniflow.workspace-port.v1",
            "module" to "todo", "nativeId" to "tasks",
            "destinationLogicalPath" to "Tasks/tasks.json",
            "sourceRevision" to 1L,
            "sourceHash" to sourceA, "fileFormatVersion" to "tasks-json-v1",
            "destinationHash" to packet.contentSha256,
            "generation" to 1L, "headSha256" to head,
            "sourceRevisionChecked" to false,
            "authorityActivated" to false,
            "providerCasGuaranteed" to false,
            "authorityState" to "staged", "lastErrorCode" to null,
            "content" to packet.content.copyOf()
        )
        val result = PortableTodoS00Interop.reviewObserved(packet, receipt())
        assertEquals("S00_STAGED_BYTES_MATCH", result.code)
        assertTrue(result.verifiedStagedBytes)
        assertFalse(result.authorityActivated)
        assertEquals(head, result.commitHeadSha256)
        assertNotEquals(result.payloadSha256, result.commitHeadSha256)
        assertEquals("S00_BYTE_LENGTH_MISMATCH",
            PortableTodoS00Interop.reviewObserved(
                packet, receipt() + ("content" to "different".toByteArray())).code)
        val sameLengthCorrupt = packet.content.copyOf()
        sameLengthCorrupt[12] = (sameLengthCorrupt[12].toInt() xor 1).toByte()
        assertEquals("S00_CONTENT_CHANGED",
            PortableTodoS00Interop.reviewObserved(
                packet, receipt() + ("content" to sameLengthCorrupt)).code)
    }

    @Test fun s00ReceiptMustNotLieAboutAuthorityOrLostGrant() {
        val packet = PortableTodoS00Interop.prepare(snapshot(), 1, null)
        val base = mapOf<String, Any?>(
            "protocolVersion" to 1, "protocolFormat" to "omniflow.workspace-port.v1",
            "module" to "todo", "nativeId" to "tasks",
            "destinationLogicalPath" to "Tasks/tasks.json",
            "sourceRevision" to 1L, "sourceHash" to sourceA,
            "fileFormatVersion" to "tasks-json-v1",
            "destinationHash" to packet.contentSha256,
            "generation" to 1L, "headSha256" to fileB,
            "sourceRevisionChecked" to false, "authorityActivated" to false,
            "providerCasGuaranteed" to false, "authorityState" to "staged",
            "lastErrorCode" to null, "content" to packet.content
        )
        assertEquals("UNSUPPORTED_S00_AUTHORITY_CLAIM",
            PortableTodoS00Interop.reviewObserved(packet,
                base + ("authorityActivated" to true)).code)
        assertEquals("S00_NOT_STAGED",
            PortableTodoS00Interop.reviewObserved(packet,
                base + ("authorityState" to "file_primary")).code)
        assertEquals("S00_PROTOCOL_MISMATCH",
            PortableTodoS00Interop.reviewObserved(packet,
                base + ("protocolVersion" to 2)).code)
        assertEquals("S00_TARGET_MISMATCH",
            PortableTodoS00Interop.reviewObserved(packet,
                base + ("sourceRevision" to 2L)).code)
        assertEquals("S00_ERROR_PERMISSION_REVOKED",
            PortableTodoS00Interop.reviewObserved(packet,
                base + ("lastErrorCode" to "PERMISSION_REVOKED")).code)
        assertEquals("S00_HEAD_MISSING",
            PortableTodoS00Interop.reviewObserved(packet,
                base + ("headSha256" to "123")).code)
    }

    @Test fun s00EpochRolloverUsesGlobalGenerationForParentContinuity() {
        val parent = PortableTodoRules.sha256Utf8("epoch-1-terminal-head")
        val packet = PortableTodoS00Interop.prepare(snapshot(), 257L, parent, 256L)
        val receipt = mapOf<String, Any?>(
            "protocolVersion" to 1, "protocolFormat" to "omniflow.workspace-port.v1",
            "module" to "todo", "nativeId" to "tasks",
            "destinationLogicalPath" to "Tasks/tasks.json",
            "sourceRevision" to 257L, "sourceHash" to sourceA,
            "fileFormatVersion" to "tasks-json-v1",
            "destinationHash" to packet.contentSha256,
            "generation" to 1L, "headEpoch" to 2,
            "globalGeneration" to 257L, "headSha256" to fileB,
            "sourceRevisionChecked" to false, "authorityActivated" to false,
            "providerCasGuaranteed" to false, "authorityState" to "staged",
            "lastErrorCode" to null, "content" to packet.content
        )
        val observed = PortableTodoS00Interop.reviewObserved(packet, receipt)
        assertEquals("S00_STAGED_BYTES_MATCH", observed.code)
        assertTrue(observed.verifiedStagedBytes)
        assertFalse(observed.authorityActivated)
        assertEquals(1L, observed.generation)
        assertEquals("S00_HEAD_MISSING", PortableTodoS00Interop.reviewObserved(
            packet, receipt + ("globalGeneration" to 1L)).code)
        assertEquals("S00_HEAD_MISSING", PortableTodoS00Interop.reviewObserved(
            packet, receipt + ("headEpoch" to null)).code)
        assertEquals("S00_HEAD_MISSING", PortableTodoS00Interop.reviewObserved(
            packet, receipt + ("generation" to 257L)).code)
        assertEquals("S00_HEAD_MISSING", PortableTodoS00Interop.reviewObserved(
            packet, receipt + ("generation" to 1.5)).code)
        assertEquals("S00_STAGED_BYTES_MATCH", PortableTodoS00Interop.reviewObserved(
            packet, receipt + mapOf("headEpoch" to 512,
                "generation" to 256L, "globalGeneration" to 131072L)).code)
        assertEquals("S00_PARENT_COMMIT_MISMATCH", PortableTodoS00Interop.reviewObserved(
            packet, receipt + mapOf("headEpoch" to 1,
                "generation" to 1L, "globalGeneration" to 1L)).code)
        val initial = PortableTodoS00Interop.prepare(snapshot(), 257L, null)
        assertEquals("S00_UNEXPECTED_GENERATION", PortableTodoS00Interop.reviewObserved(
            initial, receipt).code)
    }

    @Test fun largeTodoFileIsRejectedBeforeS00SixMibStage() {
        val big = "单元训练".repeat(1450) // 5,800 UTF-8 characters
        val rows = (0 until 400).map { index ->
            task(id("big" + index)).copy(detail = big)
        }
        // ~7 MiB of UTF-8 data, safely under Todo's 16 MiB JSON limit.
        reject("S00_STAGE_LIMIT_EXCEEDED") {
            PortableTodoS00Interop.prepare(snapshot(rows), 1, null)
        }
    }

    private fun legacyCapture(state: String): PortableTodoLegacyCapture {
        val row = mapOf<String, Any?>(
            "id" to taskId, "title" to "学习", "detail" to "数学",
            "listId" to listId, "tags" to listOf("高三"), "priority" to 1L,
            "completedAt" to null, "dueDate" to "2031-01-05", "dueTime" to "17:30",
            "zone" to "Asia/Shanghai", "repeatRule" to "",
            "parentId" to null, "linkedContentItemId" to null, "remind" to true,
            "createdAt" to 100L, "updatedAt" to 200L, "revision" to 1L,
            "scheduleState" to state, "scheduledFor" to 1_924_000_000_000L,
            "snoozeUntil" to 1_925_000_000_000L
        )
        val schedule = mapOf<String, Any?>(
            "item_id" to taskId, "item_revision" to 1L,
            "trigger_at" to 1_924_000_000_000L, "snooze_until" to 1_925_000_000_000L,
            "state" to state, "updated_at" to 400L
        )
        return PortableTodoLegacyCapture(
            dbVersion = 1, declaredListCount = 1,
            declaredTaskCount = 1, declaredScheduleCount = 1,
            listRows = listOf(mapOf("id" to listId, "title" to "学习",
                "sort_order" to 7L, "created_at" to 50L)),
            joinedTaskRows = listOf(row), scheduleRows = listOf(schedule)
        )
    }
}
