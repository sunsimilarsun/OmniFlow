package dev.omniflow.omniflow.content

/**
 * User-resolved same-line-number conflicts only. Inserts/deletes changing the
 * total line count and large documents are explicitly unsupported: presenting
 * a plausible automatic merge would risk silently dropping a line.
 *
 * Every changed line requires an explicit selection of BASE, ROOM or EXTERNAL.
 * No existing file is written: a caller may create only a new draft NOTE.
 */
internal object ExternalNoteManualMerge {
    const val FORMAT = "omniflow.external-manual-line-merge.v1"
    private const val MAX_LINES = 80
    private const val MAX_CHANGED = 40
    private const val MAX_LENGTH = 12000
    enum class Choice { BASE, ROOM, EXTERNAL }
    data class Line(
        val index: Int, val baseline: String,
        val room: String, val external: String
    )
    data class Plan(
        val eligible: Boolean, val reason: String,
        val lines: List<Line>
    )
    fun plan(base: String?, room: String, external: String?): Plan {
        if (base == null || external == null) return Plan(false, "NO_TRUSTED_BASE", emptyList())
        if (listOf(base, room, external).any { it.length > MAX_LENGTH })
            return Plan(false, "TEXT_TOO_LARGE", emptyList())
        val a = base.split('\n')
        val b = room.split('\n')
        val c = external.split('\n')
        if (a.size != b.size || a.size != c.size)
            return Plan(false, "LINE_INSERT_OR_DELETE", emptyList())
        if (a.size > MAX_LINES) return Plan(false, "TOO_MANY_LINES", emptyList())
        val differing = a.indices.filter { a[it] != b[it] || a[it] != c[it] }
        if (differing.size > MAX_CHANGED)
            return Plan(false, "TOO_MANY_CHANGES", emptyList())
        if (differing.isEmpty()) return Plan(false, "UNCHANGED", emptyList())
        return Plan(true, "EXPLICIT_SELECTION_REQUIRED", differing.map {
            Line(it, a[it], b[it], c[it])
        })
    }
    fun wire(plan: Plan): Map<String, Any?> = mapOf(
        "format" to FORMAT, "eligible" to plan.eligible,
        "reason" to plan.reason,
        "lines" to plan.lines.map {
            mapOf("index" to it.index, "lineNumber" to it.index + 1,
                "baseline" to it.baseline, "room" to it.room, "external" to it.external)
        }, "canAutoMerge" to false, "requiresEverySelection" to true
    )

    fun apply(base: String, room: String, external: String,
        choices: List<String>): String {
        val plan = plan(base, room, external)
        require(plan.eligible) { "EXTERNAL_MERGE_" + plan.reason }
        require(choices.size == plan.lines.size) { "EXTERNAL_MERGE_CHOICE_COUNT" }
        val lines = base.split('\n').toMutableList()
        for ((pos, line) in plan.lines.withIndex()) {
            val choice = try { Choice.valueOf(choices[pos]) }
                catch (_: IllegalArgumentException) {
                    throw IllegalArgumentException("EXTERNAL_MERGE_CHOICE_INVALID")
                }
            lines[line.index] = when (choice) {
                Choice.BASE -> line.baseline
                Choice.ROOM -> line.room
                Choice.EXTERNAL -> line.external
            }
        }
        val merged = lines.joinToString("\n")
        require(merged.isNotBlank() &&
            merged.toByteArray(Charsets.UTF_8).size <= ContentContract.MAX_BODY_BYTES) {
            "EXTERNAL_MERGE_CONTENT_INVALID"
        }
        return merged
    }
}
