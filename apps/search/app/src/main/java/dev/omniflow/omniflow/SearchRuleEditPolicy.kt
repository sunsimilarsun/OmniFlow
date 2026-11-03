package dev.omniflow.omniflow

/**
 * Reconcile an edit made from a settings snapshot with the latest persisted
 * rules. The catalog may have appended a source while Settings was open.
 *
 * - A change to exactly one unchanged rule can be applied by stable ID.
 * - A single append/deletion can be applied without dropping unrelated entries.
 * - Reordering, bulk imports and resets require an unchanged observed snapshot.
 * - A concurrent edit to the SAME rule always conflicts; never last-write-wins.
 *
 * Pure policy: caller owns synchronization, Android IO and full rule validation.
 */
internal object SearchRuleEditPolicy {
    enum class Operation { INCREMENTAL, REORDER, REPLACE_ALL }

    private fun conflict(): Nothing = throw IllegalStateException(
        "搜索来源已在其他页面改变，未覆盖新数据；请刷新来源后重试"
    )

    fun reconcile(
        observed: List<NativeRouteStore.Rule>,
        requested: List<NativeRouteStore.Rule>,
        latest: List<NativeRouteStore.Rule>,
        operation: Operation = Operation.INCREMENTAL
    ): List<NativeRouteStore.Rule> {
        // Bulk import/reset and explicit sorting are strict compare-and-swap,
        // not inferred from the shape of the resulting diff. A bulk import
        // changing only one row must never be silently rebased.
        if (operation != Operation.INCREMENTAL) {
            if (latest != observed) conflict()
            return requested
        }
        if (latest == observed) return requested
        if (requested == observed) return latest

        val observedIds = observed.map { it.id }
        val requestedIds = requested.map { it.id }
        if (observedIds.toSet().size != observed.size ||
            requestedIds.toSet().size != requested.size) conflict()

        val before = observed.associateBy { it.id }
        val after = requested.associateBy { it.id }
        val deleted = observedIds.filterNot { it in after }
        val added = requestedIds.filterNot { it in before }
        val modified = observedIds.filter { id ->
            id in after && before[id] != after[id]
        }
        val currentById = latest.associateBy { it.id }

        // Replace one rule without touching unrelated newly added sources.
        if (added.isEmpty() && deleted.isEmpty() &&
            modified.size == 1 && requestedIds == observedIds) {
            val id = modified.single()
            if (currentById[id] != before[id]) conflict()
            return latest.map { if (it.id == id) after.getValue(id) else it }
        }

        // The settings Add dialog always appends. Never reinsert a stale ID.
        if (added.size == 1 && deleted.isEmpty() && modified.isEmpty() &&
            requestedIds.dropLast(1) == observedIds &&
            requestedIds.last() == added.single()) {
            if (added.single() in currentById) conflict()
            return latest + after.getValue(added.single())
        }

        // Only delete a rule which is still byte-for-byte the one confirmed.
        if (deleted.size == 1 && added.isEmpty() && modified.isEmpty() &&
            requestedIds == observedIds.filterNot { it == deleted.single() }) {
            val id = deleted.single()
            if (currentById[id] != before[id]) conflict()
            return latest.filterNot { it.id == id }
        }

        // A stale reorder, complete JSON import or restore is never rebased.
        conflict()
    }
}
