package dev.omniflow.todo

import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.content.Context
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.RadioGroup
import android.widget.TextView
import java.util.UUID

internal fun Context.dateLabel(day: TaskDay) =
    getString(R.string.day_with_year, day.year, day.month, day.day)

/** A native editor. Only an explicit save sends the draft to the database writer. */
internal class TaskEditor(
    private val activity: Activity,
    private val submit: (Change.Save) -> Unit,
) {
    private lateinit var draft: Change.Save
    private lateinit var name: EditText
    private lateinit var error: TextView
    private lateinit var dayButton: Button
    private lateinit var choices: RadioGroup
    private var dialog: AlertDialog? = null
    private var calendar: DatePickerDialog? = null
    private var saving = false

    fun open(task: Task?, defaultDay: TaskDay?) {
        if (dialog != null) return
        val input = if (task == null) {
            Change.Save(UUID.randomUUID().toString(), null, "", defaultDay)
        } else Change.Save(task.key, task.revision, task.title, task.due)
        show(input)
    }

    private fun show(input: Change.Save) {
        draft = input
        val content = activity.layoutInflater.inflate(R.layout.editor, null)
        name = content.findViewById(R.id.task_name)
        error = content.findViewById(R.id.field_error)
        dayButton = content.findViewById(R.id.choose_day)
        choices = content.findViewById(R.id.day_choices)
        name.setText(draft.title)
        name.setSelection(name.length())
        name.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (name.isEnabled && error.visibility == View.VISIBLE &&
                    runCatching { checkedTitle(s.toString()) }.isSuccess
                ) {
                    error.visibility = View.GONE
                }
            }
        })
        name.setOnEditorActionListener { _, action, event ->
            val enter = event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
            if (action == EditorInfo.IME_ACTION_DONE || enter) {
                save()
                true
            } else false
        }
        dayButton.setOnClickListener { pickDay(draft.due ?: TaskDay.at()) }
        choices.findViewById<View>(R.id.due_today).setOnClickListener { setDay(TaskDay.at()) }
        choices.findViewById<View>(R.id.due_tomorrow).setOnClickListener { setDay(TaskDay.at(offsetDays = 1)) }
        choices.findViewById<View>(R.id.due_none).setOnClickListener { setDay(null) }
        setDay(draft.due)
        val creating = draft.expectedRevision == null
        val editor = AlertDialog.Builder(activity)
            .setTitle(if (creating) R.string.create else R.string.edit)
            .setView(content)
            .setPositiveButton(if (creating) R.string.create_confirm else R.string.save, null)
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog = editor
        editor.setOnDismissListener {
            if (dialog === editor) {
                dialog = null
                saving = false
            }
        }
        editor.setCanceledOnTouchOutside(false)
        editor.show()
        editor.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { save() }
        name.requestFocus()
        editor.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
    }

    fun refreshDates() {
        // A draft keeps its explicit date when the day changes. Refresh only the quick picks.
        if (dialog?.isShowing == true) setDay(draft.due)
    }

    private fun setDay(day: TaskDay?) {
        draft = draft.copy(due = day)
        val full = day?.let(activity::dateLabel) ?: activity.getString(R.string.undated)
        val config = activity.resources.configuration
        val compact = config.screenWidthDp / config.fontScale < 285f
        dayButton.text = if (compact && day != null) {
            activity.getString(R.string.compact_day, day.year, day.month, day.day)
        } else full
        dayButton.contentDescription = activity.getString(R.string.date_button, full)
        when (day) {
            null -> choices.check(R.id.due_none)
            TaskDay.at() -> choices.check(R.id.due_today)
            TaskDay.at(offsetDays = 1) -> choices.check(R.id.due_tomorrow)
            else -> choices.clearCheck()
        }
    }

    private fun pickDay(start: TaskDay) {
        if (calendar != null || saving) return
        val picker = DatePickerDialog(
            activity,
            { _, year, zeroBasedMonth, day -> setDay(TaskDay(year, zeroBasedMonth + 1, day)) },
            start.year, start.month - 1, start.day,
        )
        calendar = picker
        picker.setOnDismissListener { if (calendar === picker) calendar = null }
        picker.show()
    }

    private fun save() {
        val editor = dialog ?: return
        if (saving || !editor.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled) return
        val valid = try {
            checkedTitle(name.text.toString())
        } catch (_: IllegalArgumentException) {
            error.setText(R.string.title_invalid)
            error.visibility = View.VISIBLE
            name.requestFocus()
            return
        }
        error.visibility = View.GONE
        draft = draft.copy(title = valid)
        saving = true
        submit(draft)
    }

    /** A recreated activity resolves in-flight saves by key and content, never by replaying them. */
    fun reconcile(screen: Screen): Task? {
        val editor = dialog ?: return null
        val enabled = !screen.busy && screen.failure == null
        name.isEnabled = enabled
        dayButton.isEnabled = enabled
        for (i in 0 until choices.childCount) choices.getChildAt(i).isEnabled = enabled
        editor.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = enabled
        editor.getButton(AlertDialog.BUTTON_NEGATIVE).isEnabled = !screen.busy
        editor.setCancelable(!screen.busy)
        if (screen.busy) return null
        if (screen.failure != null) {
            error.setText(if (screen.failure == Failure.STALE) R.string.stale_task else R.string.write_error)
            error.visibility = View.VISIBLE
            editor.getButton(AlertDialog.BUTTON_NEGATIVE).setText(R.string.back_to_list)
            saving = false
            return null
        }
        if (!saving) return null
        saving = false
        val stored = screen.board?.tasks?.find { it.key == draft.key }
        if (stored != null && stored.title == draft.title && stored.due == draft.due) {
            close()
            return stored
        }
        error.setText(R.string.write_error)
        error.visibility = View.VISIBLE
        return null
    }

    fun snapshot(): Bundle? {
        if (dialog?.isShowing != true) return null
        return Bundle().apply {
            putString("key", draft.key)
            putLong("revision", draft.expectedRevision ?: 0L)
            putString("title", name.text.toString())
            putInt("day", draft.due?.key ?: 0)
            putBoolean("saving", saving)
            calendar?.datePicker?.let { putInt("picker", TaskDay(it.year, it.month + 1, it.dayOfMonth).key) }
        }
    }

    fun restore(state: Bundle) {
        val key = state.getString("key") ?: return
        val revision = state.getLong("revision").takeIf { it > 0 }
        val due = state.getInt("day").takeIf { it > 0 }?.let(TaskDay::decode)
        val title = state.getString("title").orEmpty()
        saving = state.getBoolean("saving")
        show(Change.Save(key, revision, if (saving) title.trim() else title, due))
        state.getInt("picker").takeIf { it > 0 }?.let { pickDay(TaskDay.decode(it)) }
    }

    fun close() {
        calendar?.dismiss()
        calendar = null
        dialog?.dismiss()
        dialog = null
        saving = false
    }
}
