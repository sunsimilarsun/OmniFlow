package dev.omniflow.omniflow

import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo

internal enum class MessagingSearchTarget(val pkg: String, val page: String, val label: String, val home: String) {
    QQ("com.tencent.mobileqq", "com.tencent.mobileqq.search.activity.UniteSearchActivity", "QQ",
        "com.tencent.mobileqq.activity.SplashActivity"),
    WECHAT("com.tencent.mm", "com.tencent.mm.plugin.fts.ui.FTSMainUI", "微信", "com.tencent.mm.ui.LauncherUI");

    companion object {
        fun forPage(pkg: String?, page: String?): MessagingSearchTarget? =
            entries.firstOrNull { it.pkg == pkg && (it.page == page || it.page.removePrefix(it.pkg) == page) }
    }
}

/** A single tap owns one query. Only a matching activity event authorizes inspecting its window. */
internal class MessagingSearchFill(val target: MessagingSearchTarget, private val query: String, val startedAt: Long) {
    private enum class Page { WAITING, HOME, SEARCH }
    private var page = Page.WAITING
    private var windowId = -1
    private var searchEntryClicked = false
    private var targetSeen = false

    // False means the user left the identified window. Queued content can no longer use this request.
    fun windowChanged(pkg: String, activity: String, id: Int): Boolean {
        if (pkg != target.pkg) return !targetSeen
        when {
            activity == target.page -> page = Page.SEARCH
            page == Page.SEARCH && (id != windowId || activity.startsWith(target.pkg + ".")) -> return false
            activity == target.home -> page = Page.HOME
            id == windowId && activity.startsWith("android.widget.") -> return true
            else -> page = Page.WAITING
        }
        windowId = id
        return true
    }

    enum class Result { WAIT, FILLED, LEFT }

    fun inspect(root: AccessibilityNodeInfo, ownPackage: String): Result {
        val pkg = root.packageName?.toString() ?: return Result.WAIT
        if (pkg != target.pkg) {
            val starting = pkg == ownPackage || pkg == "android" || pkg == "com.android.systemui"
            return if (!targetSeen && starting) Result.WAIT else Result.LEFT
        }
        targetSeen = true
        if (windowId < 0 || root.windowId != windowId || page == Page.WAITING) return Result.WAIT
        if (page == Page.HOME && searchEntryClicked) return Result.WAIT
        val searchPage = page == Page.SEARCH
        val acted = withUniqueControl(root, searchPage) { node ->
            if (searchPage) {
                val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, query) }
                node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            } else clickSearchEntry(node)
        }
        if (acted && searchPage) return Result.FILLED
        if (acted) searchEntryClicked = true
        return Result.WAIT
    }

    @Suppress("DEPRECATION")
    private fun withUniqueControl(root: AccessibilityNodeInfo, editor: Boolean, act: (AccessibilityNodeInfo) -> Boolean): Boolean {
        val nodes = arrayListOf(root)
        try {
            var index = 0
            var rank = 0
            var match: AccessibilityNodeInfo? = null
            while (index < nodes.size) {
                val node = nodes[index++]
                if (node.packageName?.toString() != target.pkg) continue
                val score = controlRank(node, editor)
                if (score > rank) {
                    rank = score
                    match = node
                } else if (score > 0 && score == rank) {
                    match = null
                }
                for (child in 0 until node.childCount) {
                    if (nodes.size >= 400) return false
                    node.getChild(child)?.let(nodes::add)
                }
            }
            return match?.let(act) == true
        } finally {
            for (i in 1 until nodes.size) nodes[i].recycle()
        }
    }

    private fun controlRank(node: AccessibilityNodeInfo, editor: Boolean): Int {
        if (!node.isVisibleToUser || !node.isEnabled || node.isPassword) return 0
        if (editor && (!node.isEditable || node.actionList.none { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT })) return 0
        val hint = if (Build.VERSION.SDK_INT >= 26) node.hintText else null
        val description = node.contentDescription
        val searchId = node.viewIdResourceName?.substringAfterLast('/')?.contains("search", ignoreCase = true) == true
        if (editor) {
            val labels = listOfNotNull(hint, description).filter { it.isNotBlank() }
            if (labels.any { it.contains("搜索") || it.contains("搜一搜") || it.contains("关键词") || it.contains("search", ignoreCase = true) }) return 2
            if (labels.isNotEmpty()) return 0
            return if (searchId) 2 else 1
        }
        if (searchLabel(description) || searchLabel(hint)) return 2
        val searchControl = searchId || node.isEditable || node.className == "android.widget.Button"
        return if (searchControl && searchLabel(node.text)) 1 else 0
    }

    private fun searchLabel(value: CharSequence?): Boolean = when (value?.toString()?.trim()?.lowercase(java.util.Locale.ROOT)) {
        "搜索", "搜一搜", "搜索按钮", "搜索栏", "搜索框", "search", "search button" -> true
        else -> false
    }

    @Suppress("DEPRECATION")
    private fun clickSearchEntry(node: AccessibilityNodeInfo, depth: Int = 0): Boolean {
        if (node.packageName?.toString() != target.pkg || !node.isVisibleToUser || !node.isEnabled) return false
        if (node.isClickable) return node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        if (depth >= 2) return false
        val parent = node.parent ?: return false
        return try { clickSearchEntry(parent, depth + 1) } finally { parent.recycle() }
    }
}
