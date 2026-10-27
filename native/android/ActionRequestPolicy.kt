package dev.omniflow.omniflow

/** Pure guard used by the native action bridge and JVM tests; no Activity. */
internal object ActionRequestPolicy {
    private val planId = Regex("a-[A-Za-z0-9_-]{24}")
    fun validPlan(id: String?, revision: Int?): Boolean =
        id != null && planId.matches(id) && revision != null && revision > 0

    fun alarmTimeIsFutureToday(
        hour: Int, minute: Int, localHour: Int, localMinute: Int
    ): Boolean =
        hour in 0..23 && minute in 0..59 &&
            localHour in 0..23 && localMinute in 0..59 &&
            (hour > localHour || hour == localHour && minute > localMinute)

    fun allowedNativeAction(id: String?): Boolean =
        id in setOf("open_app", "search", "alarm", "calendar_draft", "copy_text")
}
