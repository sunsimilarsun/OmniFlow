package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test

class MediaRecentItemsTest {
    private data class Item(val id: String, val whenUpdated: Long)
    private fun selector(limit: Int) =
        MediaRecentItems<Item>(limit, { it.whenUpdated }, { it.id })

    @Test fun findsNewestEvenIfIndexCursorReturnsOldestFirst() {
        val selection = selector(5)
        (1..150).forEach { selection.offer(Item("id-$it", it.toLong())) }
        assertEquals(listOf("id-150", "id-149", "id-148", "id-147", "id-146"),
            selection.newestFirst().map { it.id })
    }

    @Test fun unsortedInputAndEqualTimesGiveStableOrder() {
        val selection = selector(3)
        listOf(
            Item("b", 3), Item("a", 3), Item("obsolete", 1),
            Item("latest", 9), Item("c", 3)
        ).forEach(selection::offer)
        assertEquals(listOf("latest", "c", "b"),
            selection.newestFirst().map { it.id })
    }

    @Test fun boundIsStrictAndZeroLimitDoesNotCrash() {
        val zero = selector(0)
        zero.offer(Item("ignored", 100))
        assertTrue(zero.newestFirst().isEmpty())
        val one = selector(1)
        (1..500).forEach { one.offer(Item("$it", it.toLong())) }
        assertEquals(listOf("500"), one.newestFirst().map { it.id })
    }

    @Test fun invalidLimitRejected() {
        try {
            selector(-1)
            fail("Negative max size must be rejected")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }
}
