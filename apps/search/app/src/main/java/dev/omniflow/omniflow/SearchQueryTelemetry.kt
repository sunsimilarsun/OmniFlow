package dev.omniflow.omniflow

import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.os.Trace
import android.view.View
import android.view.ViewTreeObserver

/**
 * Opt-in, in-process query measurement. No query text, labels, logging, network or disk writes.
 * The perftest-only Instrumentation supplies a sink; normal builds do no work beyond a null check.
 * draw means an about-to-draw traversal; frame_commit means swap-chain submission, NOT display.
 */
internal object SearchQueryTelemetry {
    data class Event(val sample: String, val generation: Long, val stage: String,
                     val atNs: Long, val inputAtNs: Long, val queryLength: Int)
    @Volatile var listener: ((Event) -> Unit)? = null
    @Volatile var desiredResult: ((NativeLocalSearch.Item) -> Boolean)? = null
    @Volatile private var sample: String? = null
    @Volatile private var current: Probe? = null
    private class Probe(val sample: String, val generation: Long, val inputAtNs: Long,
                        val queryLength: Int) {
        val stages = mutableSetOf<String>()
        val watches = mutableMapOf<String, DrawWatch>()
    }

    /** Main thread, immediately before the test changes the real EditText. */
    fun arm(sampleId: String) {
        cancel()
        sample = sampleId
    }

    /** inputAtNs is captured by the TextWatcher, and preserved across same-query refreshes. */
    fun begin(generation: Long, queryLength: Int, inputAtNs: Long) {
        if (listener == null) return
        val id = sample ?: return
        if (queryLength == 0 || inputAtNs <= 0L) return
        val old = current
        if (old != null && old.generation == generation) return
        old?.let { emit(it, "superseded"); it.watches.values.forEach(DrawWatch::close) }
        val probe = Probe(id, generation, inputAtNs, queryLength)
        current = probe
        emit(probe, "input")
    }

    /** May run on query workers. Only the first marker of each name/generation is recorded. */
    fun stage(generation: Long, name: String) {
        if (listener == null) return
        val probe = current?.takeIf { it.generation == generation } ?: return
        require(name.matches(Regex("[a-z_]{1,40}"))) { "Stage must be a constant identifier" }
        emit(probe, name)
    }

    /**
     * Main thread. The caller must return a CURRENT, permission-filtered, actionable result card,
     * never a previous-generation row, heading, loading message or generic web-search action.
     * The lambda is re-evaluated at draw and frame-commit time.
     */
    fun watchFirstDraw(generation: Long, root: View, currentCandidate: () -> View?) =
        watchDraw(generation, root, "first_result_draw", currentCandidate)

    fun watchDraw(generation: Long, root: View, stage: String, currentCandidate: () -> View?) {
        if (listener == null) return
        val probe = current?.takeIf { it.generation == generation } ?: return
        if (stage in probe.watches) return
        DrawWatch(probe, root, stage, currentCandidate).also { probe.watches[stage] = it; it.attach() }
    }

    /** Main thread: destroy/query-session cancellation or a completed measurement sample. */
    fun cancel() {
        current?.watches?.values?.forEach(DrawWatch::close)
        current = null
        sample = null
    }

    private fun emit(probe: Probe, stage: String, atNs: Long = SystemClock.elapsedRealtimeNanos()) {
        val sink = listener ?: return
        if (current !== probe) return
        synchronized(probe.stages) {
            if (!probe.stages.add(stage)) return
        }
        Trace.beginSection("SearchQuery/" + stage)
        Trace.endSection()
        sink(Event(probe.sample, probe.generation, stage, atNs, probe.inputAtNs, probe.queryLength))
    }

    private class DrawWatch(val probe: Probe, val root: View, val stage: String, val candidate: () -> View?) :
        ViewTreeObserver.OnPreDrawListener, ViewTreeObserver.OnDrawListener {
        private var observer: ViewTreeObserver? = null
        private var firstDraw = false
        private var commitArmed = false
        private var closed = false
        private var commit: Runnable? = null
        private val visibleRect = Rect()

        private fun ready(): Boolean {
            if (closed || current !== probe) return false
            val view = candidate() ?: return false
            return view.isAttachedToWindow && view.isShown && view.isEnabled &&
                view.width > 0 && view.height > 0 && view.getGlobalVisibleRect(visibleRect) &&
                !visibleRect.isEmpty
        }

        fun attach() {
            observer = root.viewTreeObserver.takeIf { it.isAlive }?.also {
                it.addOnPreDrawListener(this)
                it.addOnDrawListener(this)
            }
        }

        override fun onPreDraw(): Boolean {
            if (stage != "first_result_draw" || !ready() || commitArmed || Build.VERSION.SDK_INT < 29 || !root.isHardwareAccelerated)
                return true
            commitArmed = true
            val callback = Runnable {
                val atNs = SystemClock.elapsedRealtimeNanos()
                // The render callback is not assumed to run on the main thread.
                root.post {
                    if (firstDraw && ready()) emit(probe, "frame_commit", atNs)
                    close()
                }
            }
            commit = callback
            observer?.takeIf { it.isAlive }?.registerFrameCommitCallback(callback)
            return true
        }

        override fun onDraw() {
            if (firstDraw || !ready()) return
            firstDraw = true
            emit(probe, stage)
            // ViewTreeObserver forbids removing OnDrawListener from inside onDraw.
            root.post {
                observer?.takeIf { it.isAlive }?.let {
                    it.removeOnDrawListener(this)
                    it.removeOnPreDrawListener(this)
                }
                if (!commitArmed) close()
            }
        }

        fun close() {
            if (closed) return
            closed = true
            observer?.takeIf { it.isAlive }?.let {
                it.removeOnDrawListener(this)
                it.removeOnPreDrawListener(this)
                if (Build.VERSION.SDK_INT >= 29) commit?.let(it::unregisterFrameCommitCallback)
            }
            observer = null
        }
    }
}
