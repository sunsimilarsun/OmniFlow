package dev.omniflow.todo

import android.app.Activity
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    private val session: TaskSession get() = (application as TodoApplication).session
    private val editor by lazy { TaskEditor(this) { session.request(it) } }
    private val observer: (Screen) -> Unit = ::onScreen
    private val rows = TaskRows(::toggle, ::edit)
    private lateinit var filters: RadioGroup
    private lateinit var list: ListView
    private lateinit var create: Button
    private var today = TaskDay.at()
    private val clock = Handler(Looper.getMainLooper())
    private val dateCheck = object : Runnable {
        override fun run() {
            val current = TaskDay.at()
            if (current != today) {
                today = current
                editor.refreshDates()
                render(session.state)
            }
            // Foreground only. Handles changes to both the clock and the local time zone.
            clock.postDelayed(this, 60_000L - System.currentTimeMillis() % 60_000L)
        }
    }

    private val filter: Filter
        get() = when (filters.checkedRadioButtonId) {
            R.id.filter_all -> Filter.ALL
            R.id.filter_undated -> Filter.UNDATED
            else -> Filter.TODAY
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        setupWindow()
        create = findViewById(R.id.create)
        list = findViewById(R.id.tasks)
        list.adapter = rows
        list.itemsCanFocus = true
        filters = findViewById(R.id.filters)
        filters.check(savedInstanceState?.getInt("filter", R.id.filter_today) ?: R.id.filter_today)
        filters.setOnCheckedChangeListener { _, _ ->
            render(session.state)
            list.setSelection(0)
        }
        create.setOnClickListener {
            if (ready()) editor.open(null, if (filter == Filter.UNDATED) null else TaskDay.at())
        }
        findViewById<View>(R.id.retry).setOnClickListener { session.request() }
        findViewById<View>(R.id.undo).setOnClickListener {
            session.state.board?.undo?.let { session.request(Change.Undo(it)) }
        }
        findViewById<View>(R.id.dismiss_undo).setOnClickListener {
            session.state.board?.undo?.let { session.request(Change.Dismiss(it)) }
        }
        savedInstanceState?.getBundle("editor")?.let(editor::restore)
    }

    private fun setupWindow() {
        val root = findViewById<View>(R.id.root)
        if (Build.VERSION.SDK_INT >= 35) {
            root.setOnApplyWindowInsetsListener { view, insets ->
                val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
                insets
            }
            root.requestApplyInsets()
        }
        val config = resources.configuration
        val condensed = config.screenHeightDp < 475 || config.fontScale > 1.36f
        findViewById<View>(R.id.mast).visibility =
            if (config.screenHeightDp < 390) View.GONE else View.VISIBLE
        findViewById<View>(R.id.hero).apply {
            clipToOutline = true
            visibility = if (condensed) View.GONE else View.VISIBLE
        }
        findViewById<View>(R.id.landscape).apply {
            if (config.screenWidthDp < 345 || config.fontScale > 1.15f) {
                layoutParams = layoutParams.apply { width = (132 * resources.displayMetrics.density).toInt() }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        today = TaskDay.at()
        editor.refreshDates()
        session.attach(observer)
        dateCheck.run()
    }

    override fun onStop() {
        clock.removeCallbacks(dateCheck)
        session.detach(observer)
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt("filter", filters.checkedRadioButtonId)
        editor.snapshot()?.let { outState.putBundle("editor", it) }
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        editor.close()
        super.onDestroy()
    }

    private fun ready(): Boolean = !session.state.busy && session.state.board != null

    private fun edit(task: Task) {
        if (ready()) editor.open(task, null)
    }

    private fun toggle(task: Task) {
        if (ready()) session.request(Change.Toggle(task.key, task.revision))
    }

    private fun onScreen(screen: Screen) {
        val saved = editor.reconcile(screen)
        if (saved != null && screen.board != null && saved !in screen.board.visible(filter, today)) {
            // Keep a rescheduled task visible without pretending it still belongs to today.
            filters.check(R.id.filter_all)
        }
        render(screen)
        if (saved != null) {
            val position = screen.board?.visible(filter, today)?.indexOf(saved) ?: -1
            if (position >= 0) list.setSelection(position)
            val change = screen.lastChange as? Change.Save
            val message = if (change?.expectedRevision == null) R.string.created else R.string.saved
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        }
    }

    private fun render(screen: Screen) {
        val board = screen.board
        val visible = board?.visible(filter, today).orEmpty()
        val count = visible.size
        val completed = visible.count { it.done }
        val available = !screen.busy && board != null
        create.isEnabled = available
        create.alpha = if (available) 1f else 0.55f
        findViewById<TextView>(R.id.current_day).text = getString(R.string.day_label, today.month, today.day)
        findViewById<TextView>(R.id.headline).text = when {
            screen.failure != null -> getString(R.string.save_failed)
            board == null -> getString(R.string.loading)
            count == 0 -> getString(R.string.ready)
            completed == count -> getString(R.string.all_finished)
            else -> getString(R.string.todo_count, count - completed)
        }
        findViewById<TextView>(R.id.completed_count).apply {
            visibility = if (board == null) View.INVISIBLE else View.VISIBLE
            text = getString(R.string.progress_count, completed, count)
        }
        findViewById<ProgressBar>(R.id.progress).apply {
            max = count.coerceAtLeast(1)
            progress = completed
        }
        rows.show(visible, today)
        list.visibility = if (count > 0) View.VISIBLE else View.GONE
        placeholder(count == 0, screen)
        val receipt = board?.undo
        findViewById<View>(R.id.undo_bar).visibility = if (receipt == null) View.GONE else View.VISIBLE
        if (receipt != null) {
            val task = board.tasks.single { it.key == receipt.taskKey }
            findViewById<TextView>(R.id.undo_message).text = getString(
                if (task.done) R.string.marked_done else R.string.marked_open, task.title,
            )
        }
        findViewById<View>(R.id.undo).isEnabled = available
        findViewById<View>(R.id.dismiss_undo).isEnabled = available
    }

    private fun placeholder(show: Boolean, screen: Screen) {
        findViewById<View>(R.id.empty).visibility = if (show) View.VISIBLE else View.GONE
        if (!show) return
        val (title, hint) = when {
            screen.failure == Failure.STALE -> R.string.stale_task to R.string.write_error
            screen.failure != null -> R.string.save_failed to R.string.storage_error
            screen.board == null -> R.string.loading to null
            filter == Filter.TODAY -> R.string.nothing_due to R.string.no_today_hint
            filter == Filter.UNDATED -> R.string.nothing_undated to R.string.no_dates_hint
            else -> R.string.nothing_here to R.string.first_task
        }
        findViewById<TextView>(R.id.placeholder_title).setText(title)
        findViewById<TextView>(R.id.placeholder_hint).text = hint?.let { getString(it) }.orEmpty()
        findViewById<View>(R.id.retry).visibility = if (screen.failure != null) View.VISIBLE else View.GONE
    }
}
