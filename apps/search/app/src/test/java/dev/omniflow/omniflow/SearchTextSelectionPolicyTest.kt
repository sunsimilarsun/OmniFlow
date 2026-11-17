package dev.omniflow.omniflow

import android.os.OperationCanceledException
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SearchTextSelectionPolicyTest {
    private val policy get() = SearchTextSelectionPolicy
    private fun pieces(text: String, characters: Boolean = false) = policy.segment(text, characters)
        .map { text.substring(it.start, it.end) }
    private fun rejects(action: () -> Unit) { assertTrue(runCatching(action).exceptionOrNull() is IllegalArgumentException) }

    @Test fun chineseUsesDictionaryWordsAndPreservesSourceRatherThanOneBlockPerHan() {
        val text = "我喜欢北京大学的自然语言处理。"
        val blocks = policy.segment(text)
        val words = blocks.map { text.substring(it.start, it.end) }
        assertTrue("ICU must return Chinese multi-character words: $words", words.count { it.length > 1 } >= 3)
        assertTrue(words.size < text.length)
        assertEquals(text, policy.combine(text, blocks, blocks.indices.toSet()))
        assertEquals(text.map(Char::toString), pieces(text, true))
    }

    @Test fun urlsEmailAndEnglishDigitIdentifiersStayWholeInBothModes() {
        val url = "https://example.com/a_(b)?q=北京&n=42#part"
        val email = "hello+tag@example.com"
        val text = "打开$url，发给 $email；Android14 v0.26.19 OpenAI_GPT-4 C++"
        for (mode in listOf(false, true)) {
            val result = pieces(text, mode)
            assertTrue(result.containsAll(listOf(url, email, "Android14", "v0.26.19", "OpenAI_GPT-4", "C++")))
            assertTrue(result.contains("，"))
            val blocks = policy.segment(text, mode)
            assertEquals(text, policy.combine(text, blocks, blocks.indices.toSet()))
        }
    }

    @Test fun unicodeGraphemesNeverSplitEmojiJoinersFlagsSkinTonesOrCombiningMarks() {
        val samples = listOf("👨‍👩‍👧‍👦", "👩🏽‍💻", "🇨🇳", "1️⃣", "e\u0301", "👩‍🚀")
        val text = samples.joinToString(" ")
        assertEquals(samples, pieces(text, true))
        for (mode in listOf(false, true)) {
            val blocks = policy.segment(text, mode)
            assertEquals(text, policy.combine(text, blocks, blocks.indices.toSet()))
        }
    }

    @Test fun selectionOrderComesFromSourceAndParagraphsSurviveSkippedWords() {
        val text = "alpha  beta\n\ngamma delta"
        val blocks = policy.segment(text)
        assertEquals(listOf("alpha", "beta", "gamma", "delta"), pieces(text))
        assertEquals("alpha  beta\n\ngamma delta", policy.combine(text, blocks, linkedSetOf(3, 1, 0, 2)))
        assertEquals("alpha\ndelta", policy.combine(text, blocks, linkedSetOf(3, 0)))
        assertEquals("beta\ndelta", policy.combine(text, blocks, setOf(1, 3)))
        assertEquals("", policy.combine(text, blocks, emptySet()))
    }

    @Test fun adjacentSelectionMergesWithoutSilentlyIncludingUnselectedWords() {
        val text = "北京大学 访问 OpenAI_GPT-4"
        val blocks = policy.segment(text, true)
        val merged = policy.merge(text, blocks, linkedSetOf(3, 0, 2, 1))
        assertEquals(setOf(0), merged.selected)
        assertEquals("北京大学", policy.combine(text, merged.blocks, merged.selected))
        assertEquals(text, policy.combine(text, merged.blocks, merged.blocks.indices.toSet()))
        rejects { policy.merge(text, blocks, setOf(0, 2)) }
        rejects { policy.merge(text, blocks, setOf(0)) }
    }

    @Test fun emptyLargeAndMalformedInputsHaveExplicitBounds() {
        assertTrue(policy.segment("").isEmpty())
        assertTrue(policy.segment(" \n\t").isEmpty())
        assertEquals(listOf("a".repeat(policy.MAX_TEXT)), pieces("a".repeat(policy.MAX_TEXT)))
        rejects { policy.segment("a".repeat(policy.MAX_TEXT + 1)) }
        rejects { policy.segment("中 ".repeat(policy.MAX_BLOCKS + 1), true) }
        rejects { policy.segment("bad\u0000text") }
        rejects { policy.segment("bad\uD83D") }
    }

    @Test fun cancellationIsCheckedBeforeAndDuringSegmentation() {
        assertTrue(runCatching { policy.segment("北京大学", current = { false }) }.exceptionOrNull() is OperationCanceledException)
        var calls = 0
        assertTrue(runCatching { policy.segment("北京大学 ".repeat(50), current = { ++calls < 8 }) }
            .exceptionOrNull() is OperationCanceledException)
        assertEquals(8, calls)
    }
}
