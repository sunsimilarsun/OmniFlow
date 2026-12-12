package dev.omniflow.rss

import java.io.IOException
import java.io.InputStream
import java.util.Locale

enum class Shelf { ALL, UNREAD, READ, SAVED }

data class Flags(val read: Boolean = false, val saved: Boolean = false)

data class Snapshot(
    val subscriptions: Map<Source, Subscription> = emptyMap(),
    val problems: Map<Source, FeedException.Problem> = emptyMap(),
) {
    val items = subscriptions.values.flatMap { it.items }.sortedByDescending { it.publishedAt }

    fun select(source: Source?, query: String): List<Article> {
        val terms = query.trim().lowercase(Locale.ROOT).split(Regex("\\s+")).filter(String::isNotEmpty)
        return items.filter { article ->
            (source == null || article.source == source) && terms.all { term ->
                article.title.contains(term, ignoreCase = true) ||
                    article.summary.contains(term, ignoreCase = true) ||
                    article.publication.contains(term, ignoreCase = true)
            }
        }
    }
}

fun Shelf.accepts(flags: Flags) = when (this) {
    Shelf.ALL -> true
    Shelf.UNREAD -> !flags.read
    Shelf.READ -> flags.read
    Shelf.SAVED -> flags.saved
}

/** A source replaces its previous snapshot only after the entire XML document validates. */
class Library(private val open: (String) -> InputStream) {
    fun load(previous: Snapshot = Snapshot(), damaged: Boolean = false): Snapshot {
        val feeds = previous.subscriptions.toMutableMap()
        val errors = mutableMapOf<Source, FeedException.Problem>()
        for (source in Source.entries) {
            val path = if (damaged && source == Source.COAST) "feeds/coast-truncated.rss" else source.asset
            try {
                feeds[source] = open(path).use { FeedParser.parse(source, it) }
            } catch (failure: FeedException) {
                errors[source] = failure.problem
            } catch (_: IOException) {
                errors[source] = FeedException.Problem.UNAVAILABLE
            }
        }
        return Snapshot(feeds.toMap(), errors.toMap())
    }
}
