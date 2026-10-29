package dev.omniflow.modules

import android.app.Activity
import android.content.Context
import androidx.annotation.Keep
import dev.omniflow.omniflow.HostedModuleJob
import dev.omniflow.omniflow.HostedModuleScreen
import dev.omniflow.omniflow.ModuleHostActivity
import dev.omniflow.omniflow.RouterNoteCapturePort
import dev.omniflow.omniflow.WorkspaceFeatureBridge
import dev.omniflow.omniflow.ZipHostedModuleEntrypointV1
import dev.omniflow.omniflow.ZipModuleProviderEntrypointV1
import dev.omniflow.omniflow.content.DocumentsFailure
import dev.omniflow.omniflow.content.DocumentsWorkspace
import dev.omniflow.omniflow.content.DocumentsWorkspaceBridge
import dev.omniflow.omniflow.content.RouterNoteCaptureAdapter
import io.flutter.plugin.common.BinaryMessenger

/**
 * Core 13 fixed generic entry: only this class is instantiated from the signed ZIP.
 * All business storage remains in the existing Notes-owned DocumentsWorkspace.
 * No new Manifest Activity, Flutter AOT payload or Room repository is required.
 */
@Keep
class HostedModuleEntry : ZipHostedModuleEntrypointV1, ZipModuleProviderEntrypointV1 {
    override val moduleId: String = "notes"

    override fun selfTest(): String = "OMNIFLOW_HOSTED_V1:notes"

    override fun createScreen(host: ModuleHostActivity, route: String): HostedModuleScreen {
        require(route in setOf("library", "editor", "reader", "content")) {
            "NOTES_ROUTE_UNSUPPORTED"
        }
        return NotesHostedScreen(host, route)
    }

    override fun createJob(action: String): HostedModuleJob? =
        if (action == "index") NotesIndexJob() else null

    override fun createNoteCapturePort(): RouterNoteCapturePort = RouterNoteCaptureAdapter()

    override fun createWorkspaceBridge(
        activity: Activity,
        messenger: BinaryMessenger
    ): WorkspaceFeatureBridge = DocumentsWorkspaceBridge(activity, messenger, false)
}

/**
 * One invocation scans at most ten file-authoritative catalog entries.
 * A durable cursor lets the same opaque token resume after process death.
 * This is a verified catalog checkpoint, NOT a second source of note contents.
 * No automatic background traversal and no false "index complete" on failure.
 */
internal class NotesIndexJob : HostedModuleJob {
    override fun run(context: Context, opaqueToken: String) {
        require(Regex("[A-Za-z0-9_-]{1,96}").matches(opaqueToken)) {
            "NOTES_INDEX_INVALID_TOKEN"
        }
        val prefs = context.applicationContext.getSharedPreferences(
            "omniflow_notes_zip_index_v1", Context.MODE_PRIVATE
        )
        val sameToken = prefs.getString("token", null) == opaqueToken
        if (sameToken && prefs.getBoolean("complete", false)) return
        if (Thread.currentThread().isInterrupted) return
        val cursor = if (sameToken) prefs.getString("cursor", null) else null
        val priorDigest = if (sameToken) prefs.getString("snapshotDigest", null) else null
        val previousScanned = if (sameToken) prefs.getInt("scanned", 0) else 0
        try {
            val page = DocumentsWorkspace(context.applicationContext)
                .listPrimaryNotes(cursor, 10)
            if (page["state"] != "file_primary_catalog" ||
                page["authority"] != "file") {
                throw DocumentsFailure("NOTES_INDEX_INVALID_PAGE")
            }
            val digest = page["snapshotDigest"] as? String
                ?: throw DocumentsFailure("NOTES_INDEX_INVALID_PAGE")
            if (priorDigest != null && digest != priorDigest) {
                throw DocumentsFailure("CATALOG_CHANGED")
            }
            val items = page["items"] as? List<*>
                ?: throw DocumentsFailure("NOTES_INDEX_INVALID_PAGE")
            if (items.size > 10) throw DocumentsFailure("NOTES_INDEX_INVALID_PAGE")
            val next = page["nextCursor"] as? String
            if (Thread.currentThread().isInterrupted) return
            val committed = prefs.edit()
                .putString("token", opaqueToken)
                .putString("snapshotDigest", digest)
                .putString("cursor", next)
                .putInt("scanned", previousScanned + items.size)
                .putBoolean("complete", next == null)
                .remove("lastError")
                .commit()
            if (!committed) throw DocumentsFailure("STATE_NOT_SAVED")
        } catch (failure: DocumentsFailure) {
            prefs.edit().putString("token", opaqueToken)
                .putString("lastError", failure.code).commit()
            throw failure
        }
    }
}
