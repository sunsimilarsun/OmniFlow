package dev.omniflow.actions

import org.junit.Assert.*
import org.junit.Test
import java.util.Calendar

class ActionsZipPolicyTest {
    private val now = 1793000000000L

    private fun draft(kind: ActionKind, args: Map<String, String>): ActionDraft =
        ActionDraft("550e8400-e29b-41d4-a716-446655440000", kind, "示例", args)

    private fun reject(code: String, block: () -> Unit) {
        try { block(); fail("Expected $code") }
        catch (error: ActionRejected) { assertEquals(code, error.code) }
    }

    @Test fun explicitLocalCopyOnly() {
        val d = draft(ActionKind.COPY_TEXT, mapOf("text" to "你好"))
        ActionsZipPolicy.validate(d, now)
        assertEquals(ActionsZipPolicy.fingerprint(d), ActionsZipPolicy.fingerprint(d.copy()))
        reject("INVALID_ARGUMENTS") {
            ActionsZipPolicy.validate(d.copy(args = d.args + ("shell" to "rm -rf /")), now)
        }
        reject("INVALID_ARGUMENTS") {
            ActionsZipPolicy.validate(d.copy(args = mapOf("text" to "\u0000")), now)
        }
    }

    @Test fun noGenericIntentsOrUnboundedTargets() {
        reject("INVALID_TARGET") {
            ActionsZipPolicy.validate(draft(ActionKind.OPEN_APP, mapOf("package" to "intent://x")), now)
        }
        reject("INVALID_TARGET") {
            ActionsZipPolicy.validate(draft(ActionKind.OPEN_APP,
                mapOf("package" to "dev.omniflow.omniflow")), now)
        }
        ActionsZipPolicy.validate(draft(ActionKind.OPEN_APP,
            mapOf("package" to "com.example.calendar")), now)
    }

    @Test fun rejectUnsafeOrAmbiguousUrl() {
        for (bad in listOf("file:///private", "javascript:alert(1)",
            "intent://example", "https://u:p@example.com", "https://example.com/#part",
            "https://example.com\\@evil.net", "http://")) {
            reject("INVALID_URL") {
                ActionsZipPolicy.validate(draft(ActionKind.OPEN_URL_EXTERNAL,
                    mapOf("url" to bad, "package" to "com.example.browser")), now)
            }
        }
        ActionsZipPolicy.validate(draft(ActionKind.OPEN_URL_EXTERNAL,
            mapOf("url" to "https://example.org/a?q=1", "package" to "org.example.web")), now)
    }

    @Test fun validFutureCalendarAndExpiration() {
        val args = mapOf("package" to "com.example.calendar", "title" to "会议",
            "startUtcMs" to (now + 3600000).toString(), "durationMinutes" to "60")
        ActionsZipPolicy.validate(draft(ActionKind.CALENDAR_DRAFT, args), now)
        reject("STALE_PLAN") {
            ActionsZipPolicy.validate(draft(ActionKind.CALENDAR_DRAFT,
                args + ("startUtcMs" to (now - 1).toString())), now)
        }
        reject("INVALID_ARGUMENTS") {
            ActionsZipPolicy.validate(draft(ActionKind.CALENDAR_DRAFT,
                args + ("durationMinutes" to "0")), now)
        }
    }

    @Test fun alarmOnlyLaterToday() {
        val cal = Calendar.getInstance().apply { timeInMillis = now }
        val hour = cal.get(Calendar.HOUR_OF_DAY)
        val minute = cal.get(Calendar.MINUTE)
        reject("STALE_PLAN") {
            ActionsZipPolicy.validate(draft(ActionKind.ALARM,
                mapOf("package" to "com.example.clock", "hour" to hour.toString(),
                    "minute" to minute.toString())), now)
        }
    }

    @Test fun fingerprintBindsRevisionAndAllParameters() {
        val d = draft(ActionKind.COPY_TEXT, mapOf("text" to "A"))
        assertNotEquals(ActionsZipPolicy.fingerprint(d),
            ActionsZipPolicy.fingerprint(d.copy(revision = 2)))
        assertNotEquals(ActionsZipPolicy.fingerprint(d),
            ActionsZipPolicy.fingerprint(d.copy(args = mapOf("text" to "B"))))
    }

    @Test fun requiresOpaqueUniqueIdentity() {
        reject("INVALID_ID") {
            ActionsZipPolicy.validate(ActionDraft("model-provided", ActionKind.COPY_TEXT,
                "草稿", mapOf("text" to "x")), now)
        }
        assertTrue(ActionsZipPolicy.validId(ActionsZipPolicy.newId()))
    }
}
