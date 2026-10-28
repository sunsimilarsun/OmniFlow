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
internal data class PortableTodoIcsItemPreview(
    val uid: String,
    val nativeTaskId: String?,
    val title: String,
    val detail: String?,
    val dueValue: String?,
    val dueKind: String?,
    val status: String?,
    val ignoredProperties: List<String>
)

internal data class PortableTodoIcsImportPreflight(
    val recognizedVtodos: Int,
    val warnings: List<String>,
    /** Always false: ICS is a lossy projection, NEVER a full-fidelity tasks.json replacement. */
    val canReplaceExisting: Boolean = false,
    /** All fields are partial and untrusted; no TodoTask can be built from this preview. */
    val previews: List<PortableTodoIcsItemPreview> = emptyList()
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

    private fun unescapeText(value: String): String {
        val out = StringBuilder()
        var index = 0
        while (index < value.length) {
            val ch = value[index++]
            if (ch == '\\') {
                if (index >= value.length) reject("INVALID_ICS_ESCAPE")
                when (val escape = value[index++]) {
                    'n', 'N' -> out.append('\n')
                    '\\', ';', ',' -> out.append(escape)
                    else -> reject("INVALID_ICS_ESCAPE")
                }
            } else {
                if (ch.code < 32 && ch != '\t') reject("INVALID_ICS_CONTROL")
                out.append(ch)
            }
        }
        return out.toString()
    }

    /**
     * Read-only VTODO preview. Never fills missing Todo-specific fields with
     * defaults, and never mutates existing user tasks or Android Calendar.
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
                val appended = lines.last() + line.substring(1)
                if (appended.toByteArray(StandardCharsets.UTF_8).size > 65_536)
                    reject("INVALID_ICS_LINE")
                lines[lines.lastIndex] = appended
            } else {
                if (line.isEmpty() || line.toByteArray(StandardCharsets.UTF_8).size > 65_536)
                    reject("INVALID_ICS_LINE")
                lines += line
            }
        }
        if (lines.firstOrNull() != "BEGIN:VCALENDAR" ||
            lines.lastOrNull() != "END:VCALENDAR" ||
            lines.count { it == "VERSION:2.0" } != 1) reject("INVALID_ICS")

        val previews = mutableListOf<PortableTodoIcsItemPreview>()
        val warnings = mutableSetOf(
            "ICS_ONLY_INTEROPERABILITY_VIEW",
            "REPEAT_REMINDER_LIST_COMPLETION_PARENT_AND_SOURCE_MAY_BE_MISSING",
            "EXISTING_TASKS_MUST_NOT_BE_OVERWRITTEN"
        )
        val seenUid = mutableSetOf<String>()
        val taskUuid = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")
        var active = false
        var props = mutableMapOf<String, String>()
        var ignored = mutableListOf<String>()
        for (i in 1 until lines.lastIndex) {
            val line = lines[i]
            when {
                line == "BEGIN:VTODO" -> {
                    if (active) reject("NESTED_VTODO")
                    active = true
                    props = mutableMapOf()
                    ignored = mutableListOf()
                }
                line == "END:VTODO" -> {
                    if (!active) reject("INVALID_VTODO")
                    val uid = props["UID"] ?: reject("INVALID_VTODO")
                    val title = props["SUMMARY"] ?: reject("INVALID_VTODO")
                    if (uid.isBlank() || uid.length > 256 || title.isBlank() ||
                        !seenUid.add(uid)) reject("INVALID_VTODO")
                    val native = uid.removeSuffix("@omniflow.local").takeIf {
                        uid.endsWith("@omniflow.local") && taskUuid.matches(it)
                    }
                    previews += PortableTodoIcsItemPreview(
                        uid = uid, nativeTaskId = native,
                        title = unescapeText(title),
                        detail = props["DESCRIPTION"]?.let(::unescapeText),
                        dueValue = props["DUE"] ?: props["DUE;VALUE=DATE"],
                        dueKind = when {
                            "DUE;VALUE=DATE" in props -> "date"
                            "DUE" in props -> "utc_datetime"
                            else -> null
                        },
                        status = props["STATUS"],
                        ignoredProperties = ignored.distinct()
                    )
                    if (previews.size > 20_000) reject("TOO_MANY_VTODOS")
                    if (ignored.isNotEmpty()) warnings += "ICS_PROPERTIES_NOT_IMPORTED"
                    active = false
                }
                line.startsWith("BEGIN:") || line.startsWith("END:") ->
                    reject("UNSUPPORTED_ICS_COMPONENT")
                !line.contains(':') -> reject("INVALID_ICS_LINE")
                active -> {
                    val key = line.substringBefore(':')
                    val value = line.substringAfter(':')
                    if (key in setOf("UID", "SUMMARY", "DESCRIPTION",
                            "DUE", "DUE;VALUE=DATE", "STATUS")) {
                        if (key in props) reject("DUPLICATE_ICS_PROPERTY")
                        if (key.startsWith("DUE") &&
                            ("DUE" in props || "DUE;VALUE=DATE" in props))
                            reject("DUPLICATE_ICS_PROPERTY")
                        if (key == "UID" && (value.isBlank() || value.length > 256))
                            reject("INVALID_UID")
                        val dueParser = SimpleDateFormat(
                            if (key == "DUE") "yyyyMMdd'T'HHmmss'Z'" else "yyyyMMdd",
                            Locale.ROOT
                        ).apply {
                            isLenient = false
                            timeZone = TimeZone.getTimeZone("UTC")
                        }
                        if (key == "DUE;VALUE=DATE" || key == "DUE") {
                            val validShape = if (key == "DUE")
                                Regex("[0-9]{8}T[0-9]{6}Z").matches(value)
                            else Regex("[0-9]{8}").matches(value)
                            if (!validShape || runCatching {
                                dueParser.parse(value)
                            }.getOrNull() == null) reject("INVALID_ICS_DUE")
                        }
                        props[key] = value
                    } else {
                        ignored += key.take(80)
                        if (key.startsWith("DUE;")) warnings += "UNSUPPORTED_ICS_DUE_ENCODING"
                    }
                }
                // Top-level VCALENDAR properties are metadata, never user tasks.
                else -> Unit
            }
        }
        if (active) reject("UNCLOSED_VTODO")
        return PortableTodoIcsImportPreflight(
            recognizedVtodos = previews.size,
            warnings = warnings.toList(), previews = previews
        )
    }
}
