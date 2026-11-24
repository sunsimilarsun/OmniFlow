package dev.omniflow.omniflow

import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.accessibility.AccessibilityNodeInfo

internal fun isSearchPasswordInput(type: Int): Boolean = when (type and InputType.TYPE_MASK_CLASS) {
    InputType.TYPE_CLASS_TEXT -> (type and InputType.TYPE_MASK_VARIATION) in listOf(
        InputType.TYPE_TEXT_VARIATION_PASSWORD, InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
        InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)
    InputType.TYPE_CLASS_NUMBER -> (type and InputType.TYPE_MASK_VARIATION) == InputType.TYPE_NUMBER_VARIATION_PASSWORD
    else -> false
}

internal data class MessagingSearchTarget(
    val pkg: String, val page: String, val label: String, val home: String,
    val selectors: SearchPageFillSpec? = null
) {
    companion object {
        val QQ = MessagingSearchTarget("com.tencent.mobileqq", "com.tencent.mobileqq.search.activity.UniteSearchActivity",
            "QQ", "com.tencent.mobileqq.activity.SplashActivity")
        val WECHAT = MessagingSearchTarget("com.tencent.mm", "com.tencent.mm.plugin.fts.ui.FTSMainUI",
            "微信", "com.tencent.mm.ui.LauncherUI")

        fun forPage(pkg: String?, page: String?) = listOf(QQ, WECHAT).firstOrNull {
            it.pkg == pkg && (it.page == page || it.page.removePrefix(it.pkg) == page)
        }

        fun forRule(rule: NativeRouteStore.Rule): MessagingSearchTarget? {
            if (!rule.manualSearchPage) return null
            val pkg = rule.packageName?.takeIf { it.isNotBlank() } ?: return null
            val cls = rule.targetClass?.takeIf { it.isNotBlank() } ?: return null
            val spec = rule.searchPageFill ?: return forPage(pkg, cls)
            val page = StaticShortcutPolicy.className(pkg, cls)
            val home = spec.homeClass.takeIf { it.isNotEmpty() }?.let { StaticShortcutPolicy.className(pkg, it) }.orEmpty()
            return MessagingSearchTarget(pkg, page, rule.name, home, spec)
        }
    }
}

/** One user-initiated request owns one query, target package and search page. */
internal class MessagingSearchFill(val target: MessagingSearchTarget, private val query: String, val startedAt: Long) {
    private enum class Page { WAITING, HOME, SEARCH }
    private var page = Page.WAITING
    private var windowId = -1
    private var searchEntryClicked = false
    private var targetSeen = false

    fun windowChanged(pkg: String, activity: String, id: Int): Boolean {
        if (pkg != target.pkg) return !targetSeen
        when {
            activity == target.page -> page = Page.SEARCH
            page == Page.SEARCH && id == windowId &&
                (activity.startsWith("android.widget.") || activity.startsWith("android.view.")) -> return true
            page == Page.SEARCH -> return false
            activity == target.home -> page = Page.HOME
            id == windowId && activity.startsWith("android.widget.") -> return true
            else -> page = Page.WAITING
        }
        windowId = id
        return true
    }

    enum class Result { WAIT, FILLED, LEFT }

    @Suppress("DEPRECATION")
    fun inspect(root: AccessibilityNodeInfo, ownPackage: String): Result {
        val pkg = root.packageName?.toString() ?: return Result.WAIT
        if (pkg != target.pkg) {
            val starting = pkg == ownPackage || pkg == "android" || pkg == "com.android.systemui"
            return if (!targetSeen && starting) Result.WAIT else Result.LEFT
        }
        targetSeen = true
        if (windowId < 0 || root.windowId != windowId || page == Page.WAITING) return Result.WAIT
        if (page == Page.HOME && searchEntryClicked) return Result.WAIT

        val nodes = arrayListOf(root)
        try {
            var i = 0
            while (i < nodes.size) {
                val node = nodes[i++]
                if (node.packageName?.toString() != target.pkg) continue
                for (child in 0 until node.childCount) {
                    if (nodes.size >= 400) return Result.WAIT
                    node.getChild(child)?.let(nodes::add)
                }
            }
            val visible = nodes.filter { it.packageName?.toString() == target.pkg && it.isVisibleToUser && !it.isPassword }
            val spec = target.selectors
            val marker = spec?.marker.orEmpty()
            if (page == Page.SEARCH && (marker.isEmpty() || visible.any { matchesMarker(it, marker) })) {
                val editors = visible.filter { editable(it) }
                val matches = if (spec == null) legacyEditors(editors) else editors.filter { matchesEditor(it, spec) }
                val node = matches.singleOrNull()
                val sharedActivity = spec != null && target.page == target.home
                if (node != null) {
                    // A single-activity app may reuse one generic input ID on its home and search screens.
                    val needsNavigation = sharedActivity && marker.isEmpty() && !hasSearchSemantics(node)
                    val leftHome = searchEntryClicked && spec != null && visible.none { matchesButton(it, spec) }
                    if (!needsNavigation || leftHome) {
                        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, query) }
                        return if (node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) Result.FILLED else Result.WAIT
                    }
                }
            }
            val atHome = page == Page.HOME || (page == Page.SEARCH && target.page == target.home)
            if (atHome && !searchEntryClicked) {
                val entry = if (spec == null) legacyButton(visible) else visible.singleOrNull { matchesButton(it, spec) }
                if (entry != null) searchEntryClicked = clickSearchEntry(entry)
            }
            return Result.WAIT
        } finally {
            for (i in 1 until nodes.size) nodes[i].recycle()
        }
    }

    private fun editable(node: AccessibilityNodeInfo): Boolean =
        node.isEnabled && node.isEditable && node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT } &&
            !isSearchPasswordInput(node.inputType)

    private fun hint(node: AccessibilityNodeInfo): String =
        if (Build.VERSION.SDK_INT >= 26) node.hintText?.toString().orEmpty() else ""

    private fun idMatches(node: AccessibilityNodeInfo, id: String): Boolean {
        val fullId = if (':' in id) id else "${target.pkg}:id/$id"
        return fullId.startsWith("${target.pkg}:id/") && node.viewIdResourceName == fullId
    }

    private fun matchesMarker(node: AccessibilityNodeInfo, marker: String): Boolean =
        idMatches(node, marker) || !node.isEditable && (node.contentDescription?.toString() == marker || node.text?.toString() == marker)

    private fun matchesEditor(node: AccessibilityNodeInfo, spec: SearchPageFillSpec): Boolean {
        val hint = hint(node)
        val description = node.contentDescription?.toString().orEmpty()
        val id = node.viewIdResourceName.orEmpty().substringAfterLast('/')
        val labels = listOf(hint, description)
        if (labels.any { forbiddenEditorLabel.containsMatchIn(it) } || forbiddenEditorId.containsMatchIn(id)) return false
        if (spec.editorId.isNotEmpty() && !idMatches(node, spec.editorId)) return false
        if (spec.editorHint.isNotEmpty() && spec.editorHint != hint) return false
        if (spec.editorId.isNotEmpty() || spec.editorHint.isNotEmpty()) return true
        return hasSearchSemantics(node)
    }

    private fun hasSearchSemantics(node: AccessibilityNodeInfo): Boolean {
        val id = node.viewIdResourceName.orEmpty().substringAfterLast('/')
        return searchWords.containsMatchIn(hint(node)) || searchWords.containsMatchIn(node.contentDescription?.toString().orEmpty()) ||
            (id.isNotEmpty() && idMatches(node, id) && searchId.containsMatchIn(id))
    }

    private fun matchesButton(node: AccessibilityNodeInfo, spec: SearchPageFillSpec): Boolean {
        if (!node.isEnabled || (spec.buttonId.isEmpty() && spec.buttonLabel.isEmpty())) return false
        if (spec.buttonId.isNotEmpty() && !idMatches(node, spec.buttonId)) return false
        return spec.buttonLabel.isEmpty() || node.contentDescription?.toString() == spec.buttonLabel ||
            (!node.isEditable && node.text?.toString() == spec.buttonLabel) || hint(node) == spec.buttonLabel
    }

    private fun legacyEditors(nodes: List<AccessibilityNodeInfo>): List<AccessibilityNodeInfo> {
        val strong = nodes.filter { node ->
            val labels = listOf(hint(node), node.contentDescription?.toString().orEmpty()).filter { it.isNotBlank() }
            labels.any { searchWords.containsMatchIn(it) } || (labels.isEmpty() &&
                node.viewIdResourceName.orEmpty().substringAfterLast('/').contains("search", ignoreCase = true))
        }
        return strong.ifEmpty { nodes.filter { hint(it).isBlank() && it.contentDescription.isNullOrBlank() } }
    }

    private fun legacyButton(nodes: List<AccessibilityNodeInfo>): AccessibilityNodeInfo? {
        val enabled = nodes.filter { it.isEnabled }
        val byLabel = enabled.filter { exactSearchLabel(it.contentDescription) || exactSearchLabel(hint(it)) }
        if (byLabel.isNotEmpty()) return byLabel.singleOrNull()
        return enabled.singleOrNull { node ->
            (node.isEditable || node.className == "android.widget.Button" ||
                node.viewIdResourceName.orEmpty().substringAfterLast('/').contains("search", ignoreCase = true)) && exactSearchLabel(node.text)
        }
    }

    private fun exactSearchLabel(value: CharSequence?) =
        value?.toString()?.trim()?.lowercase(java.util.Locale.ROOT) in
            listOf("搜索", "搜一搜", "搜索按钮", "搜索栏", "搜索框", "search", "search button")

    @Suppress("DEPRECATION")
    private fun clickSearchEntry(node: AccessibilityNodeInfo, depth: Int = 0): Boolean {
        if (node.packageName?.toString() != target.pkg || !node.isVisibleToUser || !node.isEnabled || node.isPassword) return false
        if (node.isClickable) return node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        if (depth >= 2) return false
        val parent = node.parent ?: return false
        return try { clickSearchEntry(parent, depth + 1) } finally { parent.recycle() }
    }

    private companion object {
        val searchWords = Regex("""搜索|搜一搜|关键词|关键字|(?i:\bsearch\b)""")
        val searchId = Regex("""(?i)(?:^|_)search(?:$|_|field|view|edit|input|box|query|src)|(?:edit|input|text)search(?:$|_)""")
        val forbiddenEditorLabel = Regex("""密码|口令|验证码|发送消息|输入消息|写评论|发表评论|(?i:\b(?:password|passcode|otp|write a comment|type a message|send a message)\b)""")
        val forbiddenEditorId = Regex("""(?i)password|passcode|message[_]?input|chat[_]?(?:input|edit)|comment[_]?(?:edit|input)|otp[_]?(?:code|input)""")
    }
}
