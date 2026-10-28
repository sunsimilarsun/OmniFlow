package dev.omniflow.omniflow

import android.content.Context
import android.os.CancellationSignal
import androidx.annotation.Keep

/** Todo owns DB searches; Core only receives bounded, display-safe hits. */
@Keep
internal class NativeTodoSearchPortAdapter : NativeTodoSearchPort {
    override fun search(
        context: Context, query: String, cancellation: CancellationSignal?,
        reading: (String) -> String?, queryReading: String?
    ): TodoSearchResult {
        val found = NativeTodoSuggestions.search(
            context, query, cancellation, reading, queryReading
        )
        return TodoSearchResult(found.hits.map { hit ->
            TodoSearchHit(hit.id, hit.title, hit.subtitle, hit.matchType, hit.rank)
        }, found.status)
    }
}
