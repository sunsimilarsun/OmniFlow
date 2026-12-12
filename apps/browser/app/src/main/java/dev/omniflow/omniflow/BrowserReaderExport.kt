package dev.omniflow.omniflow

import android.app.Activity
import android.app.AlertDialog
import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.widget.TextView
import dev.omniflow.browser.R

/** Only the native reader owns this action. Never query the WebView or the clipboard. */
internal class BrowserReaderExport(
    private val activity: Activity,
    private val notice: (String) -> Unit,
    private val save: (Uri, BrowserReaderClip) -> Unit
) {
    companion object {
        const val REQUEST = 5216
    }

    // A selection must not survive a closed reader or enter the saved instance state.
    private var preview: AlertDialog? = null
    private var pending: BrowserReaderClip? = null

    fun clear() {
        pending = null
        preview?.dismiss()
        preview = null
    }

    fun bind(body: TextView, title: String, host: String?) {
        val label = host?.takeIf { it.isNotBlank() && it.length <= 120 } ?: "OmniFlow Browser"
        val heading = title.trim().takeIf {
            it.isNotBlank() && !it.contains("://") && it.none(Char::isISOControl) &&
                it.codePointCount(0, it.length) <= 120
        } ?: activity.getString(R.string.browser_clip_fallback_title)
        body.customSelectionActionModeCallback = object : ActionMode.Callback {
            override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
                menu.add(Menu.NONE, R.id.browser_clip_export, Menu.NONE, R.string.browser_clip_action)
                    .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
                return true
            }

            override fun onPrepareActionMode(mode: ActionMode, menu: Menu) = false
            override fun onDestroyActionMode(mode: ActionMode) = Unit

            override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
                if (item.itemId != R.id.browser_clip_export) return false
                if (!body.isAttachedToWindow || pending != null || preview != null) return true
                val start = minOf(body.selectionStart, body.selectionEnd)
                val end = maxOf(body.selectionStart, body.selectionEnd)
                if (start < 0 || end <= start || end > body.length()) {
                    notice(activity.getString(R.string.browser_clip_select_first))
                    return true
                }
                // Snapshot before finish() clears the native selection. Never fall back to the article.
                val clip = try {
                    BrowserReaderClip.create(heading, body.text.subSequence(start, end).toString(), label)
                } catch (invalid: IllegalArgumentException) {
                    notice(invalid.message ?: activity.getString(R.string.browser_clip_select_first))
                    return true
                }
                mode.finish()
                confirm(clip)
                return true
            }
        }
    }

    private fun confirm(clip: BrowserReaderClip) {
        preview = AlertDialog.Builder(activity)
            .setTitle(R.string.browser_clip_action)
            .setMessage(activity.getString(R.string.browser_clip_preview,
                clip.title, clip.label, clip.text.codePointCount(0, clip.text.length), clip.text))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.browser_clip_confirm) { dialog, _ ->
                if (dialog === preview && !activity.isFinishing && !activity.isDestroyed) choose(clip)
            }
            .setOnDismissListener { if (preview === it) preview = null }
            .show()
    }

    private fun choose(clip: BrowserReaderClip) {
        val picker = Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("application/json")
            .putExtra(Intent.EXTRA_TITLE, clip.fileName)
        pending = clip
        try {
            activity.startActivityForResult(picker, REQUEST)
        } catch (_: RuntimeException) {
            pending = null
            notice(activity.getString(R.string.browser_clip_no_picker))
        }
    }

    fun onResult(resultCode: Int, data: Intent?) {
        val clip = pending
        pending = null
        if (activity.isFinishing || activity.isDestroyed || resultCode != Activity.RESULT_OK) return
        if (clip == null) {
            notice(activity.getString(R.string.browser_clip_expired))
            return
        }
        val uri = runCatching { data?.data }.getOrNull()
        if (uri == null || uri.scheme != ContentResolver.SCHEME_CONTENT || uri.authority.isNullOrBlank()) {
            notice(activity.getString(R.string.browser_clip_invalid_target))
            return
        }
        save(uri, clip)
    }
}
