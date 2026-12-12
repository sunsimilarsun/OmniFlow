package dev.omniflow.todo

import java.util.Calendar
import java.util.GregorianCalendar
import java.util.Locale
import java.util.TimeZone

/** A local calendar day, intentionally not a trigger time or UTC timestamp. */
internal data class TaskDay(val year: Int, val month: Int, val day: Int) {
    init {
        require(year in 1900..9999 && month in 1..12) { "Invalid calendar year or month" }
        val leap = year % 4 == 0 && (year % 100 != 0 || year % 400 == 0)
        val lastDay = when (month) {
            2 -> if (leap) 29 else 28
            4, 6, 9, 11 -> 30
            else -> 31
        }
        require(day in 1..lastDay) { "Invalid calendar day" }
    }

    val key: Int get() = year * 10000 + month * 100 + day

    companion object {
        fun decode(key: Int) = TaskDay(key / 10000, key / 100 % 100, key % 100)

        fun at(
            millis: Long = System.currentTimeMillis(),
            zone: TimeZone = TimeZone.getDefault(),
            offsetDays: Int = 0,
        ): TaskDay {
            val calendar = GregorianCalendar(zone, Locale.ROOT)
            calendar.timeInMillis = millis
            if (offsetDays != 0) {
                calendar.set(Calendar.HOUR_OF_DAY, 12)
                calendar.add(Calendar.DATE, offsetDays)
            }
            return TaskDay(
                calendar.get(Calendar.YEAR),
                calendar.get(Calendar.MONTH) + 1,
                calendar.get(Calendar.DAY_OF_MONTH),
            )
        }
    }
}

internal const val TITLE_LIMIT = 120

/** The exact same constraints apply to user input, writes and recovered rows. */
internal fun checkedTitle(raw: String): String =
    raw.trim().also {
        require(it.isNotBlank() && it.length <= TITLE_LIMIT && it.none(Char::isISOControl)) {
            "Invalid task title"
        }
    }

internal data class Task(
    val key: String,
    val title: String,
    val due: TaskDay?,
    val done: Boolean,
    val revision: Long,
) {
    init {
        require(key.isNotBlank() && key.length <= 64)
        require(checkedTitle(title) == title && revision > 0)
    }
}

/** Only the most recent completion transition may be undone. */
internal data class Completion(
    val taskKey: String,
    val afterRevision: Long,
    val priorDone: Boolean,
)

internal data class Board(val tasks: List<Task>, val undo: Completion? = null) {
    init {
        if (undo != null) {
            val task = tasks.single { it.key == undo.taskKey }
            require(task.revision == undo.afterRevision && task.done != undo.priorDone)
        }
    }

    fun visible(filter: Filter, today: TaskDay): List<Task> = when (filter) {
        Filter.TODAY -> tasks.filter { it.due == today }
        Filter.ALL -> tasks
        Filter.UNDATED -> tasks.filter { it.due == null }
    }
}

internal enum class Filter { TODAY, ALL, UNDATED }

internal sealed interface Change {
    /** A draft keeps its unique key across rotation. A retried create cannot append a second row. */
    data class Save(
        val key: String,
        val expectedRevision: Long?,
        val title: String,
        val due: TaskDay?,
    ) : Change

    data class Toggle(val key: String, val expectedRevision: Long) : Change
    data class Undo(val receipt: Completion) : Change
    data class Dismiss(val receipt: Completion) : Change
}

internal class OutOfDate : IllegalStateException("Task version has changed")
