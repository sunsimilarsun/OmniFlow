package dev.omniflow.omniflow

import android.app.Activity
import android.app.AlertDialog
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import dev.omniflow.browser.R

/** Keeps one visible resource list current without reopening dialogs after background work. */
internal class BrowserMediaPanel(
    private val activity: Activity,
    private val onSelect: (MediaSniffer.Candidate) -> Unit,
    private val onSave: (MediaSniffer.Candidate) -> Unit,
    private val onMore: (MediaSniffer.Candidate) -> Unit,
    private val onRescan: () -> Unit,
) {
    private var rows = emptyList<MediaSniffer.Candidate>()
    private var sections = BrowserMediaPresentation.Sections(emptyList(), emptyList())
    private var webEntriesExpanded = false
    private var webEntriesToggle: Button? = null
    private var dialog: AlertDialog? = null
    private var adapter: ArrayAdapter<String>? = null
    private var summary: TextView? = null
    val showing: Boolean get() = dialog?.isShowing == true

    private data class RowViews(val root: LinearLayout, val label: TextView,
        val play: Button, val save: Button, val more: Button)

    fun show(candidates: List<MediaSniffer.Candidate>, detail: String) {
        if (activity.isFinishing || activity.isDestroyed) return
        dismiss()
        val p = OmniPalette.current(activity)
        val builder = AlertDialog.Builder(activity, if (p.dark) android.R.style.Theme_Material_Dialog_Alert
            else android.R.style.Theme_Material_Light_Dialog_Alert)
        val context = builder.context
        val dp = { n: Int -> OmniNativeUi.dp(context, n) }
        summary = TextView(context).apply { textSize = 12f; setTextColor(p.secondary); setPadding(0, dp(8), 0, 0) }
        webEntriesToggle = Button(context).apply {
            isAllCaps = false
            visibility = View.GONE
            setOnClickListener { webEntriesExpanded = !webEntriesExpanded; renderRows() }
        }
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(16), dp(20), dp(8))
            addView(TextView(context).apply { text = "媒体资源"; textSize = 20f; setTextColor(p.text) })
            addView(summary)
            addView(webEntriesToggle)
        }
        adapter = object : ArrayAdapter<String>(context, android.R.layout.simple_list_item_1, mutableListOf()) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val holder = convertView?.tag as? RowViews ?: run {
                    val label = TextView(context).apply { textSize = 15f; setTextColor(p.text); setPadding(0, 0, 0, dp(4)) }
                    val play = Button(context).apply { isAllCaps = false; isFocusable = false }
                    val save = Button(context).apply { text = "保存"; isAllCaps = false; isFocusable = false }
                    val more = Button(context).apply { text = "更多"; isAllCaps = false; isFocusable = false }
                    val root = LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), dp(8))
                        addView(label)
                        addView(LinearLayout(context).apply {
                            addView(play, LinearLayout.LayoutParams(0, dp(48), 1f))
                            addView(save, LinearLayout.LayoutParams(0, dp(48), 1f))
                            addView(more, LinearLayout.LayoutParams(0, dp(48), 1f))
                        })
                    }
                    RowViews(root, label, play, save, more).also { root.tag = it }
                }
                val candidate = rows.getOrNull(position) ?: return holder.root.apply {
                    holder.label.text = ""
                    holder.label.setOnClickListener(null)
                    listOf(holder.play, holder.save, holder.more).forEach { it.isEnabled = false; it.setOnClickListener(null) }
                }
                holder.label.text = getItem(position)
                holder.play.isEnabled = true
                val webEntry = BrowserMediaPresentation.isWebEntry(candidate)
                val pageEntry = BrowserMediaPresentation.isPageEntry(candidate)
                val navigationEntry = webEntry || pageEntry
                holder.more.isEnabled = !navigationEntry
                holder.play.text = if (pageEntry) "打开预览" else if (webEntry) "查看网页入口" else if (candidate.canTryPlayback) "播放" else "查看"
                holder.save.visibility = if (navigationEntry) View.GONE else View.VISIBLE
                holder.more.visibility = if (navigationEntry) View.GONE else View.VISIBLE
                holder.save.isEnabled = !navigationEntry && candidate.canTryPlayback
                holder.play.contentDescription = "${holder.play.text} ${BrowserMediaPresentation.title(candidate)}"
                holder.save.contentDescription = "保存 ${BrowserMediaPresentation.title(candidate)}为视频文件"
                holder.more.contentDescription = "${BrowserMediaPresentation.title(candidate)}的更多操作"
                // A retained row cannot operate on a different resource after an asynchronous reorder.
                fun current() = rows.firstOrNull { it.id == candidate.id }
                fun select() { current()?.let { dialog?.dismiss(); selectRow(it) } }
                holder.label.setOnClickListener { select() }
                holder.play.setOnClickListener { select() }
                if (navigationEntry) {
                    holder.save.setOnClickListener(null)
                    holder.more.setOnClickListener(null)
                } else {
                    holder.save.setOnClickListener { current()?.let { dialog?.dismiss(); onSave(it) } }
                    holder.more.setOnClickListener { current()?.let { dialog?.dismiss(); onMore(it) } }
                }
                return holder.root
            }
        }
        dialog = builder.setCustomTitle(header).setAdapter(adapter) { _, index ->
            rows.getOrNull(index)?.let(::selectRow)
        }.setNeutralButton("刷新列表", null)
            .setNegativeButton("关闭", null).create().also { d ->
                d.show()
                d.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { onRescan() }
            }
        update(candidates, detail)
    }

    fun update(candidates: List<MediaSniffer.Candidate>, detail: String) {
        if (!showing) return
        sections = BrowserMediaPresentation.sections(candidates)
        if (sections.webEntries.isEmpty()) webEntriesExpanded = false
        summary?.text = detail
        renderRows()
    }

    private fun selectRow(candidate: MediaSniffer.Candidate) {
        if (BrowserMediaPresentation.isWebEntry(candidate)) onMore(candidate) else onSelect(candidate)
    }

    private fun renderRows() {
        rows = sections.primary + if (webEntriesExpanded) sections.webEntries else emptyList()
        webEntriesToggle?.apply {
            visibility = if (sections.webEntries.isEmpty()) View.GONE else View.VISIBLE
            text = activity.getString(if (webEntriesExpanded) R.string.browser_media_web_entries_collapse
                else R.string.browser_media_web_entries_expand, sections.webEntries.size)
        }
        adapter?.apply {
            clear()
            addAll(rows.map { candidate -> if (BrowserMediaPresentation.isWebEntry(candidate))
                BrowserMediaPresentation.webEntryRow(candidate) else BrowserMediaPresentation.row(candidate) })
            notifyDataSetChanged()
        }
    }

    fun dismiss() {
        dialog?.dismiss(); dialog = null; adapter = null; summary = null; rows = emptyList()
        sections = BrowserMediaPresentation.Sections(emptyList(), emptyList())
        webEntriesToggle = null; webEntriesExpanded = false
    }
}
