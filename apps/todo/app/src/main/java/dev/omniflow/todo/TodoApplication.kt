package dev.omniflow.todo

import android.app.Application
import android.os.Handler
import android.os.Looper
import java.util.concurrent.Executors

class TodoApplication : Application() {
    internal val session by lazy { TaskSession(TaskStore(this)) }
}

internal enum class Failure { STORAGE, STALE }

internal data class Screen(
    val board: Board? = null,
    val busy: Boolean = false,
    val failure: Failure? = null,
    val lastChange: Change? = null,
)

/**
 * Single process-local writer. The worker never holds an Activity, and updates are only
 * published once SQLite has returned from endTransaction. No automatic replay after errors.
 */
internal class TaskSession(private val store: TaskStore) {
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val observers = mutableSetOf<(Screen) -> Unit>()
    var state = Screen()
        private set

    fun attach(observer: (Screen) -> Unit) {
        observers += observer
        if (!state.busy && state.board == null && state.failure == null) request()
        else observer(state)
    }

    fun detach(observer: (Screen) -> Unit) {
        observers -= observer
    }

    fun request(change: Change? = null) {
        if (state.busy || (change != null && state.failure != null)) return
        publish(Screen(board = state.board, busy = true))
        worker.execute {
            val result = try {
                val board = if (change == null) store.read() else store.change(change)
                Screen(board = board, lastChange = change)
            } catch (_: OutOfDate) {
                Screen(failure = Failure.STALE)
            } catch (_: Exception) {
                // Never log task text or a raw SQLite exception.
                Screen(failure = Failure.STORAGE)
            }
            main.post { publish(result) }
        }
    }

    private fun publish(next: Screen) {
        state = next
        observers.toList().forEach { it(next) }
    }
}
