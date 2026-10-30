package dev.omniflow.omniflow

import android.app.Activity
import android.app.Service
import android.content.Context
import io.flutter.plugin.common.BinaryMessenger

/**
 * Media-owned implementation of the Core ZIP ABI candidate.
 *
 * Deliberately not registered in ZipProbePolicy yet: Media3 playback/download
 * services and PlayerView resources cannot be made installable by merely
 * renaming the AAR as a ZIP. The install switch remains fail-closed until the
 * fixed-host and resource gates have been implemented and device-tested.
 */
class MediaZipEntry : ZipMediaEntrypoint, ZipModuleProviderEntrypointV1 {
    override val moduleId: String = "media"

    // Fail closed until Media3 session, download service, resources and full
    // signed ZIP dependencies are proven in the independent Media build.
    // Only Media must be updated when this readiness check becomes real.
    override fun hostReady(context: Context): Boolean = false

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
