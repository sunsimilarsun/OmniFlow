package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.charset.StandardCharsets
import java.util.UUID

/** SOURCE ONLY: add to Android Host sync during B10; never claim execution in B1. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
internal class PortableTodoCompatibilityTest {
    private fun id(value: String): String =
        UUID.nameUUIDFromBytes(value.toByteArray(StandardCharsets.UTF_8)).toString()
    private val digest = PortableTodoRules.sha256Utf8("old-source-proof")
    private val listId = id("list-A")
    private val otherList = id("list-B")
    private val oneId = id("task-A")
    private val twoId = id("task-B")

    private fun task(
        id: String = oneId, listId: String = this.listId, parentId: String? = null
    ) = PortableTodoTask(
        id = id, title = "函数复习", detail = "方法与易错点", listId = listId,
        tags = listOf("高三", "数学"), priority = 2,
        dueDate = "2030-10-01", dueTime = "14:20",
        zone = "Asia/Shanghai", remind = true, repeatRule = "weekly",
        parentId = parentId, createdAt = 10L, updatedAt = 20L, revision = 3L
    )

    private fun snapshot(
        tasks: List<PortableTodoTask> = listOf(task()),
        complete: Boolean = true
    ) = PortableTodoSnapshot(
        snapshotId = id("snapshot"),
        capturedAt = 21L,
        source = PortableTodoSource("legacy_sqlite_v1", "sqlite-read-tx-2", digest, complete),
        lists = listOf(PortableTodoList(listId, "复习", 7, 1)),
        tasks = tasks
    )
    private fun rejects(code: String, action: () -> Unit) {
        try {
            action()
            fail("Expected " + code)
        } catch (e: PortableTodoRejected) {
            assertEquals(code, e.code)
        }
    }

    private fun legacyRow(
        id: String = oneId, list: String = listId, parent: String? = null
    ): Map<String, Any?> = mapOf(
        "id" to id, "title" to "函数复习", "detail" to "范围与单调性",
        "listId" to list, "priority" to 2L, "tags" to listOf("数学"),
        "completedAt" to null, "dueDate" to "2030-10-01", "dueTime" to "14:20",
        "zone" to "Asia/Shanghai", "repeatRule" to "weekly",
        "parentId" to parent, "linkedContentItemId" to id("content-note"),
        "remind" to true, "snoozeUntil" to 1_000_000L,
        "createdAt" to 10L, "updatedAt" to 20L, "revision" to 3L,
        "scheduleState" to "scheduled_exact", "scheduledFor" to 1_200_000L
    )
    private fun listRow(id: String = listId, title: String = "复习") =
        mapOf<String, Any?>("id" to id, "title" to title,
            "sort_order" to 42L, "created_at" to 7L)

    @Test fun rawJsonGuardRejectsLenientNonstandardForms() {
        val bad = mapOf(
            "{'a':1}" to "INVALID_JSON_SYNTAX",
            "{\"a\":1,}" to "INVALID_JSON_SYNTAX",
            "{\"a\":01}" to "INVALID_JSON_NUMBER",
            "{\"a\":+1}" to "INVALID_JSON_SYNTAX",
            "{\"a\":.5}" to "INVALID_JSON_SYNTAX",
            "{\"a\":1e}" to "INVALID_JSON_NUMBER",
            "{\"a\":NaN}" to "INVALID_JSON_SYNTAX",
            "{\"a\":/*comment*/1}" to "INVALID_JSON_SYNTAX",
            "{\"a\":\"bad\nline\"}" to "INVALID_JSON_CONTROL",
            "{\"a\":\"bad\\x20\"}" to "INVALID_JSON_ESCAPE",
            "{\"a\":\"no end}" to "INVALID_JSON_STRING",
            "[1,]" to "INVALID_JSON_SYNTAX",
            "{\"a\":1}{}" to "TRAILING_JSON"
        )
        for ((input, error) in bad) rejects(error) {
            PortableTodoJsonGuard.rejectDuplicateKeys(input)
        }
    }

    @Test fun nestedObjectDuplicatesAndEscapedKeysAreRejectedBeforeJsonTokener() {
        rejects("DUPLICATE_JSON_KEY") {
            PortableTodoJsonGuard.rejectDuplicateKeys(
                "{\"outer\":{\"id\":1,\"id\":2}}")
        }
        rejects("ESCAPED_JSON_KEY") {
            PortableTodoJsonGuard.rejectDuplicateKeys(
                "{\"outer\":{\"\\u0069d\":1}}")
        }
        rejects("JSON_TOO_DEEP") {
            PortableTodoJsonGuard.rejectDuplicateKeys("[".repeat(70) +
                "0" + "]".repeat(70))
        }
        PortableTodoJsonGuard.rejectDuplicateKeys(
            "{\"valid\":[true,false,null,-10,2.5,1e3],\"utf8\":\"数学🧮\"}")
    }

    @Test fun exactV1SnapshotCannotSilentlyDecodeUnknownVersionOrUnknownFields() {
        val encoded = PortableTodoJson.encode(snapshot())
        assertEquals(snapshot(), PortableTodoJson.decode(encoded))
        rejects("UNSUPPORTED_SCHEMA") {
            PortableTodoJson.decode(encoded.replaceFirst(
                "\"schemaVersion\": 1", "\"schemaVersion\": 2"))
        }
        rejects("UNEXPECTED_FIELDS") {
            PortableTodoJson.decode(encoded.replaceFirst(
                "\"id\"", "\"hiddenToken\": \"secret\", \"id\""))
        }
        val corrupt = encoded.replaceFirst(
            "\"priority\": 2", "\"priority\": 4294967298")
        rejects("INVALID_PRIORITY") { PortableTodoJson.decode(corrupt) }
        rejects("INVALID_JSON_SYNTAX") {
            PortableTodoJson.decode(encoded.replaceFirst(
                "\"title\"", "'title'"))
        }
    }

    @Test fun crossListParentFromActualLegacySemanticsIsNotReparented() {
        val child = task(twoId, otherList, oneId)
        val input = snapshot(listOf(task(), child)).copy(
            lists = listOf(
                PortableTodoList(listId, "复习", 1, 1),
                PortableTodoList(otherList, "其他", 2, 2)))
        val roundtrip = PortableTodoJson.decode(PortableTodoJson.encode(input))
        assertEquals(input, roundtrip)
        assertEquals(oneId, roundtrip.tasks[1].parentId)
        assertEquals(otherList, roundtrip.tasks[1].listId)
    }

    @Test fun legacyRowRejectsInvalidOptionalTypesRatherThanConvertingToNull() {
        val base = legacyRow()
        rejects("INVALID_completedAt") {
            PortableTodoLegacyRow.fromWire(base + ("completedAt" to "bad"))
        }
        rejects("INVALID_snoozeUntil") {
            PortableTodoLegacyRow.fromWire(base + ("snoozeUntil" to "tomorrow"))
        }
        rejects("MISSING_parentId") {
            PortableTodoLegacyRow.fromWire(base - "parentId")
        }
        rejects("INVALID_PRIORITY") {
            PortableTodoLegacyRow.fromWire(base + ("priority" to 4294967298L))
        }
        val task = PortableTodoLegacyRow.fromWire(base)
        assertEquals(id("content-note"), task.linkedContentItemId)
        assertEquals(1_000_000L, task.snoozeUntil)
        assertNull(task.generatedFromId)
        assertNull(task.deletedAt)
    }

    @Test fun legacyFullBatchParserCountsListsTasksSchedulesAndDoesNotAssertAuthority() {
        val item = legacyRow()
        val schedule = mapOf<String, Any?>(
            "item_id" to oneId, "item_revision" to 3L,
            "state" to "scheduled_exact", "trigger_at" to 1_200_000L,
            "snooze_until" to 1_000_000L, "updated_at" to 123L
        )
        val data = PortableTodoLegacyCapture(
            dbVersion = 1, declaredListCount = 1, declaredTaskCount = 1,
            declaredScheduleCount = 1,
            listRows = listOf(listRow()), joinedTaskRows = listOf(item),
            scheduleRows = listOf(schedule)
        )
        val result = PortableTodoLegacyAudit.inspect(data)
        assertTrue(result.blockers.isEmpty())
        assertEquals(1, result.observedListCount)
        assertEquals(1, result.observedTaskCount)
        assertEquals(1, result.observedScheduleCount)
        assertFalse(result.consistentReadProven)
        assertFalse(result.safeToActivate)
        assertFalse(result.snapshotCandidate!!.source.complete)
        assertEquals(42L, result.snapshotCandidate.lists.single().sortOrder)
        assertEquals(1_000_000L, result.snapshotCandidate.tasks.single().snoozeUntil)
        assertFalse(PortableTodoJson.encode(result.snapshotCandidate)
            .contains("scheduled_exact"))
        assertNotNull(result.previewHash)
        val corrupt = PortableTodoLegacyAudit.inspect(data.copy(declaredTaskCount = 2))
        assertEquals(listOf("PARTIAL_SQLITE_CAPTURE"), corrupt.blockers)
        assertNull(corrupt.snapshotCandidate)
        val unsupported = PortableTodoLegacyAudit.inspect(data.copy(dbVersion = 99))
        assertTrue(unsupported.blockers.contains("UNSUPPORTED_LEGACY_DB_VERSION"))
    }

    @Test fun crossListLegacyRowsProduceExplicitWarningNotDataLoss() {
        val data = PortableTodoLegacyCapture(
            dbVersion = 1, declaredListCount = 2, declaredTaskCount = 2,
            declaredScheduleCount = 0,
            listRows = listOf(listRow(), listRow(otherList, "其他")),
            joinedTaskRows = listOf(
                legacyRow() + mapOf("scheduleState" to "off",
                    "scheduledFor" to null, "snoozeUntil" to null),
                legacyRow(twoId, otherList, oneId) + mapOf("scheduleState" to "off",
                    "scheduledFor" to null, "snoozeUntil" to null)
            ),
            scheduleRows = emptyList()
        )
        val result = PortableTodoLegacyAudit.inspect(data)
        assertTrue(result.blockers.isEmpty())
        assertEquals(oneId, result.snapshotCandidate!!.tasks[1].parentId)
        assertTrue(result.warnings.contains("LEGACY_CROSS_LIST_PARENT:" + twoId))
    }

    @Test fun stageAndFileConflictPreflightRequireVerifiedFullSourceAndKnownHead() {
        val data = snapshot()
        rejects("INCOMPLETE_SOURCE_SNAPSHOT") {
            PortableTodoStorageHandshake.stageRequest(data.copy(
                source = data.source.copy(complete = false)), null)
        }
        val (create, bytes) = PortableTodoStorageHandshake.stageRequest(data, null)
        assertEquals("Tasks/tasks.json", create.logicalPath)
        assertEquals(PortableTodoRules.sha256(bytes), create.contentSha256)
        assertEquals(bytes.size, create.byteLength)
        assertEquals("NO_EXISTING_HEAD",
            PortableTodoStorageHandshake.compareExisting(create, null, "granted").code)
        assertEquals("EXISTING_FILE_CONFLICT",
            PortableTodoStorageHandshake.compareExisting(create, bytes, "granted").code)
        assertEquals("PERMISSION_LOST",
            PortableTodoStorageHandshake.compareExisting(create, bytes, "permission_lost").code)
        assertEquals("PROVIDER_UNSUPPORTED",
            PortableTodoStorageHandshake.compareExisting(create, bytes, "unsupported").code)
        val (knownHead, _) = PortableTodoStorageHandshake.stageRequest(data, create.contentSha256)
        val retry = PortableTodoStorageHandshake.compareExisting(knownHead, bytes, "granted")
        assertEquals("IDENTICAL_RETRY", retry.code)
        assertTrue(retry.verifiedPayload)
        assertFalse(retry.activated)
        assertEquals("EXTERNAL_EDIT_CONFLICT",
            PortableTodoStorageHandshake.compareExisting(
                knownHead, "user wrote".toByteArray(), "granted").code)
        val corrupt = "{BAD".toByteArray()
        val (brokenHead, _) = PortableTodoStorageHandshake.stageRequest(
            data, PortableTodoRules.sha256(corrupt))
        assertEquals("CORRUPT_EXISTING_FILE",
            PortableTodoStorageHandshake.compareExisting(
                brokenHead, corrupt, "granted").code)
    }

    @Test fun sameSourceRevisionWithDifferentPayloadMustNotSilentlyReplace() {
        val old = snapshot()
        val fresh = old.copy(tasks = listOf(task().copy(title = "NEW TITLE")))
        val oldBytes = PortableTodoJson.encode(old).toByteArray()
        val (request, _) = PortableTodoStorageHandshake.stageRequest(
            fresh, PortableTodoRules.sha256(oldBytes))
        val report = PortableTodoStorageHandshake.compareExisting(
            request, oldBytes, "granted")
        assertEquals("UNCHANGED_SOURCE_DIFFERENT_PAYLOAD", report.code)
        val mismatchedSource = fresh.copy(source = fresh.source.copy(
            sha256 = PortableTodoRules.sha256Utf8("another-capture")))
        val (different, _) = PortableTodoStorageHandshake.stageRequest(
            mismatchedSource, PortableTodoRules.sha256(oldBytes))
        assertEquals("SOURCE_REVISION_CONFLICT",
            PortableTodoStorageHandshake.compareExisting(
                different, oldBytes, "granted").code)
    }

    @Test fun s00ReadbackReceiptCanMatchBytesWithoutProvingFileAuthority() {
        val data = snapshot()
        val (request, bytes) = PortableTodoStorageHandshake.stageRequest(
            data, null, expectedGrantContextId = "persisted-tree-token")
        fun receipt(state: String = "verified") = PortableTodoStorageReceipt(
            module = "todo", nativeId = "tasks",
            sourceRevision = request.sourceRevision, sourceHash = request.sourceHash,
            destinationLogicalPath = "Tasks/tasks.json",
            destinationHash = request.contentSha256,
            fileFormatVersion = 1, authorityState = state, checkedAt = 100L,
            lastErrorCode = null, fileLength = bytes.size,
            headGeneration = 1L, grantContextId = "persisted-tree-token"
        )
        val valid = PortableTodoStorageHandshake.reviewReadback(request, receipt(), bytes)
        assertEquals("READBACK_MATCHES_CANDIDATE", valid.code)
        assertTrue(valid.verifiedPayload)
        assertFalse(valid.activated)
        val selfClaim = PortableTodoStorageHandshake.reviewReadback(
            request, receipt("file_primary"), bytes)
        assertEquals("RECEIPT_CLAIMS_FILE_PRIMARY_UNCONFIRMED", selfClaim.code)
        assertFalse(selfClaim.activated)
        assertEquals("MISSING_READBACK_RECEIPT",
            PortableTodoStorageHandshake.reviewReadback(request, null, bytes).code)
        assertEquals("READBACK_HASH_MISMATCH",
            PortableTodoStorageHandshake.reviewReadback(request, receipt(),
                "wrong".toByteArray()).code)
        assertEquals("RECEIPT_MISMATCH",
            PortableTodoStorageHandshake.reviewReadback(request,
                receipt().copy(sourceHash = digest.reversed()), bytes).code)
        assertEquals("GRANT_CONTEXT_CHANGED",
            PortableTodoStorageHandshake.reviewReadback(request,
                receipt().copy(grantContextId = "different-grant"), bytes).code)
        assertEquals("HEAD_GENERATION_REGRESSION",
            PortableTodoStorageHandshake.reviewReadback(
                request.copy(expectedHeadGeneration = 2L),
                receipt().copy(headGeneration = 1L), bytes).code)
        assertEquals("S00_PERMISSION_LOST",
            PortableTodoStorageHandshake.reviewReadback(request,
                receipt("permission_lost"), bytes).code)
        val invalidUtf8 = byteArrayOf(0xff.toByte())
        val invalidRequest = request.copy(
            contentSha256 = PortableTodoRules.sha256(invalidUtf8),
            byteLength = invalidUtf8.size
        )
        rejects("INVALID_UTF8") { PortableTodoJson.decodeUtf8(invalidUtf8) }
        assertEquals("READBACK_INVALID_UTF8",
            PortableTodoStorageHandshake.reviewReadback(
                invalidRequest, receipt().copy(
                    destinationHash = invalidRequest.contentSha256,
                    fileLength = invalidUtf8.size), invalidUtf8).code)
    }

    @Test fun icsDuplicateUidAndUnsupportedComponentAreNotTrustworthyImports() {
        val id = "one@omniflow.local"
        val one = "BEGIN:VTODO\r\nUID:" + id + "\r\nSUMMARY:one\r\nEND:VTODO\r\n"
        val header = "BEGIN:VCALENDAR\r\nVERSION:2.0\r\n"
        val end = "END:VCALENDAR\r\n"
        rejects("INVALID_VTODO") {
            PortableTodoCalendar.preflightImport(header + one + one + end)
        }
        rejects("UNSUPPORTED_ICS_COMPONENT") {
            PortableTodoCalendar.preflightImport(header +
                "BEGIN:VEVENT\r\nUID:e1\r\nEND:VEVENT\r\n" + end)
        }
    }

    @Test fun icsReversePreviewReportsLossWithoutFillingHiddenTodoFields() {
        val original = task().copy(detail = "第一行\n第二行;\\")
        val view = PortableTodoCalendar.export(snapshot(listOf(original)))
        val preflight = PortableTodoCalendar.preflightImport(view.text)
        assertEquals(1, preflight.recognizedVtodos)
        assertFalse(preflight.canReplaceExisting)
        val preview = preflight.previews.single()
        assertEquals(original.id, preview.nativeTaskId)
        assertEquals(original.title, preview.title)
        assertEquals(original.detail, preview.detail)
        assertEquals("utc_datetime", preview.dueKind)
        assertEquals("20301001T062000Z", preview.dueValue)
        assertEquals("NEEDS-ACTION", preview.status)
        assertTrue(preview.ignoredProperties.contains("DTSTAMP"))
        assertTrue(preflight.warnings.contains("ICS_PROPERTIES_NOT_IMPORTED"))
        val allDay = snapshot(listOf(task().copy(dueTime = null, remind = false)))
        assertEquals("date", PortableTodoCalendar.preflightImport(
            PortableTodoCalendar.export(allDay).text).previews.single().dueKind)
        val badDue = "BEGIN:VCALENDAR\r\nVERSION:2.0\r\nBEGIN:VTODO\r\n" +
            "UID:one\r\nSUMMARY:a\r\nDUE;VALUE=DATE:20300230\r\n" +
            "END:VTODO\r\nEND:VCALENDAR\r\n"
        rejects("INVALID_ICS_DUE") {
            PortableTodoCalendar.preflightImport(badDue)
        }
    }

    @Test fun alarmInvalidReceiptsAndMissingFileCannotReactivateStaleAlarm() {
        val src = snapshot()
        val fileHash = PortableTodoRules.sha256Utf8("live-head")
        val previous = PortableTodoAlarmReceipt(
            oneId, 3L, 2_000_000L, fileHash, 1L)
        fun plan(records: List<PortableTodoAlarmReceipt>, current: PortableTodoSnapshot? = src) =
            PortableTodoReminderPlan.build(current, "file_primary", fileHash,
                records, nowMillis = 1000, optedIn = true,
                notificationsGranted = true, exactAllowed = true)
        rejects("INVALID_ALARM_RECEIPT") { plan(listOf(previous.copy(scheduleGeneration = 0))) }
        rejects("DUPLICATE_ALARM_RECEIPT") { plan(listOf(previous, previous)) }
        val missing = plan(listOf(previous), current = null)
        assertEquals("AUTHORITY_UNAVAILABLE", missing.blocked)
        assertEquals(setOf(oneId), missing.cancelIds)
        val partial = src.copy(source = src.source.copy(complete = false))
        val block = plan(listOf(previous), current = partial)
        assertEquals("INCOMPLETE_SOURCE_SNAPSHOT", block.blocked)
        assertEquals(setOf(oneId), block.cancelIds)
        val due = PortableTodoRules.wallClockInstants(
            "2030-10-01", "14:20", "Asia/Shanghai").single()
        val fired = previous.copy(triggerAt = due, state = "fired")
        // A previously fired receipt with the same business revision/trigger
        // must never re-arm on reboot even if a notification was dismissed.
        val already = PortableTodoReminderPlan.build(
            src, "file_primary", fileHash, listOf(fired), nowMillis = 1000,
            optedIn = true, notificationsGranted = true,
            exactAllowed = true, rearmAfterBoot = true
        )
        assertTrue(already.arm.isEmpty())
        rejects("INVALID_ALARM_RECEIPT") {
            plan(listOf(previous.copy(state = "unknown")))
        }
    }
}
