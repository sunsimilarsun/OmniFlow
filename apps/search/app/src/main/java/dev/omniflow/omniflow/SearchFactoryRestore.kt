package dev.omniflow.omniflow

import android.content.Context
import dev.omniflow.omniflow.NativeRouteStore.Rule
import dev.omniflow.omniflow.SearchImportPolicy.Change

/** An exact restore is a separate user choice available only for untouched factory lists. */
internal object SearchFactoryRestore {
    sealed interface State
    private data class Rules(val rules: SearchDecodedStoreCache.Snapshot<Rule>, val prefs: SearchUiPreferences) : State
    private data class Actions(val snapshot: SearchQuickActionStore.Snapshot) : State

    private fun rulesEligible(state: Rules, incoming: List<Rule>): Boolean =
        state.rules.values == NativeRouteStore.defaults() && state.prefs.defaultRuleId == null &&
            state.prefs.sourceIcons.keys.all { id -> incoming.any { it.id == id } }

    private fun rulesState(context: Context) = synchronized(NativeRouteStore) { synchronized(OmniUiPreferences) {
        Rules(NativeRouteStore.snapshotForRestore(context), OmniUiPreferences.read(context))
    } }

    fun availableSections(context: Context, bundle: SearchBackupStore.Bundle): Set<String> = buildSet {
        bundle.sections["rules"]?.let { raw ->
            if (runCatching { rulesEligible(rulesState(context), NativeRouteStore.decode(raw)) }.getOrDefault(false)) add("rules")
        }
        if ("quickActions" in bundle.sections &&
            runCatching { SearchQuickActionStore.read(context) == SearchQuickActionStore.defaults }.getOrDefault(false)) add("quickActions")
    }

    private fun <T> differences(before: List<T>, incoming: List<T>, key: (T) -> String,
                                encode: (List<T>) -> String): List<SearchBackupStore.Detail> {
        fun describe(index: Int, row: T) = "第${index + 1}项 " + encode(listOf(row))
        val positions = before.withIndex().associateBy { key(it.value) }
        val ids = incoming.mapTo(hashSetOf(), key)
        return incoming.mapIndexed { index, row ->
            val id = key(row)
            val old = positions[id]
            val change = when {
                old == null -> Change.ADD
                old.value == row && old.index == index -> Change.SAME
                else -> Change.CONFLICT
            }
            SearchBackupStore.Detail(id, change, old?.let { describe(it.index, it.value) } ?: "不存在", describe(index, row))
        } + before.mapIndexedNotNull { index, old ->
            if (key(old) in ids) null else SearchBackupStore.Detail(key(old), Change.REMOVE, describe(index, old), "从清单移除")
        }
    }

    private fun automaticDefault(rules: List<Rule>): String {
        val id = SearchSourcePolicy.defaultId(null, rules.map {
            SearchSourcePolicy.Entry(it.id, it.actionType, it.entryType, it.enabled)
        })
        return rules.firstOrNull { it.id == id }?.name ?: "无"
    }

    fun preview(context: Context, bundle: SearchBackupStore.Bundle, section: String): SearchBackupStore.Preview {
        val raw = bundle.sections.getValue(section)
        val mode = SearchImportPolicy.Mode.REPLACE_CONFLICTS
        return when (section) {
            "rules" -> {
                val incoming = NativeRouteStore.decode(raw)
                val state = rulesState(context)
                require(rulesEligible(state, incoming)) { "本机来源配置已变更，请使用合并预览" }
                val before = state.rules.values
                SearchBackupStore.Preview(section, state, incoming, mode, differences(before, incoming, Rule::id, NativeRouteStore::encode),
                    "按备份顺序恢复规则，移除备份外的出厂规则。自动默认来源：${automaticDefault(before)} → ${automaticDefault(incoming)}。如需还原指定默认来源，请随后恢复外观分区。")
            }
            "quickActions" -> {
                val incoming = SearchQuickActionStore.decode(raw)
                val snapshot = SearchQuickActionStore.snapshot(context)
                require(snapshot.entries == SearchQuickActionStore.defaults) { "本机动作区已变更，请使用合并预览" }
                val rows = differences(snapshot.entries, incoming, SearchQuickActionStore.Entry::id, SearchQuickActionStore::encode)
                val effect = if (incoming.isEmpty()) "此备份的快捷动作区为空，恢复后动作区将清空。" else "按备份顺序恢复动作并移除备份外的出厂动作。"
                SearchBackupStore.Preview(section, Actions(snapshot), incoming, mode, rows, effect + "只恢复动作配置，未安装的目标可在之后补齐。")
            }
            else -> error("此分区不支持按出厂状态原样恢复")
        }
    }

    @Suppress("UNCHECKED_CAST")
    fun apply(context: Context, preview: SearchBackupStore.Preview) {
        when (val expected = preview.expected as State) {
            is Rules -> synchronized(NativeRouteStore) { synchronized(OmniUiPreferences) {
                require(preview.section == "rules")
                val before = rulesState(context)
                val incoming = preview.incoming as List<Rule>
                SearchImportPolicy.requireUnchanged(expected.rules.identity, before.rules.identity)
                SearchImportPolicy.requireUnchanged(expected.rules.version, before.rules.version)
                SearchImportPolicy.requireUnchanged(expected.prefs, before.prefs)
                require(rulesEligible(before, incoming)) { "本机已有来源配置，请重新预览" }
                NativeRouteStore.validateAll(incoming)
                if (before.rules.values != incoming) SearchBackupTransaction.commit(before.rules.values, incoming,
                    { NativeRouteStore.loadAll(context) }, { NativeRouteStore.save(context, it) })
            } }
            is Actions -> synchronized(SearchQuickActionStore) {
                require(preview.section == "quickActions")
                val before = SearchQuickActionStore.snapshot(context)
                SearchImportPolicy.requireUnchanged(expected.snapshot, before)
                require(before.entries == SearchQuickActionStore.defaults) { "本机已有动作配置，请重新预览" }
                val incoming = preview.incoming as List<SearchQuickActionStore.Entry>
                SearchQuickActionStore.validate(incoming)
                if (before.entries != incoming) SearchBackupTransaction.commit(before.entries, incoming,
                    { SearchQuickActionStore.read(context) }, { SearchQuickActionStore.replace(context, SearchQuickActionStore.read(context), it) })
            }
        }
    }
}
