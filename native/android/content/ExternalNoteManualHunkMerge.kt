package dev.omniflow.omniflow.content

/**
 * Conservative, user-selected insert/delete hunk composer.
 *
 * We anchor ONLY on lines unique and identical in BASE, ROOM and EXTERNAL,
 * in the same order. Every intervening region is either identical in all
 * sources or explicitly selected as a whole. Repeated/moved lines are never
 * guessed to be unchanged anchors. This is NOT an automatic three-way merge.
 *
 * No SAF/Room writes here. Input comes from the already verified D1c snapshot,
 * baseline and fresh Room transaction. Output may be used ONLY to create a
 * distinct draft NOTE after an additional user confirmation.
 */
internal object ExternalNoteManualHunkMerge {
    const val FORMAT = "omniflow.external-manual-hunk-merge.v1"
    const val MAX_CHARS = 18000
    const val MAX_LINES = 160
    const val MAX_CHANGES = 20
    const val MAX_HUNK_LINES = 36

    enum class Choice { BASE, ROOM, EXTERNAL }
    data class Hunk(val index: Int, val baseStartLine: Int,
        val base: List<String>, val room: List<String>, val external: List<String>)
    private data class Region(val start: Int, val base: List<String>,
        val room: List<String>, val external: List<String>) {
        val changed get() = base != room || base != external
        val sizeWithinLimit get() = listOf(base, room, external).all { it.size <= MAX_HUNK_LINES }
    }
    data class Plan(val eligible: Boolean, val reason: String,
        val hunks: List<Hunk>, val commonAnchors: Int)

    private data class Inventory(val regions: List<Region>, val anchors: List<String>, val plan: Plan)

    private fun inspect(base: String?, room: String, external: String?): Inventory {
        if (base == null || external == null)
            return Inventory(emptyList(), emptyList(), Plan(false, "NO_TRUSTED_BASE", emptyList(), 0))
        if (listOf(base, room, external).any { it.length > MAX_CHARS })
            return Inventory(emptyList(), emptyList(), Plan(false, "TEXT_TOO_LARGE", emptyList(), 0))
        val a = base.split('\n')
        val b = room.split('\n')
        val c = external.split('\n')
        if (listOf(a, b, c).any { it.size > MAX_LINES })
            return Inventory(emptyList(), emptyList(), Plan(false, "TOO_MANY_LINES", emptyList(), 0))

        fun uniques(lines: List<String>): Map<String, Int> {
            val seen = mutableMapOf<String, Int>()
            val repeated = mutableSetOf<String>()
            for ((index, line) in lines.withIndex()) {
                if (seen.putIfAbsent(line, index) != null) repeated += line
            }
            repeated.forEach(seen::remove)
            return seen
        }
        val aUniq = uniques(a)
        val bUniq = uniques(b)
        val cUniq = uniques(c)
        val regionList = mutableListOf<Region>()
        val anchors = mutableListOf<String>()
        var ab = 0
        var bb = 0
        var cb = 0

        for ((i, line) in a.withIndex()) {
            if (aUniq[line] != i) continue
            val j = bUniq[line] ?: continue
            val k = cUniq[line] ?: continue
            if (i < ab || j < bb || k < cb) continue
            regionList += Region(ab + 1, a.subList(ab, i).toList(),
                b.subList(bb, j).toList(), c.subList(cb, k).toList())
            anchors += line
            ab = i + 1
            bb = j + 1
            cb = k + 1
        }
        regionList += Region(ab + 1, a.drop(ab), b.drop(bb), c.drop(cb))
        val changed = regionList.filter { it.changed }
        val summary = Plan(false, "UNSUPPORTED", emptyList(), anchors.size)
        if (changed.isEmpty()) return Inventory(regionList, anchors,
            summary.copy(reason = "UNCHANGED"))
        if (changed.size > MAX_CHANGES) return Inventory(regionList, anchors,
            summary.copy(reason = "TOO_MANY_HUNKS"))
        if (changed.any { !it.sizeWithinLimit }) return Inventory(regionList, anchors,
            summary.copy(reason = "HUNK_TOO_LARGE"))
        val hunks = changed.mapIndexed { index, region ->
            Hunk(index, region.start, region.base, region.room, region.external)
        }
        return Inventory(regionList, anchors,
            Plan(true, "EXPLICIT_HUNK_SELECTION_REQUIRED", hunks, anchors.size))
    }

    fun plan(base: String?, room: String, external: String?): Plan =
        inspect(base, room, external).plan

    fun wire(plan: Plan): Map<String, Any?> = mapOf(
        "format" to FORMAT, "eligible" to plan.eligible, "reason" to plan.reason,
        "commonAnchors" to plan.commonAnchors,
        "hunks" to plan.hunks.map {
            mapOf("index" to it.index, "baseStartLine" to it.baseStartLine,
                "baseline" to it.base, "room" to it.room, "external" to it.external)
        },
        "canAutoMerge" to false, "requiresEverySelection" to true,
        "canOverwriteOriginal" to false
    )

    fun apply(base: String, room: String, external: String, choices: List<String>): String {
        val inventory = inspect(base, room, external)
        val plan = inventory.plan
        require(plan.eligible) { "EXTERNAL_HUNK_" + plan.reason }
        require(choices.size == plan.hunks.size) { "EXTERNAL_HUNK_CHOICE_COUNT" }
        val output = mutableListOf<String>()
        var cursor = 0
        for ((index, region) in inventory.regions.withIndex()) {
            val selected: List<String> = if (!region.changed) region.base else {
                val choice = try { Choice.valueOf(choices[cursor++]) }
                catch (_: IllegalArgumentException) {
                    throw IllegalArgumentException("EXTERNAL_HUNK_CHOICE_INVALID")
                }
                when (choice) {
                    Choice.BASE -> region.base
                    Choice.ROOM -> region.room
                    Choice.EXTERNAL -> region.external
                }
            }
            output.addAll(selected)
            if (index < inventory.anchors.size) output += inventory.anchors[index]
        }
        val merged = output.joinToString("\n")
        require(merged.isNotBlank() &&
            merged.toByteArray(Charsets.UTF_8).size <= ContentContract.MAX_BODY_BYTES) {
            "EXTERNAL_HUNK_CONTENT_INVALID"
        }
        return merged
    }
}
