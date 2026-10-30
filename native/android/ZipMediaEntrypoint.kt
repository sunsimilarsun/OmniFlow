package dev.omniflow.omniflow

import android.app.Activity
import android.app.Service

/**
 * Core-owned ABI candidate for Media ZIP. The classes behind this interface
 * remain Media-owned; Core does not import Media3 or instantiate them directly.
 *
 * Merely compiling this interface does NOT enable Media ZIP installation.
 * The signed runtime, fixed manifest hosts, dependency resources, and service
 * lifecycle must all be verified before the module can be registered as usable.
 */
interface ZipMediaEntrypoint : ZipSystemHostedModuleEntrypointV1 {
    /** Existing M1 capability adapter; it owns its durable mutation receipts. */
    fun createCapabilityPort(): MediaCapabilityPort

    /** Media-owned Activity objects; creation is for an already verified host. */
    fun createPlayerActivity(): Activity
    fun createDownloadsActivity(): Activity
    fun createShareActivity(): Activity

    /** Media3 service objects; require a predeclared, verified Android host. */
    fun createPlaybackService(): Service
    fun createDownloadService(): Service

    companion object {
        const val INTERFACE_VERSION = 1
        const val SELF_TEST_REPLY = "OMNIFLOW_MEDIA_ABI_V1"
    }
}
