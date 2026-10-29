package dev.omniflow.omniflow

import android.annotation.TargetApi
import android.app.Activity
import android.app.AppComponentFactory
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Intent
import android.os.Bundle
import android.os.IBinder
import android.widget.TextView

/**
 * API 28+ system-component host. Android still instantiates the Activity,
 * MediaSessionService, DownloadService or Receiver normally: this factory
 * only resolves an EXACT predeclared class from the signed, currently active
 * module ZIP. There is no arbitrary class selection from Intent/ZIP metadata.
 *
 * The old BrowserHostActivity is unaffected. API 24-27 still use the generic
 * ModuleHostActivity but cannot host a ZIP Media3 system Service.
 */
@TargetApi(28)
class OmniHostComponentFactory : AppComponentFactory() {
    private fun <T : Any> verified(name: String, type: Class<T>): T? {
        val app = OmniHostApplication.active() ?: return null
        val owner = ModuleHostContractV1.systemOwner(name) ?: return null
        try {
            if (!ModulePreferences.isEnabled(app, owner)) return null
            val implementation = ZipProbeRuntime.loadSystemComponent(app, name)
                .asSubclass(type)
            return implementation.getDeclaredConstructor().newInstance()
        } catch (_: Exception) {
            return null
        } catch (_: LinkageError) {
            return null
        } catch (_: AssertionError) {
            return null
        }
    }

    override fun instantiateActivity(
        cl: ClassLoader, className: String, intent: Intent?
    ): Activity = if (ModuleHostContractV1.systemOwner(className) != null)
        verified(className, Activity::class.java) ?: UnavailableActivity()
    else super.instantiateActivity(cl, className, intent)

    override fun instantiateService(
        cl: ClassLoader, className: String, intent: Intent?
    ): Service = if (ModuleHostContractV1.systemOwner(className) != null)
        verified(className, Service::class.java) ?: UnavailableService()
    else super.instantiateService(cl, className, intent)

    override fun instantiateReceiver(
        cl: ClassLoader, className: String, intent: Intent?
    ): BroadcastReceiver = if (ModuleHostContractV1.systemOwner(className) != null)
        verified(className, BroadcastReceiver::class.java) ?: UnavailableReceiver()
    else super.instantiateReceiver(cl, className, intent)

    /** A stale pending alarm or system restart must not crash Core after disable/removal. */
    class UnavailableReceiver : BroadcastReceiver() {
        override fun onReceive(context: android.content.Context, intent: Intent) = Unit
    }

    class UnavailableService : Service() {
        override fun onBind(intent: Intent?): IBinder? = null
        override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
    }

    class UnavailableActivity : Activity() {
        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            setContentView(TextView(this).apply {
                text = "模块未安装、已停用或验证失败，请返回模块中心检查。"
                textSize = 18f
                setPadding(24, 48, 24, 24)
            })
        }
    }
}
