package dev.omniflow.omniflow

import android.app.Activity
import android.app.AlertDialog
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.TextView

/** Keeps one visible resource list current without reopening dialogs after background work. */
internal class BrowserMediaPanel(
    private val activity: Activity,
    private val onSelect: (MediaSniffer.Candidate) -> Unit,
    private val onVerify: () -> Unit,
    private val onRescan: () -> Unit,
) {
    private var rows = emptyList<MediaSniffer.Candidate>()
    private var dialog: AlertDialog? = null
    private var adapter: ArrayAdapter<String>? = null
    private var summary: TextView? = null
    val showing: Boolean get() = dialog?.isShowing == true

    fun show(candidates: List<MediaSniffer.Candidate>, detail: String, groupStates: Map<String, String> = emptyMap()) {
        if (activity.isFinishing || activity.isDestroyed) return
        dismiss()
        val p = OmniPalette.current(activity)
        val builder = AlertDialog.Builder(activity, if (p.dark) android.R.style.Theme_Material_Dialog_Alert
            else android.R.style.Theme_Material_Light_Dialog_Alert)
        val context = builder.context
        val dp = { n: Int -> OmniNativeUi.dp(context, n) }
        summary = TextView(context).apply { textSize = 12f; setTextColor(p.secondary); setPadding(0, dp(8), 0, 0) }
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(16), dp(20), dp(8))
            addView(TextView(context).apply { text = "媒体资源"; textSize = 20f; setTextColor(p.text) })
            addView(summary)
        }
        adapter = ArrayAdapter(context, android.R.layout.simple_list_item_1, mutableListOf())
        dialog = builder.setCustomTitle(header).setAdapter(adapter) { _, index ->
            rows.getOrNull(index)?.let(onSelect)
        }.setPositiveButton("核验下载条件", null).setNeutralButton("检查页面", null)
            .setNegativeButton("关闭", null).create().also { d ->
                d.show()
                d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { onVerify() }
                d.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { onRescan() }
            }
        update(candidates, detail, groupStates)
    }

    fun update(candidates: List<MediaSniffer.Candidate>, detail: String, groupStates: Map<String, String> = emptyMap()) {
        if (!showing) return
        rows = BrowserMediaPresentation.orderedCandidates(candidates)
        summary?.text = detail
        adapter?.apply {
            clear()
            addAll(rows.map { candidate -> BrowserMediaPresentation.row(candidate,
                BrowserMediaPresentation.hasVerifiedAlternative(candidate, rows)) +
                groupStates[candidate.id]?.takeIf { it.isNotBlank() }?.let { "\n$it" }.orEmpty() })
            notifyDataSetChanged()
        }
    }

    fun dismiss() {
        dialog?.dismiss(); dialog = null; adapter = null; summary = null; rows = emptyList()
    }
}
