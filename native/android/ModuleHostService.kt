package dev.omniflow.omniflow

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.FutureTask
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Core-owned host for bounded, non-foreground optional module jobs.
 *
 * Each job is best effort and must persist its own intent/checkpoint. This is
 * NOT a replacement for MediaSessionService, DownloadService, alarms or the
 * Android foreground-service contract.
 */
class ModuleHostService : Service() {
    companion object {
        const val EXTRA_MODULE_ID = ModuleHostActivity.EXTRA_MODULE_ID
        const val EXTRA_ACTION = "omniflow.host.jobAction"
        const val EXTRA_TOKEN = "omniflow.host.jobToken"

        fun intentFor(context: Context, id: String, action: String,
                      token: String): Intent {
            require(ModuleHostContractV1.acceptsJob(id, action)) { "UNSUPPORTED_MODULE_JOB" }
            require(ModuleHostContractV1.acceptsOpaqueToken(token)) { "INVALID_JOB_TOKEN" }
            return Intent(context, ModuleHostService::class.java)
                .putExtra(EXTRA_MODULE_ID, id)
                .putExtra(EXTRA_ACTION, action)
                .putExtra(EXTRA_TOKEN, token)
        }
    }

    private data class JobKey(val moduleId: String, val action: String, val token: String)
    private val worker = ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
        ArrayBlockingQueue<Runnable>(8), { job ->
            Thread(job, "omniflow-module-job").apply { isDaemon = true }
        }, ThreadPoolExecutor.AbortPolicy())
    private val lock = Any()
    private val pending = linkedMapOf<JobKey, FutureTask<Unit>>()
    private var latestStartId = 0
    @Volatile private var closed = false
    private val preferenceObserver: (String) -> Unit = { id -> cancelModule(id) }

    override fun onCreate() {
        super.onCreate()
        ModulePreferences.observe(preferenceObserver)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        synchronized(lock) { latestStartId = startId }
        val id = intent?.getStringExtra(EXTRA_MODULE_ID)
        val action = intent?.getStringExtra(EXTRA_ACTION)
        val token = intent?.getStringExtra(EXTRA_TOKEN)
        if (!ModuleHostContractV1.acceptsJob(id, action) ||
            !ModuleHostContractV1.acceptsOpaqueToken(token) ||
            !ModuleBuildProfile.isCoreOnlyHost(this) ||
            !ModulePreferences.isEnabled(this, id!!)) {
            stopIfIdle()
            return START_NOT_STICKY
        }
        val key = JobKey(id, action!!, token!!)
        val app = applicationContext
        val registration = ZipProbeRuntime.registrationIdentity(app, id)
        synchronized(lock) {
            if (closed || key in pending) return START_NOT_STICKY
            lateinit var task: FutureTask<Unit>
            task = FutureTask {
                try {
                    if (closed || Thread.currentThread().isInterrupted ||
                        !ModulePreferences.isEnabled(app, id) ||
                        registration != ZipProbeRuntime.registrationIdentity(app, id)) return@FutureTask Unit
                    val provider = ZipProbeRuntime.loadHostedModule(app, id)
                    if (!closed && !Thread.currentThread().isInterrupted &&
                        ModulePreferences.isEnabled(app, id)) {
                        provider.createJob(action)?.let { job ->
                            if (!closed && !Thread.currentThread().isInterrupted &&
                                ModulePreferences.isEnabled(app, id) &&
                                registration == ZipProbeRuntime.registrationIdentity(app, id)) job.run(app, token)
                        }
                    }
                } catch (_: Exception) {
                    // Do not auto-replay a mutation with unknown side effects.
                    // The module owns durable progress and explicit retry UX.
                } catch (_: LinkageError) {
                    // A removed or incompatible ZIP cannot run an old job.
                } catch (_: AssertionError) {
                    // Signed module failure is terminal; never silently retry it.
                } finally {
                    synchronized(lock) { if (pending[key] === task) pending.remove(key) }
                    stopIfIdle()
                }
                Unit
            }
            pending[key] = task
            try { worker.execute(task) }
            catch (_: RuntimeException) { pending.remove(key); task.cancel(false) }
        }
        stopIfIdle()
        return START_NOT_STICKY
    }

    private fun cancelModule(id: String) {
        synchronized(lock) {
            val cancelled = pending.filterKeys { it.moduleId == id }
            for ((key, task) in cancelled) {
                pending.remove(key)
                worker.remove(task)
                // Cooperative interruption cannot undo work already committed by a module.
                task.cancel(true)
            }
        }
        stopIfIdle()
    }

    private fun stopIfIdle() {
        synchronized(lock) {
            if (!closed && pending.isEmpty()) stopSelfResult(latestStartId)
        }
    }

    override fun onDestroy() {
        closed = true
        ModulePreferences.removeObserver(preferenceObserver)
        synchronized(lock) {
            pending.values.forEach { it.cancel(true) }
            pending.clear()
        }
        worker.shutdownNow()
        super.onDestroy()
    }
}
