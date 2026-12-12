package dev.omniflow.omniflow

import android.os.Build
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/** Learns from deliberate clicks/focus during one user-started setup session. */
internal class SearchPageControlCapture(
    private val pkg: String,
    val editor: Boolean,
    private val isActivity: (String) -> Boolean
) {
    data class Choice(val page: String, val id: String, val clue: String)

    val choices = mutableListOf<Choice>()
    private var page = ""
    private var windowId = -1

    @Suppress("DEPRECATION")
    fun observe(event: AccessibilityEvent, root: AccessibilityNodeInfo?) {
        if (event.packageName?.toString() != pkg) return
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val name = event.className?.toString().orEmpty()
            if (name.isNotEmpty() && isActivity(name)) {
                page = name
                windowId = event.windowId
            } else if (windowId != event.windowId) {
                page = ""
                windowId = -1
            }
            return
        }
        val picked = event.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED ||
            (editor && event.eventType == AccessibilityEvent.TYPE_VIEW_FOCUSED)
        if (!picked || page.isEmpty() || event.windowId != windowId ||
            root?.packageName?.toString() != pkg || root.windowId != windowId) return
        val node = event.source ?: return
        try {
            if (node.packageName?.toString() != pkg || node.windowId != windowId ||
                !node.isVisibleToUser || !node.isEnabled || node.isPassword || isSearchPasswordInput(node.inputType)) return
            val id = node.viewIdResourceName.orEmpty().takeIf { it.startsWith("$pkg:id/") }.orEmpty()
            val clue = if (editor) {
                if (!node.isEditable || node.actionList.none { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT }) return
                if (Build.VERSION.SDK_INT >= 26) node.hintText?.toString().orEmpty() else ""
            } else {
                // The text of an editor might already contain a private query. Never sample it.
                val description = searchLabel(node.contentDescription)
                description.ifEmpty { if (node.isEditable) "" else searchLabel(node.text) }
            }
            if (id.isEmpty() && clue.isBlank()) return
            val choice = Choice(page, id, clue.trim())
            choices.remove(choice)
            choices.add(0, choice)
            if (choices.size > 12) choices.removeAt(choices.lastIndex)
        } finally {
            node.recycle()
        }
    }

    private fun searchLabel(label: CharSequence?): String {
        val value = label?.toString()?.trim().orEmpty()
        return value.takeIf { it.lowercase(java.util.Locale.ROOT) in setOf(
            "搜索", "搜一搜", "搜索框", "搜索栏", "搜索按钮", "search", "search button", "search field", "search bar"
        ) }.orEmpty()
    }
}
