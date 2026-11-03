package dev.omniflow.omniflow

import java.text.Normalizer
import java.util.Locale

/**
 * Pure display-only classification for the unified Search source manager.
 * Never persists, reorders or dispatches rules; filtered views keep original IDs.
 */
internal object SearchSourceViewPolicy {
    const val ALL = 0
    const val WEB = 1
    const val APP_SEARCH = 2
    const val SHORTCUT = 3

    fun group(actionType: String): Int = when (actionType) {
        "url" -> WEB
        "app_search" -> APP_SEARCH
        else -> SHORTCUT
    }

    private fun fold(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFKC)
            .lowercase(Locale.ROOT).trim()

    fun visible(category: Int, query: String, group: Int, name: String,
                alias: String = "", packageName: String? = null,
                urlTemplate: String = ""): Boolean {
        if (category !in ALL..SHORTCUT || group !in WEB..SHORTCUT) return false
        if (category != ALL && category != group) return false
        val needle = fold(query)
        if (needle.isEmpty()) return true
        return sequenceOf(name, alias, packageName.orEmpty(), urlTemplate)
            .any { fold(it).contains(needle) }
    }
}
