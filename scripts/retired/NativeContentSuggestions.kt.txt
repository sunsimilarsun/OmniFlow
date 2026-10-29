package dev.omniflow.omniflow

import android.content.Context
import android.os.CancellationSignal
import dev.omniflow.omniflow.content.ContentDatabase
import dev.omniflow.omniflow.content.ContentRejected
import dev.omniflow.omniflow.content.ContentRepository

/**
 * Router-side read adapter over the one B05 database. Called only on a search
 * worker, never from Router/Home startup. Full text is always FTS4-backed.
 * Phonetics cover at most the latest 120 note title/tag projections, not bodies.
 */
internal object NativeContentSuggestions {
    data class Hit(
        val itemId: String,
        val kind: String,
        val title: String,
        val subtitle: String,
        val matchType: String,
        val rank: Int
    )
    data class Result(val hits: List<Hit>, val indexStatus: String)

    fun search(
        context: Context, query: String, includeContent: Boolean, includeMemos: Boolean,
        cancellation: CancellationSignal?,
        reading: (String) -> String?
    ): Result {
        if (!includeContent && !includeMemos) return Result(emptyList(), "disabled")
        cancellation?.throwIfCanceled()
        return try {
            val db = ContentDatabase.instance(context.applicationContext)
            val repo = ContentRepository(db)
            val args = mutableMapOf<String, Any?>("query" to query, "limit" to 18)
            when {
                includeMemos && !includeContent -> args["kind"] = "note"
                includeContent && !includeMemos -> args["excludeKind"] = "note"
            }
            val page = repo.execute("search", args)
            cancellation?.throwIfCanceled()
            val candidates = (page["items"] as? List<*>).orEmpty().mapNotNull { raw ->
                val fields = raw as? Map<*, *> ?: return@mapNotNull null
                val itemId = fields["itemId"] as? String ?: return@mapNotNull null
                val title = fields["title"] as? String ?: return@mapNotNull null
                val kind = fields["kind"] as? String ?: return@mapNotNull null
                if (kind == "note" && !includeMemos || kind != "note" && !includeContent)
                    return@mapNotNull null
                val directRank = NativeAppNameMatcher.rank(query, title, "") ?: 12
                Hit(itemId, if (kind == "note") "memo" else "content", title,
                    (fields["snippet"] as? String).orEmpty().take(120),
                    if (directRank <= 2) "标题" else "全文", directRank)
            }
            val hits = linkedMapOf<String, Hit>()
            candidates.forEach { hits[it.itemId] = it }

            // A bounded in-memory *candidate* projection. No private app data,
            // no body column, no extra Room/SQLite store, no global scan.
            val phoneticQuery = query.any { it in 'a'..'z' || it in 'A'..'Z' }
                && query.none { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.HAN }
            if (includeMemos && phoneticQuery) {
                for (candidate in db.contentDao().memoTitleTagCandidates(120)) {
                    cancellation?.throwIfCanceled()
                    if (hits.containsKey(candidate.itemId)) continue
                    val titleRank = NativeAppNameMatcher.rank(
                        query, candidate.title, "", reading(candidate.title))
                    val tagRank = candidate.tags.split(" | ").mapNotNull { tag ->
                        if (tag.isBlank()) null else NativeAppNameMatcher.rank(
                            query, tag, "", reading(tag))
                    }.minOrNull()
                    val rank = listOfNotNull(titleRank, tagRank?.plus(2)).minOrNull()
                        ?: continue
                    hits[candidate.itemId] = Hit(candidate.itemId, "memo",
                        candidate.title, candidate.tags.take(120),
                        if (titleRank != null && titleRank == rank) "标题拼音" else "标签拼音",
                        rank + 3)
                }
            }
            Result(hits.values.sortedWith(compareBy<Hit>({ it.rank }, { it.title }))
                .take(16), page["indexStatus"] as? String ?: "unavailable")
        } catch (error: android.os.OperationCanceledException) {
            throw error
        } catch (error: ContentRejected) {
            if (error.code == "QUERY_NO_TERMS")
                Result(emptyList(), "ready")
            else Result(emptyList(), "unavailable")
        } catch (_: Exception) {
            // Unknown Room schema, migration or provider failures must remain
            // visible as unavailable; never claim an empty library.
            Result(emptyList(), "unavailable")
        }
    }
}
