package dev.omniflow.omniflow

import android.annotation.TargetApi
import android.app.Activity
import android.app.AppComponentFactory
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Intent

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
    private fun <T : Any> verified(name: String, type: Class<T>): T {
        val app = OmniHostApplication.active()
            ?: throw ClassNotFoundException("MODULE_HOST_UNINITIALIZED")
        val owner = ModuleHostContractV1.systemOwner(name)
            ?: throw ClassNotFoundException("UNTRUSTED_COMPONENT")
        if (!ModulePreferences.isEnabled(app, owner))
            throw ClassNotFoundException("MODULE_NOT_INSTALLED")
        try {
            val implementation = ZipProbeRuntime.loadSystemComponent(app, name)
                .asSubclass(type)
            return implementation.getDeclaredConstructor().newInstance()
        } catch (_: Exception) {
            throw ClassNotFoundException("MODULE_COMPONENT_UNAVAILABLE")
        } catch (_: LinkageError) {
            throw ClassNotFoundException("MODULE_COMPONENT_INCOMPATIBLE")
        }
    }

    override fun instantiateActivity(
        cl: ClassLoader, className: String, intent: Intent?
    ): Activity = if (ModuleHostContractV1.systemOwner(className) != null)
        verified(className, Activity::class.java)
    else super.instantiateActivity(cl, className, intent)

    override fun instantiateService(
        cl: ClassLoader, className: String, intent: Intent?
    ): Service = if (ModuleHostContractV1.systemOwner(className) != null)
        verified(className, Service::class.java)
    else super.instantiateService(cl, className, intent)

    override fun instantiateReceiver(
        cl: ClassLoader, className: String, intent: Intent?
    ): BroadcastReceiver = if (ModuleHostContractV1.systemOwner(className) != null)
        verified(className, BroadcastReceiver::class.java)
    else super.instantiateReceiver(cl, className, intent)
}
