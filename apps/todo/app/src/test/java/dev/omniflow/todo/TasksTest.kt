package dev.omniflow.todo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.time.Instant
import java.util.TimeZone

class TasksTest {
    @Test
    fun titleValidationHappensBeforeAWrite() {
        assertEquals("取书", checkedTitle("  取书　"))
        assertEquals(120, checkedTitle("字".repeat(120)).length)
        for (invalid in listOf("", "　 ", "a\u0000b", "a\nb", "字".repeat(121))) {
            assertThrows(IllegalArgumentException::class.java) { checkedTitle(invalid) }
        }
    }

    @Test
    fun calendarBoundariesAreStrict() {
        for (key in listOf(19000101, 20000229, 20280229, 21000301, 99991231)) {
            assertEquals(key, TaskDay.decode(key).key)
        }
        for (key in listOf(0, 18991231, 19000229, 20250229, 20260431, 20261301, 21000229)) {
            assertThrows(IllegalArgumentException::class.java) { TaskDay.decode(key) }
        }
    }

    @Test
    fun oneInstantMayBelongToDifferentLocalDates() {
        val millis = Instant.parse("2026-12-31T16:00:00Z").toEpochMilli()
        val shanghai = TimeZone.getTimeZone("Asia/Shanghai")
        val losAngeles = TimeZone.getTimeZone("America/Los_Angeles")
        assertEquals(20261231, TaskDay.at(millis - 1, shanghai).key)
        assertEquals(20270101, TaskDay.at(millis, shanghai).key)
        assertEquals(20261231, TaskDay.at(millis, losAngeles).key)
    }

    @Test
    fun tomorrowUsesTheLocalCalendarOnShortAndLongDays() {
        val zone = TimeZone.getTimeZone("America/Los_Angeles")
        val spring = Instant.parse("2026-03-08T07:30:00Z").toEpochMilli()
        val fall = Instant.parse("2026-11-01T07:30:00Z").toEpochMilli()
        assertEquals(20260308, TaskDay.at(spring, zone, 1).key)
        assertEquals(20261102, TaskDay.at(fall, zone, 1).key)
        val newYear = Instant.parse("2026-12-31T17:30:00Z").toEpochMilli()
        assertEquals(20270101, TaskDay.at(newYear, zone, 1).key)
    }

    @Test
    fun todayIsAnExactDayNotAnOverdueOrUndatedBucket() {
        val today = TaskDay(2026, 12, 12)
        val rows = listOf(
            Task("old", "过去", TaskDay(2026, 12, 11), false, 1),
            Task("a", "今天", today, false, 1),
            Task("b", "已完成", today, true, 2),
            Task("later", "明天", TaskDay(2026, 12, 13), false, 1),
            Task("none", "未排期", null, false, 1),
        )
        val board = Board(rows)
        assertEquals(listOf("a", "b"), board.visible(Filter.TODAY, today).map { it.key })
        assertEquals(rows, board.visible(Filter.ALL, today))
        assertEquals(listOf(rows.last()), board.visible(Filter.UNDATED, today))
    }
}
