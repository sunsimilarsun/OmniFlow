package dev.omniflow.rss

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import android.window.BackEvent
import android.window.OnBackAnimationCallback
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private val store by lazy { ReadingStore(getSharedPreferences(ReadingStore.FILE, Context.MODE_PRIVATE)) }
    private val search by lazy { findViewById<EditText>(R.id.search) }
    private val rows by lazy { findViewById<LinearLayout>(R.id.articles) }
    private val feedScroll by lazy { findViewById<ScrollView>(R.id.feed_scroll) }
    private val readerScroll by lazy { findViewById<ScrollView>(R.id.reader_scroll) }
    private val day = SimpleDateFormat("MM/dd HH:mm", Locale.CHINA)
    private val date = SimpleDateFormat("yyyy 年 M 月 d 日  HH:mm", Locale.CHINA)
    private var snapshot = Snapshot()
    private var source: Source? = null
    private var shelf = Shelf.ALL
    private var current: Article? = null
    private var busy = false
    private var removeBackCallback: (() -> Unit)? = null
    private var sampleDialog: AlertDialog? = null

    private val tabs = linkedMapOf(
        Shelf.ALL to Pair(R.id.all, R.string.tab_all),
        Shelf.UNREAD to Pair(R.id.unread, R.string.tab_unread),
        Shelf.READ to Pair(R.id.read, R.string.tab_read),
        Shelf.SAVED to Pair(R.id.saved, R.string.tab_saved),
    )

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        setContentView(R.layout.activity_main)
        applyInsets()
        source = Source.entries.find { it.code == state?.getString("source") }
        shelf = Shelf.entries.find { it.name == state?.getString("shelf") } ?: Shelf.ALL
        search.setText(state?.getString("query").orEmpty())
        bindControls()
        loadSamples(damaged = state?.getBoolean("damaged") == true, initial = true, restore = state)
    }

    @Suppress("DEPRECATION")
    private fun applyInsets() {
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            view(android.R.id.content).setOnApplyWindowInsetsListener { root, insets ->
                val safe = insets.getInsets(
                    WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime(),
                )
                root.setPadding(safe.left, safe.top, safe.right, safe.bottom)
                insets
            }
        }
    }

    private fun bindControls() {
        view(R.id.source).setOnClickListener { sourceDialog() }
        view(R.id.reload).setOnClickListener { loadSamples() }
        view(R.id.options).setOnClickListener { sampleOptions() }
        view(R.id.retry).setOnClickListener { loadSamples() }
        view(R.id.clear).setOnClickListener { search.text.clear() }
        view(R.id.show_all).setOnClickListener {
            source = null
            shelf = Shelf.ALL
            search.text.clear()
            refreshList()
        }
        for ((filter, pair) in tabs) {
            view(pair.first).setOnClickListener {
                hideKeyboard()
                shelf = filter
                refreshList()
            }
        }
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) = refreshList()
        })
        search.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_SEARCH) {
                hideKeyboard()
                true
            } else false
        }
        view(R.id.back).setOnClickListener { returnToList() }
        view(R.id.toggle_read).setOnClickListener {
            current?.let { item ->
                store.markRead(item, !store.flags(item).read)
                updateReaderActions(item)
            }
        }
        view(R.id.toggle_save).setOnClickListener {
            current?.let { item ->
                store.favorite(item, !store.flags(item).saved)
                updateReaderActions(item)
            }
        }
    }

    private fun hideKeyboard() {
        getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(search.windowToken, 0)
        search.clearFocus()
    }

    /** Parsing happens on a single worker. Old content stays usable while a refresh is pending. */
    private fun loadSamples(damaged: Boolean = false, initial: Boolean = false, restore: Bundle? = null) {
        if (busy) return
        busy = true
        val prior = snapshot
        val assetManager = applicationContext.assets
        indicateLoading()
        worker.execute {
            val loader = Library { assetManager.open(it) }
            val baseline = if (damaged && initial) loader.load() else prior
            val result = loader.load(baseline, damaged)
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                snapshot = result
                busy = false
                indicateLoading()
                refreshList()
                if (initial && restore != null) {
                    val item = result.items.firstOrNull { it.key == restore.getString("article") }
                    feedScroll.post { feedScroll.scrollTo(0, restore.getInt("listY")) }
                    // Restoring an open article must not undo a manual "mark unread".
                    if (item != null) open(item, restore.getInt("articleY"))
                } else if (!initial && result.problems.isNotEmpty() && feedScroll.scrollY > 0) {
                    // The toolbar remains accessible even when the warning area has scrolled offscreen.
                    feedScroll.post { feedScroll.scrollTo(0, 0) }
                } else if (!initial && result.problems.isEmpty() && current == null) {
                    val msg = if (prior.problems.isEmpty()) R.string.samples_loaded else R.string.recovered
                    Toast.makeText(this, getString(msg, result.items.size), Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun indicateLoading() {
        view(R.id.loading).show(busy)
        for (id in listOf(R.id.reload, R.id.options, R.id.retry, R.id.source)) {
            view(id).isEnabled = !busy
        }
    }

    private fun sampleOptions() {
        hideKeyboard()
        sampleDialog = AlertDialog.Builder(this)
            .setTitle(R.string.options)
            .setMessage(R.string.sample_notice)
            .setPositiveButton(R.string.sample_test) { _, _ -> loadSamples(damaged = true) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun sourceName(selected: Source?) = when (selected) {
        null -> getString(R.string.all_sources)
        else -> snapshot.subscriptions[selected]?.title ?: getString(R.string.source_missing, selected.code)
    }

    private fun sourceDialog() {
        hideKeyboard()
        val options = listOf<Source?>(null) + Source.entries
        val labels = options.map { id ->
            val feed = snapshot.subscriptions[id]
            val unread = snapshot.select(id, "").count { !store.flags(it).read }
            val label = getString(R.string.source_meta, sourceName(id), unread)
            val full = if (feed == null) label else "$label · ${feed.format}"
            if (id != null && id in snapshot.problems) getString(R.string.source_warning, full) else full
        }.toTypedArray()
        sampleDialog = AlertDialog.Builder(this)
            .setTitle(R.string.choose_source)
            .setSingleChoiceItems(labels, options.indexOf(source)) { dialog, index ->
                source = options[index]
                refreshList()
                dialog.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun refreshList() {
        val name = sourceName(source)
        label(R.id.source).text = name
        view(R.id.source).contentDescription = getString(R.string.source_button, name)
        label(R.id.source_count).text = getString(R.string.offline_sources, snapshot.subscriptions.size)
        val query = search.text.toString()
        view(R.id.clear).show(query.isNotEmpty())
        showProblems()
        val candidates = snapshot.select(source, query).map { it to store.flags(it) }
        for ((s, spec) in tabs) {
            val tab = label(spec.first)
            tab.text = getString(spec.second, candidates.count { s.accepts(it.second) })
            tab.isSelected = s == shelf
            tab.setTextColor(getColor(if (s == shelf) R.color.forest else R.color.muted))
        }
        rows.removeAllViews()
        for ((item, flags) in candidates) {
            if (shelf.accepts(flags)) addRow(item, flags)
        }
        view(R.id.empty_panel).show(!busy && rows.childCount == 0 && snapshot.subscriptions.isNotEmpty())
        label(R.id.empty_text).setText(when {
            query.isNotBlank() -> R.string.no_results
            shelf == Shelf.UNREAD -> R.string.no_unread
            shelf == Shelf.SAVED -> R.string.no_saved
            else -> R.string.no_results
        })
    }

    private fun addRow(item: Article, flags: Flags) {
        val row = layoutInflater.inflate(R.layout.article_row, rows, false)
        val time = item.publishedAt?.let { day.format(Date(it)) } ?: getString(R.string.missing_date)
        row.findViewById<TextView>(R.id.row_meta).apply {
            text = getString(R.string.list_meta, item.publication, time)
            setTextColor(getColor(if (item.source == Source.COAST) R.color.green else R.color.rust))
        }
        row.findViewById<TextView>(R.id.row_state).apply {
            setText(if (flags.read) R.string.read else R.string.unread)
            setTextColor(getColor(if (flags.read) R.color.muted else R.color.green))
        }
        row.findViewById<TextView>(R.id.row_title).apply {
            text = item.title
            setTypeface(Typeface.DEFAULT, if (flags.read) Typeface.NORMAL else Typeface.BOLD)
            setTextColor(getColor(if (flags.read) R.color.muted else R.color.ink))
        }
        row.findViewById<TextView>(R.id.row_summary).apply {
            text = item.summary
            show(item.summary.isNotBlank())
        }
        row.findViewById<View>(R.id.open_article).setOnClickListener { open(item) }
        row.findViewById<ImageButton>(R.id.quick_save).apply {
            setImageResource(if (flags.saved) R.drawable.ic_starred else R.drawable.ic_star)
            contentDescription = getString(R.string.bookmark_button, favoriteLabel(flags), item.title)
            setOnClickListener {
                store.favorite(item, !store.flags(item).saved)
                refreshList()
            }
        }
        rows.addView(row)
    }

    private fun showProblems() {
        view(R.id.error_panel).show(snapshot.problems.isNotEmpty())
        label(R.id.error_text).text = snapshot.problems.entries.joinToString("\n") { (id, reason) ->
            val message = when (reason) {
                FeedException.Problem.MALFORMED -> R.string.malformed
                FeedException.Problem.UNAVAILABLE -> R.string.unavailable
                FeedException.Problem.BLOCKED -> R.string.blocked
                FeedException.Problem.LIMIT -> R.string.limit
                FeedException.Problem.UNSUPPORTED -> R.string.unsupported
                FeedException.Problem.INCOMPLETE -> R.string.incomplete
            }
            val info = snapshot.subscriptions[id]?.let { getString(R.string.keep_last, it.items.size) }
                ?: getString(R.string.no_snapshot)
            getString(R.string.load_problem, sourceName(id), getString(message), info)
        }
    }

    private fun open(item: Article, restoredY: Int? = null) {
        hideKeyboard()
        if (restoredY == null) store.markRead(item, true)
        current = item
        view(R.id.home).show(false)
        view(R.id.reader).show(true)
        val time = item.publishedAt?.let { date.format(Date(it)) } ?: getString(R.string.missing_date)
        label(R.id.reader_meta).text = getString(R.string.reader_meta, item.publication, time)
        label(R.id.reader_title).text = item.title
        label(R.id.reader_summary).apply {
            text = item.summary
            show(item.summary.isNotBlank())
        }
        label(R.id.reader_body).text = item.body.ifBlank {
            getString(if (item.summary.isBlank()) R.string.title_only else R.string.summary_only)
        }
        label(R.id.reader_address).text = item.address ?: getString(R.string.no_link)
        updateReaderActions(item)
        readerScroll.post { readerScroll.scrollTo(0, restoredY ?: 0) }
        registerReaderBack()
    }

    private fun registerReaderBack() {
        if (Build.VERSION.SDK_INT < 33 || removeBackCallback != null) return
        val callback: OnBackInvokedCallback = if (Build.VERSION.SDK_INT >= 34) {
            object : OnBackAnimationCallback {
                override fun onBackProgressed(event: BackEvent) {
                    val direction = if (event.swipeEdge == BackEvent.EDGE_LEFT) 1f else -1f
                    view(R.id.reader).translationX =
                        direction * 28f * resources.displayMetrics.density * event.progress
                }

                override fun onBackCancelled() {
                    view(R.id.reader).translationX = 0f
                }

                override fun onBackInvoked() = returnToList()
            }
        } else {
            OnBackInvokedCallback { returnToList() }
        }
        onBackInvokedDispatcher.registerOnBackInvokedCallback(
            OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback,
        )
        removeBackCallback = { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(callback) }
    }

    private fun favoriteLabel(flags: Flags) =
        getString(if (flags.saved) R.string.remove_favorite else R.string.add_favorite)

    private fun updateReaderActions(item: Article) {
        val flags = store.flags(item)
        label(R.id.reader_state).setText(if (flags.read) R.string.read else R.string.unread)
        label(R.id.toggle_read).setText(if (flags.read) R.string.mark_unread else R.string.mark_read)
        label(R.id.toggle_save).text = favoriteLabel(flags)
    }

    private fun returnToList() {
        removeBackCallback?.invoke()
        removeBackCallback = null
        current = null
        view(R.id.reader).translationX = 0f
        view(R.id.reader).show(false)
        view(R.id.home).show(true)
        refreshList()
    }

    // Only API 24–32 uses this fallback. API 33+ registers OnBackInvokedCallback in open().
    @android.annotation.SuppressLint("GestureBackNavigation")
    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        if (Build.VERSION.SDK_INT < 33 && current != null) returnToList() else super.onBackPressed()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("source", source?.code)
        outState.putString("shelf", shelf.name)
        outState.putString("query", search.text.toString())
        outState.putString("article", current?.key)
        outState.putInt("listY", feedScroll.scrollY)
        outState.putInt("articleY", readerScroll.scrollY)
        outState.putBoolean("damaged", snapshot.problems[Source.COAST] == FeedException.Problem.MALFORMED)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        worker.shutdownNow()
        sampleDialog?.dismiss()
        removeBackCallback?.invoke()
        super.onDestroy()
    }

    private fun view(id: Int): View = findViewById(id)
    private fun label(id: Int): TextView = findViewById(id)
    private fun View.show(visible: Boolean) {
        visibility = if (visible) View.VISIBLE else View.GONE
    }
}
