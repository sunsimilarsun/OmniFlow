package dev.omniflow.omniflow

import java.util.PriorityQueue

/**
 * Select the newest N records from an arbitrarily ordered persistent cursor.
 * A bounded min-heap avoids keeping the entire download library in memory.
 * The caller handles deduplication against active DownloadManager records.
 */
internal class MediaRecentItems<T>(
    private val limit: Int,
    private val updatedAt: (T) -> Long,
    private val id: (T) -> String
) {
    init { require(limit >= 0) { "limit must not be negative" } }

    private val oldestFirst = compareBy<T> { updatedAt(it) }.thenBy { id(it) }
    private val heap = PriorityQueue(oldestFirst)

    fun offer(item: T) {
        if (limit == 0) return
        if (heap.size < limit) {
            heap.offer(item)
        } else if (oldestFirst.compare(item, heap.peek()) > 0) {
            heap.poll()
            heap.offer(item)
        }
    }

    fun newestFirst(): List<T> = heap.toList().sortedWith(oldestFirst.reversed())
}
