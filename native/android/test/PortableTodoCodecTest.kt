package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.charset.StandardCharsets
import java.util.UUID

/** S04 B1 test SOURCE. Gradle/Robolectric/Android executions deferred to Batch B G5. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
internal class PortableTodoCodecTest {
    private fun id(v: String): String =
        UUID.nameUUIDFromBytes(("s04:" + v).toByteArray(StandardCharsets.UTF_8)).toString()
    private val hash = PortableTodoRules.sha256Utf8("same-transaction-legacy-snapshot")
    private val listId get() = id("list")
    private val parentId get() = id("parent")
    private val nextId get() = id("next")

    private fun task(
        key: String = "parent",
        title: String = "复习数学",
        parent: String? = null,
        date: String? = "2030-07-12",
        time: String? = "09:30",
        zone: String = "Asia/Shanghai"
    ) = PortableTodoTask(
        id = id(key), title = title, detail = "分段函数\n核心方法",
        listId = listId, priority = 3, tags = listOf("复习", "数学"),
        dueDate = date, dueTime = time, zone = zone,
        parentId = parent, remind = time != null,
        createdAt = 1000, updatedAt = 2000, revision = 7,
        sortOrder = 9
    )

    private fun snapshot(vararg tasks: PortableTodoTask) = PortableTodoSnapshot(
        snapshotId = id("snapshot"), capturedAt = 3000,
        source = PortableTodoSource("legacy_sqlite_v1", "tx-snapshot-8", hash, true),
        lists = listOf(PortableTodoList(listId, "学习", 2, 1000)),
        tasks = tasks.toList()
    )

    private fun rejects(code: String, block: () -> Unit) {
        try {
            block()
            fail("Expected " + code)
        } catch (e: PortableTodoRejected) {
            assertEquals(code, e.code)
        }
    }

    @Test fun jsonRoundTripPreservesBusinessIdentityAndRecurringOccurrenceAncestry() {
        val root = task().copy(
            completedAt = 4000, repeatRule = "daily",
            nextOccurrenceId = nextId, seriesId = parentId, snoozeUntil = null
        )
        val next = task(key = "next", date = "2030-07-13").copy(
            revision = 1, createdAt = 4001, updatedAt = 4001,
            generatedFromId = parentId, seriesId = parentId, nextOccurrenceId = null
        )
        val before = snapshot(root, next)
        val json = PortableTodoJson.encode(before)
        val restored = PortableTodoJson.decode(json)
        assertEquals(before, restored)
        assertEquals(json, PortableTodoJson.encode(restored))
        assertEquals(PortableTodoRules.sha256Utf8(json),
            PortableTodoRules.sha256Utf8(PortableTodoJson.encode(restored)))
        assertEquals(parentId, restored.tasks[1].generatedFromId)
        assertEquals(nextId, restored.tasks[0].nextOccurrenceId)
        assertEquals(2, PortableTodoJson.decode(PortableTodoJson.encode(restored)).tasks.size)
        assertEquals(hash, restored.source.sha256)
        assertTrue(json.contains("\"sortOrder\""))
        assertFalse(json.contains("\"scheduleState\"")) // local-only Android alarm state
        assertFalse(json.contains("\"scheduledFor\""))
    }

    @Test fun preserveNoDateAllDayAndSoftDeletedTasksWithoutMakingUpDefaults() {
        val none = task("none", date = null, time = null).copy(remind = false)
        val allDay = task("all", date = "2030-07-12", time = null).copy(remind = false)
        val deleted = task("deleted").copy(deletedAt = 9000)
        val restored = PortableTodoJson.decode(
            PortableTodoJson.encode(snapshot(none, allDay, deleted)))
        assertNull(restored.tasks[0].dueDate)
        assertNull(restored.tasks[1].dueTime)
        assertEquals(9000L, restored.tasks[2].deletedAt)
        val ics = PortableTodoCalendar.export(restored)
        assertEquals(2, ics.exportedCount)
        assertTrue(ics.text.contains("DUE;VALUE=DATE:20300712"))
        assertTrue(ics.losses.any { it.taskId == deleted.id && it.code == "TOMBSTONE_OMITTED" })
    }

    @Test fun validationRejectsDuplicatesMissingListsAndSubtaskLoops() {
        val a = task()
        rejects("DUPLICATE_TASK_ID") { PortableTodoRules.validate(snapshot(a, a)) }
        rejects("MISSING_LIST") {
            PortableTodoRules.validate(snapshot(a.copy(listId = id("lost"))))
        }
        val b = task("child", parent = a.id)
        rejects("REFERENCE_CYCLE") {
            PortableTodoRules.validate(snapshot(a.copy(parentId = b.id), b))
        }
        rejects("MISSING_PARENT") {
            PortableTodoRules.validate(snapshot(b.copy(parentId = id("lost"))))
        }
        val another = snapshot(a, b).copy(
            lists = listOf(PortableTodoList(listId, "学习", 1, 1),
                PortableTodoList(id("other"), "其他", 2, 2)),
            tasks = listOf(a, b.copy(listId = id("other")))
        )
        // TodoStore v1 permits cross-list parents; a portable codec must not erase them.
        assertEquals(another, PortableTodoRules.validate(another))
        assertEquals(a.id, another.tasks[1].parentId)
    }

    @Test fun validationRejectsInvalidCivilTimeZoneAndSchemaUpgrade() {
        rejects("INVALID_DATE") {
            PortableTodoRules.validate(snapshot(task(date = "2030-02-30")))
        }
        rejects("INVALID_ZONE") {
            PortableTodoRules.validate(snapshot(task(zone = "America/NotAZone")))
        }
        rejects("DST_GAP") {
            PortableTodoRules.validate(snapshot(task(
                date = "2027-03-14", time = "02:30", zone = "America/New_York")))
        }
        rejects("REMINDER_NEEDS_TIME") {
            PortableTodoRules.validate(snapshot(task(time = null).copy(remind = true)))
        }
        rejects("UNSUPPORTED_SCHEMA") {
            PortableTodoJson.decode(
                PortableTodoJson.encode(snapshot(task())).replace(
                    "\"schemaVersion\": 1", "\"schemaVersion\": 99"))
        }
        rejects("UNEXPECTED_FIELDS") {
            PortableTodoJson.decode(
                PortableTodoJson.encode(snapshot(task())).replaceFirst(
                    "\"snapshotId\"", "\"mystery\": true, \"snapshotId\""))
        }
    }

    @Test fun malformedRepeatedKeysAndEscapedNamesNeverSilentlyOverrideExistingData() {
        val json = PortableTodoJson.encode(snapshot(task()))
        rejects("DUPLICATE_JSON_KEY") {
            PortableTodoJson.decode(json.replaceFirst(
                "\"schemaVersion\"", "\"schemaVersion\": 1, \"schemaVersion\""))
        }
        rejects("ESCAPED_JSON_KEY") {
            PortableTodoJson.decode(json.replaceFirst(
                "\"schemaVersion\"", "\"schemaVer\\u0073ion\""))
        }
        rejects("TRAILING_JSON") {
            PortableTodoJson.decode(json + "{}")
        }
    }

    @Test fun legacyMapperMatchesRealStoreWireButDoesNotInventOccurrenceIdsOrSortOrder() {
        val legacy = mapOf<String, Any?>(
            "id" to parentId, "title" to "读书", "detail" to "",
            "listId" to "inbox", "tags" to listOf("计划"),
            "priority" to 1L, "completedAt" to null,
            "dueDate" to null, "dueTime" to null, "zone" to "Etc/UTC",
            "repeatRule" to "", "parentId" to null,
            "linkedContentItemId" to null, "remind" to false,
            "snoozeUntil" to null,
            "createdAt" to 100L, "updatedAt" to 101L, "revision" to 1L,
            "scheduleState" to "off", "scheduledFor" to null
        )
        val mapped = PortableTodoLegacyRow.fromWire(legacy)
        assertNull(mapped.generatedFromId)
        assertNull(mapped.nextOccurrenceId)
        assertNull(mapped.sortOrder)
        assertEquals(1L, mapped.revision)
        assertEquals("inbox", mapped.listId)
    }

    @Test fun icsFoldUsesUtf8OctetsAndEscapesUntrustedLineBreaks() {
        val longText = "标题，" + "数学".repeat(65) + "\nINJECTED:FALSE"
        val view = PortableTodoCalendar.export(snapshot(
            task(title = longText, date = "2030-07-12", time = "09:30")))
        assertEquals(1, view.exportedCount)
        assertTrue(view.text.startsWith("BEGIN:VCALENDAR\r\nVERSION:2.0\r\n"))
        assertTrue(view.text.contains("\\nINJECTED:FALSE"))
        assertFalse(view.text.contains("\r\nINJECTED:FALSE"))
        for (line in view.text.split("\r\n").filter { it.isNotEmpty() }) {
            assertTrue("fold >75 bytes: " + line,
                line.toByteArray(StandardCharsets.UTF_8).size <= 75)
        }
        assertTrue(view.text.contains("DUE:20300712T013000Z")) // Asia/Shanghai
        assertTrue(view.losses.any { it.code == "ORIGINAL_IANA_ZONE_NOT_ROUNDTRIPPABLE" })
    }

    @Test fun ambiguousDstDoesNotChooseAnArbitraryUtcDueAndRecurringIsNotRrule() {
        val recurring = task(
            date = "2027-11-07", time = "01:30", zone = "America/New_York"
        ).copy(repeatRule = "weekly")
        val view = PortableTodoCalendar.export(snapshot(recurring))
        assertFalse(view.text.contains("DUE:"))
        assertFalse(view.text.contains("RRULE:"))
        assertTrue(view.losses.any { it.code == "AMBIGUOUS_DST_DUE_OMITTED" })
        assertTrue(view.losses.any { it.code == "COMPLETION_DRIVEN_REPEAT_NOT_RRULE" })
    }

    @Test fun icsImportAlwaysReportsLossAndCannotOverwriteJsonAuthority() {
        val text = PortableTodoCalendar.export(snapshot(task())).text
        val preview = PortableTodoCalendar.preflightImport(text)
        assertEquals(1, preview.recognizedVtodos)
        assertFalse(preview.canReplaceExisting)
        assertTrue(preview.warnings.contains("EXISTING_TASKS_MUST_NOT_BE_OVERWRITTEN"))
        rejects("INVALID_ICS") { PortableTodoCalendar.preflightImport("not an ics") }
        rejects("INVALID_VTODO") { PortableTodoCalendar.preflightImport(
            "BEGIN:VCALENDAR\r\nVERSION:2.0\r\nBEGIN:VTODO\r\nSUMMARY:bad\r\n" +
                "END:VTODO\r\nEND:VCALENDAR\r\n") }
    }

    @Test fun reminderPlanIsIdempotentAndHandlesRestartDeletionAndRevokedGrant() {
        val active = task()
        val data = snapshot(active)
        val fileHead = PortableTodoRules.sha256Utf8("activated-user-file-head")
        fun plan(previous: List<PortableTodoAlarmReceipt> = emptyList(),
            source: PortableTodoSnapshot? = data, state: String = "file_primary",
            reboot: Boolean = false) = PortableTodoReminderPlan.build(
                source, state, fileHead, previous, nowMillis = 1000,
                optedIn = true, notificationsGranted = true, exactAllowed = false,
                rearmAfterBoot = reboot
            )
        val initial = plan()
        assertEquals(1, initial.arm.size)
        assertFalse(initial.arm.single().exactIfAllowed)
        val request = initial.arm.single()
        val receipt = PortableTodoAlarmReceipt(
            request.itemId, request.itemRevision, request.triggerAt,
            request.authorityHeadSha256, request.nextScheduleGeneration
        )
        assertEquals(1L, receipt.scheduleGeneration)
        assertTrue(plan(listOf(receipt)).arm.isEmpty())
        val reboot = plan(listOf(receipt), reboot = true)
        assertEquals(setOf(active.id), reboot.cancelIds)
        assertEquals(2L, reboot.arm.single().nextScheduleGeneration)
        val removed = plan(listOf(receipt), source = snapshot())
        assertEquals(setOf(active.id), removed.cancelIds)
        assertTrue(removed.arm.isEmpty())
        val revoked = plan(listOf(receipt), source = null, state = "permission_lost")
        assertEquals("AUTHORITY_UNAVAILABLE", revoked.blocked)
        assertEquals(setOf(active.id), revoked.cancelIds)
        val denied = PortableTodoReminderPlan.build(
            data, "file_primary", fileHead, listOf(receipt), nowMillis = 1000,
            optedIn = true, notificationsGranted = false, exactAllowed = false
        )
        assertEquals("NOTIFICATION_PERMISSION_REQUIRED", denied.blocked)
        assertEquals(setOf(active.id), denied.cancelIds)
        val legacy = plan(listOf(receipt), state = "legacy_authority")
        assertEquals("NO_FILE_PRIMARY_RECEIPT", legacy.blocked)
        assertTrue(legacy.cancelIds.isEmpty()) // Never alter real legacy scheduling in B1
    }
}
