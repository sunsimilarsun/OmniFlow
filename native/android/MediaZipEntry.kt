package dev.omniflow.omniflow

import android.Manifest
import android.annotation.TargetApi
import android.app.Activity
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import io.flutter.plugin.common.BinaryMessenger

/**
 * Media-owned implementation of the stable Core 13 ZIP ABI.
 *
 * Readiness is deliberately checked before registration, while the seven
 * predeclared Android components are still disabled. A signed DEX alone does
 * not supply Android AAR resources: if the Core APK lacks PlayerView/Media3
 * resource IDs, the installer must keep rejecting this module.
 */
class MediaZipEntry : ZipMediaEntrypoint, ZipModuleProviderEntrypointV1 {
    override val moduleId: String = "media"

    override fun hostReady(context: Context): Boolean =
        MediaZipHostReadiness.check(context, javaClass.classLoader)

    override fun selfTest(): String = ZipMediaEntrypoint.SELF_TEST_REPLY

    override fun createCapabilityPort(): MediaCapabilityPort = MediaCapabilityPortAdapter()

    override fun createMediaCapabilityPort(): MediaCapabilityPort = createCapabilityPort()

    override fun createWorkspaceBridge(activity: Activity, messenger: BinaryMessenger): WorkspaceFeatureBridge =
        MediaWorkspaceBridge(activity, messenger, false)

    override fun createPlayerActivity(): Activity = MediaPlayerActivity()

    override fun createDownloadsActivity(): Activity = MediaDownloadsActivity()

    override fun createShareActivity(): Activity = MediaShareActivity()

    override fun createPlaybackService(): Service = MediaPlaybackService()

    override fun createDownloadService(): Service = MediaDownloadService()
}

/**
 * Necessary (not sufficient) pre-install proof for the existing Core 13 host.
 * It never starts a Service, touches the DownloadIndex, or loads a ZIP itself:
 * ZipProbeRuntime has already verified the signed archive and owns the loader.
 *
 * Class identity, exported flags, foreground types and Android resources all
 * matter. Missing any one of them fails closed; API 24-27 are unsupported.
 */
internal object MediaZipHostReadiness {
    private const val PREFIX = "dev.omniflow.omniflow."
    private const val SCHEDULER = "androidx.media3.exoplayer.scheduler.PlatformScheduler\$PlatformSchedulerService"
    private val componentNames = setOf(
        PREFIX + "MediaPlayerActivity",
        PREFIX + "MediaDownloadsActivity",
        PREFIX + "MediaShareActivity",
        PREFIX + "MediaPlaybackService",
        PREFIX + "MediaDownloadService",
        PREFIX + "PlayerPipActionReceiver",
        SCHEDULER,
    )
    private val privateRuntime = listOf(
        "androidx.media3.exoplayer.ExoPlayer",
        "androidx.media3.exoplayer.offline.DownloadService",
        "androidx.media3.session.MediaSessionService",
        "androidx.media3.ui.PlayerView",
        "com.google.common.util.concurrent.ListenableFuture",
    )

    @TargetApi(28)
    @Suppress("DEPRECATION")
    fun check(context: Context, moduleLoader: ClassLoader?): Boolean {
        if (Build.VERSION.SDK_INT < 28 || moduleLoader == null) return false
        // The system creates these classes via AppComponentFactory, not via
        // ModuleHostActivity or an untrusted Intent-provided entry name.
        return try {
            if (context.applicationInfo.appComponentFactory !=
                OmniHostComponentFactory::class.java.name) return false
            if (!ModuleBuildProfile.isCoreOnlyHost(context)) return false
            if (ModuleHostContractV1.systemComponentNames("media") != componentNames) return false
            val packageManager = context.packageManager
            // Permissions belong to the preinstalled Core APK, not to a ZIP.
            // On Android 13+, a denied notification runtime grant is handled
            // per download request, but the permission must be declared here.
            val permissions = packageManager.getPackageInfo(
                context.packageName, PackageManager.GET_PERMISSIONS
            ).requestedPermissions?.toSet() ?: return false
            if (!permissions.containsAll(setOf(
                    Manifest.permission.INTERNET,
                    Manifest.permission.ACCESS_NETWORK_STATE,
                    Manifest.permission.FOREGROUND_SERVICE,
                    Manifest.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK,
                    Manifest.permission.FOREGROUND_SERVICE_DATA_SYNC,
                    Manifest.permission.WAKE_LOCK,
                    Manifest.permission.POST_NOTIFICATIONS,
                ))) return false
            for (name in componentNames) {
                val kind = ModuleHostContractV1.systemComponentKind(name) ?: return false
                val type = moduleLoader.loadClass(name)
                if (type.classLoader !== moduleLoader) return false
                val declared = ComponentName(context.packageName, name)
                when (kind) {
                    ModuleHostContractV1.ComponentKind.ACTIVITY -> {
                        if (!Activity::class.java.isAssignableFrom(type)) return false
                        val info = packageManager.getActivityInfo(declared,
                            PackageManager.MATCH_DISABLED_COMPONENTS)
                        if (info.exported != (name == PREFIX + "MediaShareActivity")) return false
                    }
                    ModuleHostContractV1.ComponentKind.SERVICE -> {
                        if (!Service::class.java.isAssignableFrom(type)) return false
                        val info = packageManager.getServiceInfo(declared,
                            PackageManager.MATCH_DISABLED_COMPONENTS)
                        if (name == SCHEDULER) {
                            if (!info.exported ||
                                info.permission != "android.permission.BIND_JOB_SERVICE") return false
                        } else {
                            if (info.exported) return false
                            if (Build.VERSION.SDK_INT >= 29) {
                                val required = if (name == PREFIX + "MediaPlaybackService")
                                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                                else ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                                if ((info.foregroundServiceType and required) != required) return false
                            }
                        }
                    }
                    ModuleHostContractV1.ComponentKind.RECEIVER -> {
                        if (!BroadcastReceiver::class.java.isAssignableFrom(type)) return false
                        if (packageManager.getReceiverInfo(declared,
                                PackageManager.MATCH_DISABLED_COMPONENTS).exported) return false
                    }
                }
            }
            for (name in privateRuntime) {
                // An accidentally parent-loaded Media3/Guava copy is not an
                // isolated ZIP dependency and may have a different ABI.
                if (moduleLoader.loadClass(name).classLoader !== moduleLoader) return false
            }
            resourcesReady(context, moduleLoader)
        } catch (_: Exception) {
            false
        } catch (_: LinkageError) {
            false
        } catch (_: AssertionError) {
            false
        }
    }

    private fun resourcesReady(context: Context, moduleLoader: ClassLoader): Boolean {
        // The package builder derives every Media3 R field/styleable from the
        // actual signed Core APK. Verify that complete mapping at registration,
        // not just the three representative resources checked below.
        val contract = moduleLoader.loadClass("dev.omniflow.omniflow.MediaResourceContract")
        if (contract.classLoader !== moduleLoader ||
            contract.getMethod("verify", Context::class.java, ClassLoader::class.java)
                .invoke(null, context, moduleLoader) != true) return false
        // PlayerView inflates Android layouts and MediaSessionService builds a
        // notification. Class files in a DEX do not make these APK resources
        // available. Compare both the generated R field and the actual host
        // Resources table; getIdentifier alone could accept a mismatched ID.
        val required = listOf(
            Triple("androidx.media3.ui.R\$layout", "exo_player_view", "layout"),
            Triple("androidx.media3.ui.R\$layout", "exo_player_control_view", "layout"),
            Triple("androidx.media3.session.R\$drawable", "media3_notification_small_icon", "drawable"),
        )
        for ((owner, name, kind) in required) {
            val r = moduleLoader.loadClass(owner)
            if (r.classLoader !== moduleLoader) return false
            val compiledId = r.getField(name).getInt(null)
            val hostId = context.resources.getIdentifier(name, kind, context.packageName)
            if (compiledId == 0 || hostId == 0 || compiledId != hostId) return false
            if (context.resources.getResourceTypeName(hostId) != kind ||
                context.resources.getResourceEntryName(hostId) != name) return false
        }
        return true
    }
}
