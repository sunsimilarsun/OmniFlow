package dev.omniflow.omniflow

/** Trial evidence is only a bound Android handoff followed by the user's explicit confirmation. */
internal object SearchCatalogTrialPolicy {
    enum class Journey {
        WAITING_FOR_LEAVE, LEAVING, AWAY, RETURNED;

        fun userLeaving(): Journey = if (this == WAITING_FOR_LEAVE) LEAVING else this
        fun paused(): Journey = if (this == LEAVING) AWAY else this
        // Older platforms may save state after user-leave but before onPause.
        fun resumed(): Journey = if (this == AWAY || this == LEAVING) RETURNED else this
    }

    fun sameTarget(tested: SearchEntryCatalog.Entry, current: SearchEntryCatalog.Entry): Boolean =
        tested.key == current.key && tested.kind == current.kind &&
            tested.urlTemplate == current.urlTemplate && tested.packageName == current.packageName &&
            tested.targetClass == current.targetClass && tested.adapterId == current.adapterId &&
            tested.protocolEvidence == current.protocolEvidence &&
            tested.staticRef?.key == current.staticRef?.key &&
            tested.staticRef?.fingerprint == current.staticRef?.fingerprint

    fun canConfirm(tested: SearchEntryCatalog.Entry?, current: SearchEntryCatalog.Entry,
                   query: String, journey: Journey, dispatched: Boolean): Boolean =
        dispatched && journey == Journey.RETURNED && tested != null && sameTarget(tested, current) &&
            (current.kind != SearchEntryCatalog.Kind.APP_SEARCH || query.isNotBlank())

    fun requireCurrentFunction(entry: SearchEntryCatalog.Entry,
                               definitions: List<SearchEntryCatalog.Entry> = SearchEntryCatalog.appFunctions) {
        require(entry.kind == SearchEntryCatalog.Kind.APP_FUNCTION && entry.staticRef == null &&
            definitions.any { sameTarget(entry, it) }) { "功能候选已变化，请重新试运行" }
    }

    fun matchingRules(entry: SearchEntryCatalog.Entry, rules: List<NativeRouteStore.Rule>) =
        rules.filter { SearchEntryCatalog.alreadyAdded(entry, listOf(it)) }

    enum class SaveAction { ADDED, REENABLED, EXISTING }
    data class Saved(val rules: List<NativeRouteStore.Rule>, val action: SaveAction)

    /** Run inside NativeRouteStore.update; a confirmation to add never silently re-enables a rule. */
    fun save(entry: SearchEntryCatalog.Entry, latest: List<NativeRouteStore.Rule>,
             confirmedDisabledId: String? = null): Saved {
        val matches = matchingRules(entry, latest)
        if (matches.any { it.enabled }) return Saved(latest, SaveAction.EXISTING)
        if (matches.isNotEmpty()) {
            require(matches.size == 1) { "存在多个已停用的同目标规则，请在来源管理中选择要启用的规则" }
            val disabled = matches.single()
            require(disabled.id == confirmedDisabledId) { "此入口已停用，请确认是否重新启用" }
            return Saved(latest.map { if (it.id == disabled.id) it.copy(enabled = true) else it },
                SaveAction.REENABLED)
        }
        require(confirmedDisabledId == null) { "原停用规则已修改或移除，请重新试运行" }
        require(latest.size < 200) { "搜索来源已达到 200 条上限" }
        return Saved(latest + SearchEntryCatalog.toRule(entry), SaveAction.ADDED)
    }
}
