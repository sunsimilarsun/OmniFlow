package dev.omniflow.omniflow

import dev.omniflow.omniflow.NativeSystemShortcutStore.Ref

/** Desired is the portable, ordered user configuration. Only active is used by launch callers. */
internal data class SearchSystemRefSnapshot(val active: List<Ref>, val desired: List<Ref>) {
    init {
        val keys = desired.map { it.key }.toSet()
        require(desired.size <= 128 && keys.size == desired.size && active.distinctBy { it.key }.size == active.size &&
            active.all { it.key in keys }) { "系统快捷入口清单不完整或超出上限" }
    }

    val pending: List<Ref> get() = desired.filterNot(active.toHashSet()::contains)

    /** A user editing the active list replaces or removes the matching pending update. */
    fun afterLocalEdit(updated: List<Ref>): List<Ref> {
        val old = active.associateBy(Ref::key)
        val fresh = updated.associateBy(Ref::key)
        val kept = desired.mapNotNull { ref ->
            if (old[ref.key] != fresh[ref.key]) fresh[ref.key] else ref
        }
        val keptKeys = kept.mapTo(hashSetOf(), Ref::key)
        return kept + updated.filterNot { it.key in keptKeys }
    }
}

internal data class SearchSystemRefPlan(
    val snapshot: SearchSystemRefSnapshot,
    val rows: List<SearchImportPolicy.Difference<Ref>>,
    val unavailable: Map<String, String>
) {
    companion object {
        fun prepare(before: SearchSystemRefSnapshot, incoming: List<Ref>, mode: SearchImportPolicy.Mode,
                    unavailableReason: (Ref) -> String?): SearchSystemRefPlan {
            val merge = SearchImportPolicy.plan(before.desired, incoming, Ref::key, mode, 128)
            val active = before.active.associateBy(Ref::key)
            val selected = incoming.mapTo(hashSetOf(), Ref::key)
            val unavailable = linkedMapOf<String, String>()
            val resolved = merge.merged.mapNotNull { desired ->
                val previous = active[desired.key]
                when {
                    desired == previous || desired.key !in selected -> previous
                    else -> {
                        val reason = unavailableReason(desired)
                        if (reason == null) desired else {
                            unavailable[desired.key] = reason
                            previous // A deferred label change must preserve the current pin/active record.
                        }
                    }
                }
            }
            return SearchSystemRefPlan(SearchSystemRefSnapshot(resolved, merge.merged), merge.rows, unavailable)
        }
    }
}
