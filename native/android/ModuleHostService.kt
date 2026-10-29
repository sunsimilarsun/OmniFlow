package dev.omniflow.omniflow

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import java.util.concurrent.Executors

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

    private val worker = Executors.newSingleThreadExecutor { job ->
        Thread(job, "omniflow-module-job").apply { isDaemon = true }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val id = intent?.getStringExtra(EXTRA_MODULE_ID)
        val action = intent?.getStringExtra(EXTRA_ACTION)
        val token = intent?.getStringExtra(EXTRA_TOKEN)
        if (!ModuleHostContractV1.acceptsJob(id, action) ||
            !ModuleHostContractV1.acceptsOpaqueToken(token) ||
            !ModuleBuildProfile.isCoreOnlyHost(this) ||
            !ModulePreferences.isEnabled(this, id!!)) {
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        val app = applicationContext
        try {
            worker.execute {
                try {
                    val provider = ZipProbeRuntime.loadHostedModule(app, id)
                    if (ModulePreferences.isEnabled(app, id)) {
                        provider.createJob(action!!)?.run(app, token!!)
                    }
                } catch (_: Exception) {
                    // Do not auto-replay a mutation with unknown side effects.
                    // The module owns durable progress and explicit retry UX.
                } catch (_: LinkageError) {
                    // A removed or incompatible ZIP cannot run an old job.
                } finally {
                    stopSelfResult(startId)
                }
            }
        } catch (_: RuntimeException) {
            stopSelfResult(startId)
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        worker.shutdownNow()
        super.onDestroy()
    }
}
