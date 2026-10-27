package dev.omniflow.omniflow

import android.content.Context
import android.os.CancellationSignal
import android.os.OperationCanceledException
import java.text.Normalizer
import java.util.Locale

/**
 * Read-only adapter over the single real TodoStore. Called solely on the
 * native local-search worker after user input and opt-in scope. No second DB.
 */
internal object NativeTodoSuggestions {
    data class Hit(
        val id: String, val title: String, val subtitle: String,
        val matchType: String, val rank: Int
    )
    data class Result(val hits: List<Hit>, val status: String)

    fun search(
        context: Context, query: String, cancellation: CancellationSignal?,
        reading: (String) -> String?, queryReading: String? = null
    ): Result {
        cancellation?.throwIfCanceled()
        return try {
            val store = TodoStore.get(context.applicationContext)
            val hits = linkedMapOf<String, Hit>()
            fun accept(candidate: TodoTitleCandidate) {
                val rank = NativeAppNameMatcher.rank(query, candidate.title, "",
                    reading(candidate.title), queryReading) ?: return
                val match = when (rank) {
                    0 -> "标题精确"; 1 -> "标题前缀"; 2 -> "标题包含"
                    4 -> "拼音全拼"; 5 -> "拼音前缀"
                    6 -> "拼音首字母"; 7 -> "首字母前缀"
                    8 -> "拼音包含"; else -> "标题匹配"
                }
                val detail = when {
                    candidate.completed -> "已完成"
                    candidate.dueDate != null -> "截止 " + candidate.dueDate
                    else -> "待办"
                }
                hits[candidate.id] = Hit(candidate.id, candidate.title,
                    "$detail · $match", match, rank)
            }
            for (candidate in store.searchTitleCandidates(query, 30)) {
                cancellation?.throwIfCanceled()
                accept(candidate)
            }
            val folded = Normalizer.normalize(query, Normalizer.Form.NFKC)
                .lowercase(Locale.ROOT)
            // Phonetic candidate reads are capped; direct title SQL search above
            // is not limited to the most-recent 160 task IDs.
            if (folded.any { it in 'a'..'z' }) {
                for (candidate in store.recentTitleCandidates(160)) {
                    cancellation?.throwIfCanceled()
                    if (candidate.id !in hits) accept(candidate)
                }
            }
            Result(hits.values.sortedWith(compareBy<Hit>({ it.rank }, { it.title }))
                .take(12), "ready")
        } catch (error: OperationCanceledException) {
            throw error
        } catch (_: Exception) {
            // Database corruption/migration/permissions are not "zero tasks".
            Result(emptyList(), "unavailable")
        }
    }
}
