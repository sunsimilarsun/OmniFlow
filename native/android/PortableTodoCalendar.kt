package dev.omniflow.omniflow

import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

internal data class PortableTodoIcsLoss(val taskId: String?, val code: String)
internal data class PortableTodoIcsProjection(
    val text: String, val exportedCount: Int, val losses: List<PortableTodoIcsLoss>
)
internal data class PortableTodoIcsImportPreflight(
    val recognizedVtodos: Int,
    val warnings: List<String>,
    /** Always false: ICS is a lossy projection, NEVER a full-fidelity tasks.json replacement. */
    val canReplaceExisting: Boolean = false
)

/** RFC 5545 VTODO export: a one-way interoperability view, NOT Calendar Provider sync. */
internal object PortableTodoCalendar {
    private const val MAX_ICS_BYTES = 4 * 1024 * 1024
    private fun reject(code: String): Nothing = throw PortableTodoRejected(code)

    private fun stamp(ms: Long): String =
        SimpleDateFormat("yyyyMMdd'T'HHmmss'Z'", Locale.ROOT).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }.format(Date(ms))

    private fun escape(value: String): String = value.replace("\r\n", "\n")
        .replace("\r", "\n").replace("\\", "\\\\").replace(";", "\\;")
        .replace(",", "\\,").replace("\n", "\\n")

    /**
     * RFC 5545 folds content lines at <=75 UTF-8 OCTETS, not Unicode characters.
     * Never split a surrogate pair; continuation whitespace counts as one octet.
     */
    private fun fold(text: String): String {
        val sb = StringBuilder()
        var lineBytes = 0
        var cursor = 0
        while (cursor < text.length) {
            val cp = text.codePointAt(cursor)
            val piece = String(Character.toChars(cp))
            val bytes = piece.toByteArray(StandardCharsets.UTF_8).size
            if (lineBytes + bytes > 75) {
                sb.append("\r\n ")
                lineBytes = 1
            }
            sb.append(piece)
            lineBytes += bytes
            cursor += Character.charCount(cp)
        }
        return sb.toString()
    }

    fun export(snapshot: PortableTodoSnapshot): PortableTodoIcsProjection {
        PortableTodoRules.validate(snapshot)
        val losses = mutableListOf<PortableTodoIcsLoss>()
        val lines = mutableListOf(
            "BEGIN:VCALENDAR", "VERSION:2.0",
            "PRODID:-//OmniFlow//Portable Todo v1//EN",
            "CALSCALE:GREGORIAN"
        )
        var count = 0
        fun loss(task: PortableTodoTask, code: String) {
            losses += PortableTodoIcsLoss(task.id, code)
        }
        for (task in snapshot.tasks) {
            if (task.deletedAt != null) {
                loss(task, "TOMBSTONE_OMITTED")
                continue
            }
            ++count
            lines += "BEGIN:VTODO"
            lines += "UID:" + task.id + "@omniflow.local"
            lines += "DTSTAMP:" + stamp(task.updatedAt)
            lines += "SUMMARY:" + escape(task.title)
            if (task.detail.isNotEmpty()) lines += "DESCRIPTION:" + escape(task.detail)
            if (task.tags.isNotEmpty()) {
                lines += "CATEGORIES:" + task.tags.joinToString(",") { escape(it) }
                loss(task, "CATEGORIES_IMPORT_NOT_GUARANTEED")
            }
            if (task.completedAt != null) {
                lines += "STATUS:COMPLETED"
                lines += "COMPLETED:" + stamp(task.completedAt)
            } else {
                lines += "STATUS:NEEDS-ACTION"
            }
            task.parentId?.let {
                lines += "RELATED-TO;RELTYPE=PARENT:" + it + "@omniflow.local"
                loss(task, "SUBTASK_LINK_IMPORT_NOT_GUARANTEED")
            }
            if (task.dueDate == null) {
                loss(task, "UNDATED_TASK_HAS_NO_DUE")
            } else if (task.dueTime == null) {
                lines += "DUE;VALUE=DATE:" + task.dueDate.replace("-", "")
            } else {
                val instants = PortableTodoRules.wallClockInstants(
                    task.dueDate, task.dueTime, task.zone
                )
                if (instants.size == 1) {
                    // UTC is RFC5545 interoperable without an incomplete VTIMEZONE.
                    lines += "DUE:" + stamp(instants.single())
                    loss(task, "ORIGINAL_IANA_ZONE_NOT_ROUNDTRIPPABLE")
                } else {
                    // Legacy has no DST-overlap offset. Do not invent an instant.
                    loss(task, "AMBIGUOUS_DST_DUE_OMITTED")
                }
            }
            if (task.listId != "inbox") loss(task, "LIST_NOT_PROJECTED")
            if (task.priority != 1) loss(task, "PRIORITY_NOT_PROJECTED")
            if (task.linkedContentItemId != null) loss(task, "CONTENT_LINK_NOT_PROJECTED")
            if (task.remind) loss(task, "ALARM_NOT_PROJECTED")
            if (task.snoozeUntil != null) loss(task, "SNOOZE_NOT_PROJECTED")
            if (task.repeatRule.isNotEmpty()) {
                // SQLite v1 creates a NEW UUID only on completion. RFC RRULE would
                // incorrectly fabricate occurrences in third-party calendars.
                loss(task, "COMPLETION_DRIVEN_REPEAT_NOT_RRULE")
            }
            if (task.generatedFromId != null || task.nextOccurrenceId != null ||
                task.seriesId != null) loss(task, "OCCURRENCE_CHAIN_NOT_PROJECTED")
            if (task.sortOrder != null) loss(task, "SORT_ORDER_NOT_PROJECTED")
            lines += "END:VTODO"
        }
        lines += "END:VCALENDAR"
        val result = lines.joinToString("\r\n") { fold(it) } + "\r\n"
        if (result.toByteArray(StandardCharsets.UTF_8).size > MAX_ICS_BYTES)
            reject("ICS_TOO_LARGE")
        return PortableTodoIcsProjection(result, count, losses)
    }

    /**
     * Deliberately read-only. Provides a syntactic preflight and rejects malformed
     * calendar structure; callers must NOT merge VTODO into existing full tasks.
     */
    fun preflightImport(ics: String): PortableTodoIcsImportPreflight {
        if (ics.toByteArray(StandardCharsets.UTF_8).size > MAX_ICS_BYTES)
            reject("ICS_TOO_LARGE")
        if ('\u0000' in ics) reject("INVALID_ICS")
        val raw = ics.replace("\r\n", "\n").replace("\r", "\n")
            .split("\n").dropLastWhile { it.isEmpty() }
        val lines = mutableListOf<String>()
        for (line in raw) {
            if (line.startsWith(" ") || line.startsWith("\t")) {
                if (lines.isEmpty()) reject("INVALID_FOLD")
                lines[lines.lastIndex] = lines.last() + line.substring(1)
            } else {
                if (line.isEmpty() || line.toByteArray(StandardCharsets.UTF_8).size > 65_536)
                    reject("INVALID_ICS_LINE")
                lines += line
            }
        }
        if (lines.firstOrNull() != "BEGIN:VCALENDAR" ||
            lines.lastOrNull() != "END:VCALENDAR" ||
            lines.count { it == "VERSION:2.0" } != 1) reject("INVALID_ICS")
        var inside = false
        var count = 0
        var uid: String? = null
        var summary = false
        val ids = mutableSetOf<String>()
        for (i in 1 until lines.lastIndex) {
            val line = lines[i]
            when {
                line == "BEGIN:VTODO" -> {
                    if (inside) reject("NESTED_VTODO")
                    inside = true; uid = null; summary = false
                }
                line == "END:VTODO" -> {
                    if (!inside || uid == null || !summary || !ids.add(uid))
                        reject("INVALID_VTODO")
                    inside = false; count++
                }
                line.startsWith("BEGIN:") || line.startsWith("END:") ->
                    reject("UNSUPPORTED_ICS_COMPONENT")
                inside && line.startsWith("UID:") -> {
                    if (uid != null) reject("DUPLICATE_UID")
                    uid = line.substringAfter(":").takeIf { it.length in 1..256 }
                        ?: reject("INVALID_UID")
                }
                inside && line.startsWith("SUMMARY:") -> summary = true
                !line.contains(':') -> reject("INVALID_ICS_LINE")
            }
        }
        if (inside) reject("UNCLOSED_VTODO")
        return PortableTodoIcsImportPreflight(count, listOf(
            "ICS_ONLY_INTEROPERABILITY_VIEW",
            "REPEAT_REMINDER_LIST_COMPLETION_PARENT_AND_SOURCE_MAY_BE_MISSING",
            "EXISTING_TASKS_MUST_NOT_BE_OVERWRITTEN"
        ))
    }
}
