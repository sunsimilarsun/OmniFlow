package dev.omniflow.omniflow

import android.icu.text.BreakIterator
import android.os.OperationCanceledException
import java.util.Locale

/** Local ICU segmentation. Offsets always refer to the untouched UTF-16 source. No dictionary downloads. */
internal object SearchTextSelectionPolicy {
    const val MAX_TEXT = 8192
    const val MAX_BLOCKS = 1024
    data class Block(val start: Int, val end: Int)
    data class Selection(val blocks: List<Block>, val selected: Set<Int>)

    // Deliberately limited to explicit URLs/email and Latin identifiers: Han words belong to ICU.
    private val protectedTokens = Regex(
        "(?i)(?:https?://|www\\.)[^\\s<>\"`，。！？；：、（）【】]+|" +
            "[a-z0-9.!#$%&'*+/=?^_`{|}~-]+@[a-z0-9](?:[a-z0-9.-]*[a-z0-9])?\\.[a-z]{2,63}|" +
            "[a-z0-9]+(?:[._+\u0027#-][a-z0-9]+)*(?:\\+\\+|#)?"
    )

    fun validate(text: CharSequence) {
        require(text.length <= MAX_TEXT) { "最多处理 $MAX_TEXT 个字符，请先缩短文本" }
        var i = 0
        while (i < text.length) {
            val c = text[i]
            require(c != '\u0000') { "文本不能包含空字符" }
            if (c.isHighSurrogate()) {
                require(i + 1 < text.length && text[i + 1].isLowSurrogate()) { "文本含不完整的 Unicode 字符" }
                i += 2
            } else { require(!c.isLowSurrogate()) { "文本含不完整的 Unicode 字符" }; i++ }
        }
    }

    /** Newer emoji sequences remain whole even on older Android ICU character dictionaries. */
    private fun graphemeBoundaries(text: String, current: () -> Boolean): List<Int> {
        val iterator = BreakIterator.getCharacterInstance(Locale.ROOT).apply { setText(text) }
        val result = mutableListOf(0)
        var boundary = iterator.next()
        while (boundary != BreakIterator.DONE) {
            checkCurrent(current)
            if (boundary == text.length || !joinsAcross(text, boundary)) result += boundary
            boundary = iterator.next()
        }
        return result
    }

    private fun joinsAcross(text: String, at: Int): Boolean {
        val before = text.codePointBefore(at); val after = text.codePointAt(at)
        val type = Character.getType(after)
        if (before == 0x200d || after == 0x200d || after in 0xfe00..0xfe0f ||
            after in 0xe0100..0xe01ef || after in 0x1f3fb..0x1f3ff || after in 0xe0020..0xe007f ||
            type == Character.NON_SPACING_MARK.toInt() || type == Character.COMBINING_SPACING_MARK.toInt() ||
            type == Character.ENCLOSING_MARK.toInt()) return true
        if (before in 0x1f1e6..0x1f1ff && after in 0x1f1e6..0x1f1ff) {
            var count = 0; var cursor = at
            while (cursor > 0 && text.codePointBefore(cursor) in 0x1f1e6..0x1f1ff) {
                cursor -= Character.charCount(text.codePointBefore(cursor)); count++
            }
            return count % 2 == 1
        }
        return false
    }

    private fun checkCurrent(current: () -> Boolean) {
        if (Thread.currentThread().isInterrupted || !current()) throw OperationCanceledException()
    }

    fun segment(text: String, byCharacter: Boolean = false, current: () -> Boolean = { true }): List<Block> {
        validate(text); checkCurrent(current)
        if (text.isEmpty()) return emptyList()
        val boundaries = graphemeBoundaries(text, current)
        fun ceiling(offset: Int): Int {
            val found = boundaries.binarySearch(offset)
            return boundaries[if (found >= 0) found else -found - 1]
        }
        val spans = protectedTokens.findAll(text).mapNotNull { match ->
            checkCurrent(current)
            if (boundaries.binarySearch(match.range.first) < 0) return@mapNotNull null
            var end = match.range.last + 1
            if (match.value.startsWith("http", true) || match.value.startsWith("www.", true)) {
                while (end > match.range.first && text[end - 1] in ".,!?;:，。！？；：、。") end--
                for ((close, open) in listOf(')' to '(', ']' to '[', '}' to '{', '）' to '（', '】' to '【')) {
                    while (end > match.range.first && text[end - 1] == close &&
                        text.substring(match.range.first, end).count { it == close } >
                        text.substring(match.range.first, end).count { it == open }) end--
                }
            }
            Block(match.range.first, ceiling(end))
        }.toList()
        val words = BreakIterator.getWordInstance(Locale.SIMPLIFIED_CHINESE).apply { setText(text) }
        val result = mutableListOf<Block>()
        var cursor = 0; var spanIndex = 0
        while (cursor < text.length) {
            checkCurrent(current)
            val next = boundaries[boundaries.binarySearch(cursor) + 1]
            if (text.substring(cursor, next).all { it.isWhitespace() }) { cursor = next; continue }
            while (spanIndex < spans.size && spans[spanIndex].end <= cursor) spanIndex++
            val span = spans.getOrNull(spanIndex)
            val end = if (span?.start == cursor) span.end else if (byCharacter) next else {
                val wordEnd = words.following(cursor).let { if (it == BreakIterator.DONE) text.length else it }
                minOf(ceiling(wordEnd), span?.start?.takeIf { it > cursor } ?: text.length)
            }
            result += Block(cursor, end)
            require(result.size <= MAX_BLOCKS) { "词块超过 $MAX_BLOCKS 个，请缩短文本或切回按词分块" }
            cursor = end
        }
        return result
    }

    private fun checkSelection(text: String, blocks: List<Block>, selected: Set<Int>) {
        validate(text)
        require(blocks.size <= MAX_BLOCKS && selected.all { it in blocks.indices }) { "词块选择已失效，请重新分词" }
        var previous = 0
        blocks.forEach { block ->
            require(block.start >= previous && block.end > block.start && block.end <= text.length) { "词块范围无效" }
            previous = block.end
        }
    }

    /** Adjacent chosen blocks preserve original whitespace; skipped blocks become a space or paragraph break. */
    fun combine(text: String, blocks: List<Block>, selected: Set<Int>): String {
        checkSelection(text, blocks, selected)
        val indices = selected.sorted()
        return buildString {
            var previous: Int? = null
            indices.forEach { index ->
                previous?.let { before ->
                    val gap = text.substring(blocks[before].end, blocks[index].start)
                    append(if (before + 1 == index) gap else if ('\n' in gap || '\r' in gap) "\n" else " ")
                }
                append(text, blocks[index].start, blocks[index].end)
                previous = index
            }
        }
    }

    fun merge(text: String, blocks: List<Block>, selected: Set<Int>): Selection {
        checkSelection(text, blocks, selected)
        require(selected.size >= 2) { "请选中至少两个相邻词块" }
        val first = selected.minOrNull()!!; val last = selected.maxOrNull()!!
        require(last - first + 1 == selected.size) { "只能合并相邻词块，未选内容不会被带入" }
        val merged = blocks.take(first) + Block(blocks[first].start, blocks[last].end) + blocks.drop(last + 1)
        return Selection(merged, setOf(first))
    }
}
