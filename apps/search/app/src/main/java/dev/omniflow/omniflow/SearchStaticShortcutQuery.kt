package dev.omniflow.omniflow

import android.content.Context
import android.os.CancellationSignal
import android.os.Looper
import android.os.OperationCanceledException

/** Query one saved-reference snapshot, never scan APKs or execute an entry while typing.
 * The existing static store remains the only authority; no persistent index/cache is added.
 */
internal object SearchStaticShortcutQuery {
    data class Snapshot(val items: List<NativeLocalSearch.Item>,
                        val fields: Map<NativeLocalSearch.Item, List<String>>,
                        val truncated: Boolean)
    private data class Hit(val item: NativeLocalSearch.Item, val fields: List<String>)

    fun search(context: Context, query: String, cancellation: CancellationSignal,
               includeOwner: (String) -> Boolean): Snapshot =
        search(context, query, cancellation, true, includeOwner)

    fun search(context: Context, query: String, cancellation: CancellationSignal,
               includePhonetics: Boolean,
               includeOwner: (String) -> Boolean): Snapshot {
        check(Looper.myLooper() != Looper.getMainLooper()) { "静态入口检索必须在后台执行" }
        fun checkpoint() {
            cancellation.throwIfCanceled()
            if (Thread.currentThread().isInterrupted) throw OperationCanceledException()
        }
        checkpoint()
        val plan = SearchCandidatePolicy.plan(query)
        val refs = NativeStaticShortcutStore.load(context) // One read, even for multi-term queries.
        checkpoint()
        val readings = HashMap<String, String?>()
        fun reading(value: String): String? {
            checkpoint()
            if (!includePhonetics) return null
            if (!readings.containsKey(value)) readings[value] = NativeLocalSearch.readingForMatching(value)
            return readings[value]
        }
        val hits = refs.mapNotNull { ref ->
            checkpoint()
            if (!includeOwner(ref.owner)) return@mapNotNull null
            val fields = listOf(ref.label, ref.appLabel, ref.owner)
            val rank = SearchCandidatePolicy.rank(plan, fields, { term ->
                val queryReading = reading(term)
                listOfNotNull(
                    NativeAppNameMatcher.rank(term, ref.label, ref.owner, reading(ref.label), queryReading),
                    NativeAppNameMatcher.rank(term, ref.appLabel, ref.owner, reading(ref.appLabel), queryReading)
                ).minOrNull()
            }) ?: return@mapNotNull null
            Hit(NativeStaticShortcutStore.item(ref, rank), fields)
        }
        val chosen = SearchCandidatePolicy.select(hits, { it.item.rank },
            compareBy<Hit>({ SearchQueryBatchPolicy.fold(it.item.title) }, { it.item.routeRuleId.orEmpty() }),
            checkCancelled = ::checkpoint)
        checkpoint()
        return Snapshot(chosen.items.map { it.item }, chosen.items.associate { it.item to it.fields }, chosen.truncated)
    }
}
