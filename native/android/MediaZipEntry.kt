package dev.omniflow.omniflow

import android.app.Activity
import android.app.Service

/**
 * Media-owned implementation of the Core ZIP ABI candidate.
 *
 * Deliberately not registered in ZipProbePolicy yet: Media3 playback/download
 * services and PlayerView resources cannot be made installable by merely
 * renaming the AAR as a ZIP. The install switch remains fail-closed until the
 * fixed-host and resource gates have been implemented and device-tested.
 */
class MediaZipEntry : ZipMediaEntrypoint {
    override val moduleId: String = "media"
    override fun selfTest(): String = ZipMediaEntrypoint.SELF_TEST_REPLY

    override fun createCapabilityPort(): MediaCapabilityPort = MediaCapabilityPortAdapter()

    override fun createPlayerActivity(): Activity = MediaPlayerActivity()

    override fun createDownloadsActivity(): Activity = MediaDownloadsActivity()

    override fun createShareActivity(): Activity = MediaShareActivity()

    override fun createPlaybackService(): Service = MediaPlaybackService()

    override fun createDownloadService(): Service = MediaDownloadService()
}
