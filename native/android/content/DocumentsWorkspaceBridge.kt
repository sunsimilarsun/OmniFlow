package dev.omniflow.omniflow.content

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import io.flutter.plugin.common.BinaryMessenger
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/** Explicit Flutter workspace only; independent of Router/Home first frame. */
internal class DocumentsWorkspaceBridge(
    private val context: Context, messenger: BinaryMessenger
) {
    private val channel = MethodChannel(messenger, "dev.omniflow/documents.v1")
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { command ->
        Thread(command, "omniflow-documents-saf").apply { isDaemon = true }
    }
    @Volatile private var closed = false

    init { channel.setMethodCallHandler(::handle) }

    private fun handle(call: MethodCall, result: MethodChannel.Result) {
        if (closed) {
            result.error("BRIDGE_DETACHED", "文件工作区已关闭", null)
            return
        }
        if (call.method == "chooseTree") {
            try {
                context.startActivity(Intent(context, DocumentsPickerActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                result.success(mapOf("state" to "picker_opened"))
            } catch (_: Exception) {
                result.error("PICKER_UNAVAILABLE", "无法打开系统目录选择器", null)
            }
            return
        }
        if (call.method !in setOf("groupPrepareFromNote", "groupPrepareNoteUpdateFromNote", "groupPrepareNoteCandidate", "groupWriteNoteCandidate", "groupReadNoteCandidate", "groupInspectNoteCandidate", "groupExportNoteBackup", "groupRestoreNoteBackup", "groupReadRestoredNoteCandidate", "workspacePrepareNextEpoch", "workspaceListArchive", "workspaceReadHistoricalVersion", "workspaceInspectRecovery", "workspacePreserveEvidence", "workspaceRestoreStable", "workspaceDismissPending", "workspaceGrantStatus", "workspaceListSnapshot", "workspaceStageImmutable", "workspaceCommitObservedHead", "workspaceReadVerified", "workspaceReconcile", "status", "inspectStableExportRecovery", "captureExternalNoteBaseline", "captureExternalNoteSnapshot", "inspectExternalNoteSnapshots", "inspectExternalSnapshotRecovery", "preserveDamagedExternalSnapshot", "preserveVerifiedExternalSnapshotReplica", "reconstructExternalSnapshotCopy", "inspectExternalNoteImport", "openReviewedExternalNoteImport", "composeReviewedExternalManualMerge", "composeReviewedExternalHunkMerge", "inspectProviderCapabilities", "publishNote", "publishCopy", "inspectNote", "stageNoteMigration", "inspectNoteMigration", "scanNoteMigrationCandidates", "inspectNoteOrphan", "preserveNoteOrphan", "recoverStagedNoteMigration", "previewPortableNote", "attestNoteCandidate", "commitNoteCandidate", "inspectCandidateCommit", "createPrimaryNote", "readPrimaryNote", "listPrimaryNotes", "updatePrimaryNote", "listPortableNoteCatalog")) {
            result.notImplemented()
            return
        }
        val args = call.arguments as? Map<*, *> ?: emptyMap<Any, Any>()
        try {
            worker.execute {
                val outcome = try {
                    val workspace = DocumentsWorkspace(context)
                    val output = when (call.method) {
                        "groupPrepareFromNote" -> workspace.groupPrepareFromNote(groupString(args, "nativeId"))
                        "groupPrepareNoteUpdateFromNote" -> workspace.groupPrepareNoteUpdateFromNote(
                            groupString(args, "nativeId"), groupString(args, "parentCommitSha256"))
                        "groupPrepareNoteCandidate" -> workspace.groupPrepareNoteCandidate(
                            groupBytes(args, "markdown"), groupBytes(args, "legacyMetadata"))
                        "groupWriteNoteCandidate" -> workspace.groupWriteNoteCandidate(
                            groupString(args, "manifestJson"), groupBytes(args, "markdown"),
                            groupBytes(args, "legacyMetadata"), args["confirmed"] == true)
                        "groupReadNoteCandidate" -> workspace.groupReadNoteCandidate(
                            groupString(args, "nativeId"), groupString(args, "commitSha256"))
                        "groupInspectNoteCandidate" -> workspace.groupInspectNoteCandidate(
                            groupString(args, "nativeId"), groupString(args, "commitSha256"))
                        "groupExportNoteBackup" -> workspace.groupExportNoteBackup(
                            groupString(args, "nativeId"), groupString(args, "commitSha256"), args["confirmed"] == true)
                        "groupRestoreNoteBackup" -> workspace.groupRestoreNoteBackup(
                            groupBytes(args, "archive"), groupString(args, "expectedArchiveSha256"),
                            when (val session = args["restoreSessionId"]) {
                                null -> null
                                is String -> session
                                else -> throw DocumentsFailure("INVALID_INPUT")
                            }, args["confirmed"] == true)
                        "groupReadRestoredNoteCandidate" -> workspace.groupReadRestoredNoteCandidate(
                            groupString(args, "restoreSessionId"), groupString(args, "nativeId"),
                            groupString(args, "commitSha256"))
                        "workspacePrepareNextEpoch" -> workspace.workspacePrepareNextEpoch(
                            workspaceTarget(args),
                            args["expectedHeadSha256"] as? String
                                ?: throw DocumentsFailure("INVALID_INPUT"),
                            args["confirmed"] == true)
                        "workspaceListArchive" -> workspace.workspaceListArchive(
                            workspaceTarget(args), args["cursor"] as? String,
                            (args["limit"] as? Number)?.toInt() ?: 10)
                        "workspaceReadHistoricalVersion" -> workspace.workspaceReadHistoricalVersion(
                            workspaceTarget(args),
                            (args["epoch"] as? Number)?.toInt()
                                ?: throw DocumentsFailure("INVALID_INPUT"),
                            (args["localGeneration"] as? Number)?.toInt()
                                ?: throw DocumentsFailure("INVALID_INPUT"))
                        "workspaceInspectRecovery" -> workspace.workspaceInspectRecovery(
                            workspaceTarget(args))
                        "workspacePreserveEvidence" -> workspace.workspacePreserveEvidence(
                            workspaceTarget(args),
                            args["kind"] as? String
                                ?: throw DocumentsFailure("INVALID_INPUT"),
                            (args["epoch"] as? Number)?.toInt(),
                            args["sourceName"] as? String,
                            args["expectedObservedSha256"] as? String
                                ?: throw DocumentsFailure("INVALID_INPUT"),
                            args["confirmed"] == true)
                        "workspaceRestoreStable" -> workspace.workspaceRestoreStable(
                            workspaceTarget(args),
                            args["expectedHeadSha256"] as? String
                                ?: throw DocumentsFailure("INVALID_INPUT"),
                            args["confirmed"] == true)
                        "workspaceDismissPending" -> workspace.workspaceDismissPending(
                            workspaceTarget(args),
                            args["kind"] as? String
                                ?: throw DocumentsFailure("INVALID_INPUT"),
                            args["expectedPendingSha256"] as? String
                                ?: throw DocumentsFailure("INVALID_INPUT"),
                            args["confirmed"] == true)
                        "workspaceGrantStatus" -> workspace.workspaceGrantStatus()
                        "workspaceListSnapshot" -> workspace.workspaceListSnapshot(
                            workspaceTarget(args))
                        "workspaceReconcile" -> workspace.workspaceReconcile(
                            workspaceTarget(args))
                        "workspaceReadVerified" -> workspace.workspaceReadVerified(
                            workspaceTarget(args))
                        "workspaceStageImmutable" -> workspace.workspaceStageImmutable(
                            workspaceTarget(args),
                            args["content"] as? ByteArray
                                ?: throw DocumentsFailure("INVALID_INPUT"))
                        "workspaceCommitObservedHead" -> workspace.workspaceCommitObservedHead(
                            workspaceTarget(args),
                            args["contentSha256"] as? String
                                ?: throw DocumentsFailure("INVALID_INPUT"),
                            args["expectedParentSha256"] as? String,
                            args["confirmed"] == true)
                        "status" -> workspace.status()
                        "inspectStableExportRecovery" -> workspace.inspectStableExportRecovery(
                            args["itemId"] as? String ?: throw DocumentsFailure("INVALID_INPUT")
                        )
                        "captureExternalNoteBaseline" -> workspace.captureExternalNoteBaseline(
                            groupString(args, "itemId"),
                            groupString(args, "expectedExportSha256"),
                            args["confirmed"] == true)
                        "inspectExternalNoteSnapshots" -> workspace.inspectExternalNoteSnapshots(
                            groupString(args, "itemId"),
                            when (val cursor = args["cursor"]) {
                                null -> null
                                is String -> cursor
                                else -> throw DocumentsFailure("INVALID_INPUT")
                            },
                            when (val limit = args["limit"]) {
                                null -> ExternalSnapshotHistoryPolicy.MAX_PAGE_SIZE
                                is Int -> limit
                                else -> throw DocumentsFailure("INVALID_INPUT")
                            }
                        )
                        "inspectExternalSnapshotRecovery" -> workspace.inspectExternalSnapshotRecovery(
                            groupString(args, "itemId"), groupString(args, "snapshotName"))
                        "preserveDamagedExternalSnapshot" -> workspace.preserveDamagedExternalSnapshot(
                            groupString(args, "itemId"), groupString(args, "snapshotName"),
                            groupString(args, "expectedObservedSha256"),
                            args["confirmed"] == true)
                        "preserveVerifiedExternalSnapshotReplica" -> workspace.preserveVerifiedExternalSnapshotReplica(
                            groupString(args, "itemId"), groupString(args, "snapshotName"),
                            groupString(args, "expectedSha256"),
                            args["confirmed"] == true)
                        "reconstructExternalSnapshotCopy" -> workspace.reconstructExternalSnapshotCopy(
                            groupString(args, "itemId"), groupString(args, "snapshotName"),
                            groupString(args, "expectedObservedSha256"),
                            args["confirmed"] == true,
                            when (val source = args["sourceKind"]) {
                                null -> "stable"
                                is String -> source
                                else -> throw DocumentsFailure("INVALID_INPUT")
                            })
                        "inspectExternalNoteImport" -> workspace.inspectExternalNoteImport(
                            groupString(args, "itemId"), groupString(args, "snapshotName"),
                            groupString(args, "expectedSnapshotSha256"))
                        "openReviewedExternalNoteImport" -> workspace.openReviewedExternalNoteImport(
                            groupString(args, "itemId"), groupString(args, "snapshotName"),
                            groupString(args, "expectedSnapshotSha256"),
                            groupString(args, "expectedReviewToken"),
                            args["confirmed"] == true)
                        "composeReviewedExternalManualMerge" -> workspace.composeReviewedExternalManualMerge(
                            groupString(args, "itemId"), groupString(args, "snapshotName"),
                            groupString(args, "expectedSnapshotSha256"),
                            groupString(args, "expectedReviewToken"),
                            (args["choices"] as? List<*>)?.map {
                                it as? String ?: throw DocumentsFailure("INVALID_INPUT")
                            } ?: throw DocumentsFailure("INVALID_INPUT"),
                            args["confirmed"] == true)
                        "composeReviewedExternalHunkMerge" -> workspace.composeReviewedExternalHunkMerge(
                            groupString(args, "itemId"), groupString(args, "snapshotName"),
                            groupString(args, "expectedSnapshotSha256"),
                            groupString(args, "expectedReviewToken"),
                            (args["choices"] as? List<*>)?.map {
                                it as? String ?: throw DocumentsFailure("INVALID_INPUT")
                            } ?: throw DocumentsFailure("INVALID_INPUT"),
                            args["confirmed"] == true)
                        "captureExternalNoteSnapshot" -> workspace.captureExternalNoteSnapshot(
                            args["itemId"] as? String ?: throw DocumentsFailure("INVALID_INPUT"),
                            args["expectedObservedSha256"] as? String
                                ?: throw DocumentsFailure("INVALID_INPUT"),
                            args["confirmed"] == true
                        )
                        "inspectProviderCapabilities" -> workspace.inspectProviderCapabilities(
                            args["itemId"] as? String
                        )
                        "publishNote" -> workspace.publishNote(
                            args["itemId"] as? String ?: throw DocumentsFailure("INVALID_INPUT"),
                            (args["revision"] as? Number)?.toLong()
                                ?: throw DocumentsFailure("INVALID_INPUT"),
                            args["format"] as? String ?: throw DocumentsFailure("INVALID_INPUT"),
                            args["body"] as? String ?: throw DocumentsFailure("INVALID_INPUT")
                        )
                        "inspectNoteMigration" -> workspace.inspectNoteMigration(
                            args["itemId"] as? String ?: throw DocumentsFailure("INVALID_INPUT"),
                            (args["currentRevision"] as? Number)?.toLong(),
                            args["currentBodyHash"] as? String
                        )
                        "scanNoteMigrationCandidates" -> workspace.scanNoteMigrationCandidates(
                            args["itemId"] as? String ?: throw DocumentsFailure("INVALID_INPUT")
                        )
                        "inspectNoteOrphan" -> workspace.inspectNoteOrphan(
                            args["itemId"] as? String
                                ?: throw DocumentsFailure("INVALID_INPUT"),
                            args["candidateName"] as? String
                                ?: throw DocumentsFailure("INVALID_INPUT"))
                        "preserveNoteOrphan" -> workspace.preserveNoteOrphan(
                            args["itemId"] as? String
                                ?: throw DocumentsFailure("INVALID_INPUT"),
                            args["candidateName"] as? String
                                ?: throw DocumentsFailure("INVALID_INPUT"),
                            args["expectedObservedSha256"] as? String
                                ?: throw DocumentsFailure("INVALID_INPUT"),
                            args["confirmed"] == true)
                        "previewPortableNote" -> workspace.previewPortableNote(
                            args["itemId"] as? String ?: throw DocumentsFailure("INVALID_INPUT")
                        )
                        "attestNoteCandidate" -> workspace.attestNoteCandidate(
                            args["itemId"] as? String ?: throw DocumentsFailure("INVALID_INPUT"),
                            (args["currentRevision"] as? Number)?.toLong()
                                ?: throw DocumentsFailure("INVALID_INPUT"),
                            args["currentBodyHash"] as? String
                                ?: throw DocumentsFailure("INVALID_INPUT")
                        )
                        "commitNoteCandidate" -> workspace.commitNoteCandidate(
                            args["itemId"] as? String ?: throw DocumentsFailure("INVALID_INPUT"),
                            (args["currentRevision"] as? Number)?.toLong()
                                ?: throw DocumentsFailure("INVALID_INPUT"),
                            args["currentBodyHash"] as? String
                                ?: throw DocumentsFailure("INVALID_INPUT")
                        )
                        "inspectCandidateCommit" -> workspace.inspectCandidateCommit(
                            args["itemId"] as? String ?: throw DocumentsFailure("INVALID_INPUT")
                        )
                        "createPrimaryNote" -> workspace.createPrimaryNote(
                            args["itemId"] as? String ?: throw DocumentsFailure("INVALID_INPUT"),
                            (args["createdAt"] as? Number)?.toLong()
                                ?: throw DocumentsFailure("INVALID_INPUT"),
                            args["title"] as? String ?: throw DocumentsFailure("INVALID_INPUT"),
                            args["body"] as? String ?: throw DocumentsFailure("INVALID_INPUT"),
                            (args["tags"] as? List<*>)?.map {
                                it as? String ?: throw DocumentsFailure("INVALID_TAGS")
                            } ?: throw DocumentsFailure("INVALID_TAGS")
                        )
                        "readPrimaryNote" -> workspace.readPrimaryNote(
                            args["itemId"] as? String ?: throw DocumentsFailure("INVALID_INPUT")
                        )
                        "listPrimaryNotes" -> workspace.listPrimaryNotes(
                            when (val cursor = args["cursor"]) {
                                null -> null
                                is String -> cursor
                                else -> throw DocumentsFailure("INVALID_INPUT")
                            },
                            when (val limit = args["limit"]) {
                                null -> 10
                                is Int -> limit
                                else -> throw DocumentsFailure("INVALID_INPUT")
                            }
                        )
                        "updatePrimaryNote" -> workspace.updatePrimaryNote(
                            args["itemId"] as? String ?: throw DocumentsFailure("INVALID_INPUT"),
                            (args["expectedRevision"] as? Number)?.toLong()
                                ?: throw DocumentsFailure("INVALID_INPUT"),
                            args["expectedCommitSha256"] as? String
                                ?: throw DocumentsFailure("INVALID_INPUT"),
                            (args["updatedAt"] as? Number)?.toLong()
                                ?: throw DocumentsFailure("INVALID_INPUT"),
                            args["title"] as? String ?: throw DocumentsFailure("INVALID_INPUT"),
                            args["body"] as? String ?: throw DocumentsFailure("INVALID_INPUT"),
                            (args["tags"] as? List<*>)?.map {
                                it as? String ?: throw DocumentsFailure("INVALID_TAGS")
                            } ?: throw DocumentsFailure("INVALID_TAGS"),
                            when (val archived = args["archived"]) {
                                null -> null
                                is Boolean -> archived
                                else -> throw DocumentsFailure("INVALID_INPUT")
                            }
                        )
                        "listPortableNoteCatalog" -> workspace.listPortableNoteCatalog(
                            when (val cursor = args["cursor"]) {
                                null -> null
                                is String -> cursor
                                else -> throw DocumentsFailure("INVALID_INPUT")
                            },
                            when (val limit = args["limit"]) {
                                null -> 10
                                is Int -> limit
                                else -> throw DocumentsFailure("INVALID_INPUT")
                            }
                        )
                        "recoverStagedNoteMigration" -> workspace.recoverStagedNoteMigration(
                            args["itemId"] as? String ?: throw DocumentsFailure("INVALID_INPUT"),
                            (args["currentRevision"] as? Number)?.toLong()
                                ?: throw DocumentsFailure("INVALID_INPUT"),
                            args["currentBodyHash"] as? String
                                ?: throw DocumentsFailure("INVALID_INPUT")
                        )
                        "stageNoteMigration" -> workspace.stageNoteMigration(
                            args["itemId"] as? String ?: throw DocumentsFailure("INVALID_INPUT"),
                            (args["revision"] as? Number)?.toLong()
                                ?: throw DocumentsFailure("INVALID_INPUT"),
                            args["title"] as? String ?: throw DocumentsFailure("INVALID_INPUT"),
                            args["body"] as? String ?: throw DocumentsFailure("INVALID_INPUT"),
                            args["expectedBodyHash"] as? String,
                            (args["metadata"] as? Map<*, *>)?.let { input ->
                                input.entries.associate { (key, value) ->
                                    val name = key as? String
                                        ?: throw DocumentsFailure("INVALID_METADATA")
                                    name to value
                                }
                            }
                        )
                        "publishCopy" -> workspace.publishCopy(
                            args["itemId"] as? String ?: throw DocumentsFailure("INVALID_INPUT"),
                            args["format"] as? String ?: throw DocumentsFailure("INVALID_INPUT"),
                            args["body"] as? String ?: throw DocumentsFailure("INVALID_INPUT")
                        )
                        else -> workspace.inspectNote(
                            args["itemId"] as? String ?: throw DocumentsFailure("INVALID_INPUT"))
                    }
                    Pair(
                        if (call.method.startsWith("workspace"))
                            WorkspaceStorageContractV1.envelope(output)
                        else output,
                        null
                    )
                } catch (e: DocumentsFailure) {
                    Pair(null, e.code)
                } catch (e: ContentRejected) {
                    Pair(null, e.code)
                } catch (_: SecurityException) {
                    Pair(null, "PERMISSION_REVOKED")
                } catch (_: Exception) {
                    Pair(null, "PROVIDER_UNAVAILABLE")
                }
                main.post {
                    if (!closed) {
                        if (outcome.second == null) result.success(outcome.first)
                        else result.error(
                            outcome.second!!, "文件操作失败",
                            if (call.method.startsWith("workspace"))
                                WorkspaceStorageContractV1.errorDetail(outcome.second!!)
                            else null
                        )
                    }
                }
            }
        } catch (_: RejectedExecutionException) {
            result.error("BRIDGE_DETACHED", "文件工作区已关闭", null)
        }
    }
    /** Validate opaque domain identity before entering any SAF operation. */
    private fun groupString(args: Map<*, *>, key: String): String =
        args[key] as? String ?: throw DocumentsFailure("INVALID_INPUT")
    private fun groupBytes(args: Map<*, *>, key: String): ByteArray =
        args[key] as? ByteArray ?: throw DocumentsFailure("INVALID_INPUT")

    private fun workspaceTarget(args: Map<*, *>): WorkspaceFileLedger.Target {
        val target = WorkspaceFileLedger.Target(
            args["module"] as? String ?: throw DocumentsFailure("INVALID_INPUT"),
            args["nativeId"] as? String ?: throw DocumentsFailure("INVALID_INPUT"),
            args["logicalPath"] as? String ?: throw DocumentsFailure("INVALID_INPUT"),
            (args["sourceRevision"] as? Number)?.toLong()
                ?: throw DocumentsFailure("INVALID_INPUT"),
            args["sourceHash"] as? String ?: throw DocumentsFailure("INVALID_INPUT"),
            args["formatVersion"] as? String ?: throw DocumentsFailure("INVALID_INPUT")
        )
        try { return target.validate() }
        catch (_: IllegalArgumentException) { throw DocumentsFailure("INVALID_TARGET") }
    }

    fun close() {
        closed = true
        channel.setMethodCallHandler(null)
        worker.shutdown()
    }
}
