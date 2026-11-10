package dev.omniflow.omniflow

import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * A bounded, page-scoped automatic verification queue. This class never discovers arbitrary URLs:
 * every job must still be eligible in the tab's collector immediately before it starts.
 * The owner pauses it when the tab is hidden or sniffing/automatic checks are disabled.
 */
class BrowserMediaAutoVerifier internal constructor(
    private val callbackExecutor: Executor,
    private val workers: ExecutorService,
    private val probe: (MediaSniffer.Potential, MediaProbeVerifier.Cancellation) -> MediaProbePolicy.Result
) : AutoCloseable {
    constructor(callbackExecutor: Executor) : this(callbackExecutor, createWorkers(), defaultProbe())

    data class Snapshot(val attempted: Int, val queued: Int, val running: Int, val limitReached: Boolean)

    private class Ledger(val generation: Long) { val attemptedIds = linkedSetOf<String>() }
    private class Job(val target: MediaSniffer.Potential) {
        val cancellation = MediaProbeVerifier.Cancellation()
        var future: Future<*>? = null
        var running = false
    }
    private class Session(val sniffer: MediaSniffer, val ledger: Ledger, var onUpdated: () -> Unit) {
        val jobs = linkedMapOf<String, Job>()
    }

    // The browser has at most eight tabs. Closed tabs can be explicitly forgotten.
    private val ledgers = LinkedHashMap<MediaSniffer, Ledger>()
    private var active: Session? = null
    private var closed = false

    val isBusy: Boolean @Synchronized get() = active?.jobs?.isNotEmpty() == true

    /** Repeated observations may call scan freely; already-attempted identifiers are never retried. */
    @Synchronized
    fun scan(sniffer: MediaSniffer, onUpdated: () -> Unit): Snapshot {
        if (closed) return Snapshot(0, 0, 0, false)
        val generation = sniffer.generation()
        val ledger = ledgers[sniffer]?.takeIf { it.generation == generation }
            ?: Ledger(generation).also { ledgers[sniffer] = it }
        val session = active?.takeIf { it.sniffer === sniffer && it.ledger === ledger }
            ?: run {
                cancelActive()
                Session(sniffer, ledger, onUpdated).also { active = it }
            }
        session.onUpdated = onUpdated
        while (ledgers.size > MAX_REMEMBERED_TABS) {
            val oldest = ledgers.keys.firstOrNull { it !== sniffer } ?: break
            ledgers.remove(oldest)
        }
        enqueueAvailable(session)
        return snapshot(sniffer)
    }

    @Synchronized
    fun snapshot(sniffer: MediaSniffer): Snapshot {
        val ledger = ledgers[sniffer]?.takeIf { it.generation == sniffer.generation() }
        val jobs = active?.takeIf { it.sniffer === sniffer && it.ledger === ledger }?.jobs?.values.orEmpty()
        val attempted = ledger?.attemptedIds?.size ?: 0
        return Snapshot(attempted, jobs.count { !it.running }, jobs.count { it.running },
            attempted >= MediaProbePolicy.MAX_AUTO_PROBES_PER_PAGE)
    }

    /** Cancels sockets and queued work; returning to this page does not reset its retry/budget ledger. */
    @Synchronized fun pause() { cancelActive() }

    @Synchronized fun forget(sniffer: MediaSniffer) {
        if (active?.sniffer === sniffer) cancelActive()
        ledgers.remove(sniffer)
    }

    @Synchronized override fun close() {
        if (closed) return
        closed = true
        cancelActive()
        ledgers.clear()
        workers.shutdownNow()
    }

    // All queue/state mutations are made under this controller's monitor.
    private fun cancelActive() {
        val old = active
        active = null
        old?.jobs?.values?.forEach { job ->
            job.cancellation.cancel()
            job.future?.cancel(true)
        }
        old?.jobs?.clear()
        (workers as? ThreadPoolExecutor)?.purge()
    }

    private fun isCurrent(session: Session): Boolean = !closed && active === session &&
        session.sniffer.generation() == session.ledger.generation

    private fun enqueueAvailable(session: Session) {
        if (!isCurrent(session)) return
        val ledger = session.ledger
        for (target in session.sniffer.probeTargets()) {
            val pending = session.jobs.values.count { !it.running }
            if (ledger.attemptedIds.size + pending >= MediaProbePolicy.MAX_AUTO_PROBES_PER_PAGE) break
            if (target.id in ledger.attemptedIds || target.id in session.jobs ||
                target.pageGeneration != ledger.generation ||
                !session.sniffer.canProbe(target.url, target.contextIdentity, target.pageGeneration)) continue
            val job = Job(target)
            session.jobs[target.id] = job
            try {
                job.future = workers.submit { execute(session, job) }
            } catch (_: RejectedExecutionException) {
                session.jobs.remove(target.id)
                job.cancellation.cancel()
                break
            }
        }
    }

    private fun execute(session: Session, job: Job) {
        val target = job.target
        val shouldStart = synchronized(this) {
            if (!isCurrent(session) || job.cancellation.isCancelled ||
                !session.sniffer.canProbe(target.url, target.contextIdentity, target.pageGeneration)) {
                session.jobs.remove(target.id)
                false
            } else {
                job.running = true
                session.ledger.attemptedIds += target.id
                true
            }
        }
        if (!shouldStart) {
            synchronized(this) { enqueueAvailable(session) }
            dispatchUpdate(session)
            return
        }
        dispatchUpdate(session)
        val result = try { probe(target, job.cancellation) }
        catch (_: Exception) {
            MediaProbePolicy.Result(null, "自动核验未完成，可手动重试")
        }
        synchronized(this) {
            if (!isCurrent(session) || job.cancellation.isCancelled) return
            // canProbe is checked again: a different job may have just identified protection.
            if (session.sniffer.canProbe(target.url, target.contextIdentity, target.pageGeneration)) {
                session.sniffer.observeProbeResult(target.url, result,
                    target.contextIdentity, target.pageGeneration)
            }
            session.jobs.remove(target.id)
            // A master playlist may reveal child playlists. They share the same page budget.
            enqueueAvailable(session)
        }
        dispatchUpdate(session)
    }

    private fun dispatchUpdate(session: Session) {
        try {
            callbackExecutor.execute {
                val callback = synchronized(this) {
                    if (isCurrent(session)) session.onUpdated else null
                }
                callback?.invoke()
            }
        } catch (_: RejectedExecutionException) {
            // The Activity's delivery executor may have already shut down.
        }
    }

    companion object {
        private const val MAX_REMEMBERED_TABS = 8
        private fun defaultProbe(): (MediaSniffer.Potential, MediaProbeVerifier.Cancellation) -> MediaProbePolicy.Result {
            // The verifier's client/DNS boundary can be shared. Request budget and cancellation
            // are local to verify(), so the two workers still have independent lifetimes.
            val verifier = MediaProbeVerifier()
            return { target, cancellation -> verifier.verify(target.url, target.safeHeaders, cancellation) }
        }
        private fun createWorkers(): ExecutorService = ThreadPoolExecutor(
            MediaProbePolicy.MAX_CONCURRENT, MediaProbePolicy.MAX_CONCURRENT, 0L, TimeUnit.MILLISECONDS,
            ArrayBlockingQueue(MediaProbePolicy.MAX_AUTO_PROBES_PER_PAGE),
            { task -> Thread(task, "browser-media-auto-verify").apply { isDaemon = true } },
            ThreadPoolExecutor.AbortPolicy())
    }
}
