package dev.omniflow.omniflow

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** These libraries hold candidates the user chose to keep, separately from saved runnable rules. */
internal object SearchBackupCandidates {
    const val ADAPTERS = "appSearchCandidates"
    const val SHORTCUTS = "shortcutCandidates"

    private fun adapterRow(row: SearchAppAdapterRegistry.Adapter) = JSONObject()
        .put("id", row.id).put("name", row.name).put("packageName", row.packageName)
        .put("urlTemplate", row.urlTemplate).put("evidence", row.evidence).put("referenceUrl", row.referenceUrl)

    private fun shortcutRow(row: SearchImportedShortcutRegistry.Entry) = JSONObject()
        .put("id", row.id).put("name", row.name).put("packageName", row.packageName).put("uri", row.uri)

    private fun <T> preview(section: String, expected: Any, mode: SearchImportPolicy.Mode,
                            plan: SearchImportPolicy.Plan<T>, listKey: String, encodeRow: (T) -> JSONObject,
                            validate: (String) -> Unit): SearchBackupStore.Preview {
        val merged = JSONObject().put("schemaVersion", 1)
            .put(listKey, JSONArray(plan.merged.map(encodeRow))).toString()
        // Two different IDs can point at one target. Check the final combined library before offering it.
        validate(merged)
        val details = plan.rows.map { row ->
            SearchBackupStore.Detail(row.key, row.change, row.before?.let { encodeRow(it).toString() } ?: "不存在",
                encodeRow(row.after).toString())
        }
        return SearchBackupStore.Preview(section, expected, merged, mode, details,
            "按候选 ID 合并并保留其他本机候选。恢复后可在对应应用的候选列表中查看并试用。")
    }

    fun previewAdapters(context: Context, raw: String, mode: SearchImportPolicy.Mode): SearchBackupStore.Preview {
        val before = SearchAppAdapterRegistry.customSnapshot(context)
        val plan = SearchImportPolicy.plan(SearchAppAdapterRegistry.parse(before.raw),
            SearchAppAdapterRegistry.parse(raw), { it.id }, mode, SearchAppAdapterRegistry.MAX_ENTRIES)
        return preview(ADAPTERS, before, mode, plan, "adapters", ::adapterRow) {
            SearchAppAdapterRegistry.validateCustom(context, it)
        }
    }

    fun previewShortcuts(context: Context, raw: String, mode: SearchImportPolicy.Mode): SearchBackupStore.Preview {
        val before = SearchImportedShortcutRegistry.load(context)
        val plan = SearchImportPolicy.plan(before.entries, SearchImportedShortcutRegistry.parse(raw),
            { it.id }, mode, SearchImportedShortcutRegistry.MAX_ENTRIES)
        return preview(SHORTCUTS, before, mode, plan, "shortcuts", ::shortcutRow) {
            SearchImportedShortcutRegistry.validateCustom(context, it)
        }
    }

    fun apply(context: Context, preview: SearchBackupStore.Preview) {
        val merged = preview.incoming as String
        val changes = preview.rows.any {
            it.change == SearchImportPolicy.Change.ADD ||
                (it.change == SearchImportPolicy.Change.CONFLICT && preview.mode == SearchImportPolicy.Mode.REPLACE_CONFLICTS)
        }
        when (preview.section) {
            ADAPTERS -> synchronized(SearchAppAdapterRegistry) {
                val before = SearchAppAdapterRegistry.customSnapshot(context)
                SearchImportPolicy.requireUnchanged(preview.expected, before)
                if (changes) SearchBackupTransaction.commit(before.raw, merged,
                    { SearchAppAdapterRegistry.exportCustom(context) }, { SearchAppAdapterRegistry.replaceCustom(context, it) })
            }
            SHORTCUTS -> synchronized(SearchImportedShortcutRegistry) {
                val before = SearchImportedShortcutRegistry.load(context)
                SearchImportPolicy.requireUnchanged(preview.expected, before)
                if (changes) SearchBackupTransaction.commit(SearchImportedShortcutRegistry.exportCustom(context), merged,
                    { SearchImportedShortcutRegistry.exportCustom(context) }, { SearchImportedShortcutRegistry.replaceCustom(context, it) })
            }
            else -> error("不支持的候选分区")
        }
    }
}
