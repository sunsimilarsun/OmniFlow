package dev.omniflow.todo

import android.content.Context
import android.graphics.Paint
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.CheckBox
import android.widget.TextView

internal class TaskRows(
    private val onToggle: (Task) -> Unit,
    private val onEdit: (Task) -> Unit,
) : BaseAdapter() {
    private var tasks = emptyList<Task>()
    private var today = TaskDay.at()

    fun show(values: List<Task>, date: TaskDay) {
        if (tasks == values && today == date) return
        tasks = values
        today = date
        notifyDataSetChanged()
    }

    override fun getCount(): Int = tasks.size
    override fun getItem(position: Int) = tasks[position]
    override fun getItemId(position: Int) = position.toLong()

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val row = convertView ?: LayoutInflater.from(parent.context)
            .inflate(R.layout.task_item, parent, false)
        val task = getItem(position)
        val context = row.context
        val check = row.findViewById<CheckBox>(R.id.complete)
        val title = row.findViewById<TextView>(R.id.task_title)
        val date = row.findViewById<TextView>(R.id.task_day)
        val edit = row.findViewById<View>(R.id.open_task)
        title.text = task.title
        title.setTextColor(context.getColor(if (task.done) R.color.muted else R.color.ink))
        title.paintFlags = if (task.done) title.paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
        else title.paintFlags and Paint.STRIKE_THRU_TEXT_FLAG.inv()
        val late = !task.done && task.due != null && task.due.key < today.key
        date.text = dayText(context, task, late)
        date.setTextColor(context.getColor(if (late) R.color.rust else R.color.muted))
        check.isChecked = task.done
        // A completed row moves below open tasks. Stop the old row's checkbox transition
        // before this recycled view is shown with a different title.
        check.jumpDrawablesToCurrentState()
        check.contentDescription = context.getString(
            if (task.done) R.string.reopen_label else R.string.complete_label, task.title,
        )
        check.setOnClickListener {
            // Display the durable state until the transaction commits.
            check.isChecked = task.done
            check.jumpDrawablesToCurrentState()
            onToggle(task)
        }
        edit.contentDescription = context.getString(R.string.edit_label, task.title, date.text)
        edit.setOnClickListener { onEdit(task) }
        return row
    }

    private fun dayText(context: Context, task: Task, late: Boolean): String {
        val day = task.due ?: return context.getString(R.string.undated)
        if (day == today) return context.getString(R.string.today)
        val label = if (day.year == today.year) context.getString(R.string.day_label, day.month, day.day)
        else context.dateLabel(day)
        return if (late) context.getString(R.string.late, label) else label
    }
}
