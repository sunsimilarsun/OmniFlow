package dev.omniflow.omniflow

import android.os.Handler
import android.os.Looper
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** Process-local evidence, never a persisted or assumed current grant. */
internal object SearchRootRecentCheck {
    @Volatile var latest: SearchRootAuthorizationSession.Check? = null
}

/** Retained across a configuration change. Detaching a paused screen never cancels consented su. */
internal class SearchRootAuthorizationSession(
    private val verify: () -> SearchRootProbe.Outcome = { SearchRootProbe.verify() },
    initial: Check? = SearchRootRecentCheck.latest,
    private val remember: (Check) -> Unit = { SearchRootRecentCheck.latest = it }
) {
    data class Check(val outcome: SearchRootProbe.Outcome, val checkedAtMillis: Long)
    data class State(val running: Boolean = false, val last: Check? = null)
    private val ui = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { task -> Thread(task, "search-root-authorization").apply { isDaemon = true } }
    private var job: Future<*>? = null
    private var generation = 0L
    private var closed = false
    private var listener: ((State) -> Unit)? = null
    var state = State(last = initial)
        private set

    fun attach(listener: (State) -> Unit) { this.listener = listener; listener(state) }
    fun detach() { listener = null }
    fun start() {
        if (closed || state.running) return
        val token = ++generation
        state = state.copy(running = true); listener?.invoke(state)
        job = worker.submit {
            val result = verify()
            ui.post {
                if (closed || token != generation) return@post
                val check = Check(result, System.currentTimeMillis())
                state = State(last = check); job = null; remember(check); listener?.invoke(state)
            }
        }
    }
    fun cancel() {
        if (!state.running) return
        generation++; job?.cancel(true); job = null
        state = State(last = Check(SearchRootProbe.Outcome(SearchRootProbe.Status.CANCELLED, 0), System.currentTimeMillis()))
        state.last?.let(remember)
        listener?.invoke(state)
    }
    fun close() { cancel(); closed = true; detach(); worker.shutdownNow(); ui.removeCallbacksAndMessages(null) }
}
