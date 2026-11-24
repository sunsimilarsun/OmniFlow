package dev.omniflow.omniflow

import android.app.Activity
import android.content.Context
import android.content.Intent

/** Explicit in-app entry points. Settings have their own task affinity, not a resident service.
 * No CLEAR_TOP/CLEAR_TASK: opening Search must not destroy a settings editor or system callback.
 */
internal object SearchSettingsNavigation {
    fun home(context: Context) = launch(context, Intent(context, SearchSettingsHubActivity::class.java))
    fun product(context: Context, page: String) {
        require(page in setOf("sources", "settings", "appearance", "launch", "permissions", "data"))
        if (page == "permissions") { access(context); return }
        if (page == "data") { backup(context); return }
        launch(context, Intent(context, SearchProductActivity::class.java).putExtra("page", page))
    }
    fun access(context: Context, focus: String? = null) {
        require(focus == null || focus in setOf("assistant", "root"))
        launch(context, Intent(context, SearchAccessActivity::class.java).apply {
            if (focus != null) putExtra("focus_permission", focus)
        })
    }
    /** Only call from a visible authorization button; plain access() remains navigation only. */
    fun requestAccess(context: Context, permission: String) {
        require(permission in setOf("assistant", "root"))
        launch(context, Intent(context, SearchAccessActivity::class.java)
            .putExtra("focus_permission", permission).putExtra("request_permission", permission))
    }
    fun icons(context: Context) = launch(context, Intent(context, SearchIconSettingsActivity::class.java))
    fun actions(context: Context) = launch(context, Intent(context, SearchQuickActionsActivity::class.java))
    fun advanced(context: Context, ruleId: String? = null) = launch(context,
        Intent(context, SearchAdvancedActionsActivity::class.java).apply { if (ruleId != null) putExtra("rule_id", ruleId) })
    fun qr(context: Context) = launch(context, Intent(context, SearchQrActivity::class.java))
    fun words(context: Context, text: CharSequence? = null) = launch(context, SearchTextSelectionActivity.intent(context, text))
    fun editAppearance(context: Context, targetKey: String, title: String,
                       packageName: String? = null, fallbackIcon: String? = null) =
        launch(context, SearchAppearanceEditorActivity.intent(context, targetKey, title, packageName, fallbackIcon))
    fun editAppAppearance(context: Context, packageName: String, label: String) =
        editAppearance(context, "app:$packageName", label, packageName, "app:$packageName")
    fun backup(context: Context) = launch(context, Intent(context, SearchBackupActivity::class.java))
    fun personal(context: Context, page: String) {
        require(page in setOf("history", "apps", "pins", "audit"))
        launch(context, Intent(context, SearchPersonalActivity::class.java).putExtra("page", page))
    }
    private fun launch(context: Context, intent: Intent) {
        // From a settings page keep its stack. From Search (or a non-Activity) start/restore
        // the independent management task; never put typed query/history text in its base Intent.
        if (context !is Activity || context is SearchMainActivity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }
}
