package dev.omniflow.omniflow

import java.text.Normalizer
import java.util.Locale

/** Android-free decisions: a role checkbox is never evidence of effective access. */
internal object SearchAccessPolicy {
    const val PAGE_SIZE = 40
    const val MAX_SNAPSHOT = 512
    const val MAX_GLASS_WINDOWS = 16

    fun includeCached(api: Int) = api >= 30
    fun includeOtherLauncherPins(api: Int, activeVoiceService: Boolean) =
        api >= 28 && activeVoiceService

    fun effectiveMode(activeVoiceService: Boolean, shortcutHost: Boolean): String = when {
        activeVoiceService && shortcutHost -> "assistant_ready"
        activeVoiceService -> "assistant_pending_host"
        shortcutHost -> "shortcut_host"
        else -> "standard"
    }

    fun fold(value: String): String = Normalizer.normalize(value, Normalizer.Form.NFKC)
        .lowercase(Locale.ROOT).trim()

    fun matches(query: String, fields: List<String>): Boolean {
        val terms = fold(query).split(Regex("[\\s,，;；、]+"))
            .filter(String::isNotEmpty)
        val haystack = fields.map(::fold)
        return terms.all { term -> haystack.any { term in it } }
    }

    data class Page<T>(val items: List<T>, val total: Int, val page: Int,
                       val pages: Int, val from: Int, val to: Int)

    fun <T> page(items: List<T>, requestedPage: Int, size: Int = PAGE_SIZE): Page<T> {
        require(size in 1..100)
        val pages = maxOf(1, if (items.isEmpty()) 1 else (items.size - 1) / size + 1)
        val selected = requestedPage.coerceIn(0, pages - 1)
        val start = selected * size
        val end = minOf(items.size, start + size)
        return Page(items.subList(start, end), items.size, selected, pages,
            if (items.isEmpty()) 0 else start + 1, end)
    }
}
