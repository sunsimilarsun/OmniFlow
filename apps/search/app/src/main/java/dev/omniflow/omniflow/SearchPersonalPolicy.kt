package dev.omniflow.omniflow


/** Pure policies shared by the UI and file stores; no provider or execution side effects. */
internal object SearchPersonalPolicy {
    const val MAX_HISTORY = 100
    const val MAX_APP_CHOICES = 256
    const val HISTORY_AGE_MS = 30L * 24 * 60 * 60 * 1000
    data class HistoryEntry(val id: String, val query: String, val usedAt: Long)
    data class AppChoice(val packageName: String, val label: String, val alias: String = "",
                         val pinned: Boolean = false, val hidden: Boolean = false,
                         val hideShortcuts: Boolean = false)

    fun fold(text: String): String = SearchQueryBatchPolicy.fold(text)

    /** Conservative, not a guarantee to identify every secret. History is off until opted in. */
    fun canRemember(query: String): Boolean {
        val raw = query.trim()
        if (raw.length !in 1..160 || raw.any { it.isISOControl() }) return false
        val value = fold(raw)
        if ("://" in value || value.startsWith("www.") || '@' in value ||
            value.startsWith("tel:") || value.startsWith("mailto:") ||
            value.startsWith("wifi:") || value.startsWith("begin:vcard")) return false
        if (value.count(Char::isDigit) >= 6) return false
        if (Regex("(?i)(password|passwd|token|secret|authorization|cookie|api[_ -]?key|密码|口令|验证码|付款码|登录码)").containsMatchIn(value)) return false
        if (value.split(' ').any { token -> token.length >= 20 &&
            token.any(Char::isDigit) && token.any(Char::isLetter) }) return false
        return true
    }

    fun trimHistory(rows: List<HistoryEntry>, now: Long): List<HistoryEntry> = rows.asSequence()
        .filter { canRemember(it.query) && it.usedAt >= 0 && it.usedAt <= now && now - it.usedAt <= HISTORY_AGE_MS }
        .sortedWith(compareByDescending<HistoryEntry> { it.usedAt }.thenBy { it.id })
        .distinctBy { fold(it.query) }.take(MAX_HISTORY).toList()

    fun appendHistory(rows: List<HistoryEntry>, entry: HistoryEntry, now: Long): List<HistoryEntry> =
        if (!canRemember(entry.query)) trimHistory(rows, now)
        else trimHistory(listOf(entry) + rows.filterNot { fold(it.query) == fold(entry.query) }, now)

    /** Import never displaces an existing history row merely to make room for a backup. */
    fun historyImportAdditions(current: List<HistoryEntry>, incoming: List<HistoryEntry>, now: Long): List<HistoryEntry> {
        require(current.size <= MAX_HISTORY && incoming.size <= MAX_HISTORY)
        val existing = current.map { fold(it.query) }.toSet()
        return trimHistory(incoming, now).filter { fold(it.query) !in existing }
            .take((MAX_HISTORY - current.size).coerceAtLeast(0))
    }

    fun acceptHistoryWrite(enabled: Boolean, epoch: Long, ticketEpoch: Long): Boolean =
        enabled && epoch >= 0 && ticketEpoch == epoch

    fun applyChoice(current: Map<String, AppChoice>, expected: AppChoice?, choice: AppChoice): Map<String, AppChoice> {
        validate(choice)
        require(current[choice.packageName] == expected) { "应用偏好已在其他页面变化，请刷新后重试" }
        val updated = current.toMutableMap()
        if (choice.alias.isBlank() && !choice.pinned && !choice.hidden && !choice.hideShortcuts) updated.remove(choice.packageName)
        else updated[choice.packageName] = choice
        require(updated.size <= MAX_APP_CHOICES) { "应用偏好已达到上限" }
        return updated
    }

    fun validate(choice: AppChoice) {
        require(Regex("[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+").matches(choice.packageName) &&
            choice.packageName.length <= 255) { "应用包名无效" }
        require(choice.label.isNotBlank() && choice.label.length <= 200 && !choice.label.any(Char::isISOControl)) { "应用名称无效" }
        require(choice.alias.length <= 80 && !choice.alias.any(Char::isISOControl)) { "别名过长或含无效字符" }
        require(!(choice.pinned && choice.hidden)) { "不能同时置顶和隐藏同一应用" }
        require(!choice.hideShortcuts || choice.hidden) { "隐藏快捷入口前须先选择隐藏该应用" }
    }
    fun shortcutKind(kind: String): Boolean = kind in setOf("shortcut", "picked_shortcut", "static_shortcut", "configured_shortcut")
    fun visible(choice: AppChoice?, kind: String, ready: Boolean = true): Boolean = when {
        kind == "app" -> ready && choice?.hidden != true
        shortcutKind(kind) -> ready && !(choice?.hidden == true && choice.hideShortcuts)
        else -> true
    }
    fun appSchema(value: Any?) {
        require(value is Int && value in 1..2) { "应用偏好版本无效或需升级 Search" }
    }

    fun aliasMatches(choice: AppChoice, query: String): Boolean {
        if (choice.hidden || choice.alias.isBlank()) return false
        val parsed = SearchQueryParser.parse(query)
        if (parsed.error != null || parsed.kind != SearchQueryParser.Kind.TEXT || parsed.terms.isEmpty()) return false
        val fields = listOf(choice.alias, choice.label, choice.packageName).map(::fold)
        return parsed.terms.all { term -> fields.any { fold(term) in it } }
    }
}
