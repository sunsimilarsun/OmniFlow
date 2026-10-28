package dev.omniflow.omniflow.content

import androidx.annotation.Keep
import dev.omniflow.omniflow.WorkspaceFeatureBridge
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import io.flutter.plugin.common.BinaryMessenger
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/**
 * Sole channel for NEW file-primary Notes and S00 SAF operations.
 * Created by MainActivity only when an explicit Flutter workspace is opened.
 * An ordinary settings / AI / Todo launch does not instantiate DocumentsWorkspace,
 * launch an IO worker, inspect SAF, or open the retired B05 Room database.
 */
@Keep
internal class DocumentsWorkspaceBridge(
    private val context: Context,
    messenger: BinaryMessenger,
    private val autoRegister: Boolean = true
) : WorkspaceFeatureBridge {
    private val channel = MethodChannel(messenger, "dev.omniflow/documents.v1")
    private val main = Handler(Looper.getMainLooper())
    private var worker: ExecutorService? = null
    @Volatile private var closed = false

    private val available = setOf(
        "chooseTree",
        "workspacePrepareNextEpoch", "workspaceListArchive", "workspaceReadHistoricalVersion",
        "workspaceInspectRecovery", "workspacePreserveEvidence", "workspaceRestoreStable",
        "workspaceDismissPending", "workspaceGrantStatus", "workspaceListSnapshot",
        "workspaceStageImmutable", "workspaceCommitObservedHead", "workspaceReadVerified",
        "workspaceReconcile", "status", "inspectProviderCapabilities",
        "createPrimaryNote", "readPrimaryNote", "listPrimaryNotes", "searchPrimaryNotes",
        "updatePrimaryNote", "exportFreshNotesBackup", "listFreshNotesBackups",
        "restoreFreshNotesBackup", "openExternalPrimaryNote",
        "inspectExternalPrimaryNote", "importExternalPrimaryNote"
    )

    init { if (autoRegister) channel.setMethodCallHandler(::handle) }

    override fun dispatch(call: MethodCall, result: MethodChannel.Result) = handle(call, result)

    @Synchronized
    private fun ioWorker(): ExecutorService {
        if (closed) throw RejectedExecutionException("BRIDGE_DETACHED")
        return worker ?: Executors.newSingleThreadExecutor { command ->
            Thread(command, "omniflow-documents-saf").apply { isDaemon = true }
        }.also { worker = it }
    }

    private fun handle(call: MethodCall, result: MethodChannel.Result) {
        if (closed) {
            result.error("BRIDGE_DETACHED", "文件工作区已关闭", null)
            return
        }
        if (call.method !in available) {
            // No migration/candidate/legacy restore method can enter the SAF worker.
            result.error("FEATURE_REMOVED", "该历史文件业务接口已移除", null)
            return
        }
        if (call.method == "chooseTree") {
            try {
                context.startActivity(Intent(context, DocumentsPickerActivity::class.java)
                    .putExtra(DocumentsPickerActivity.EXTRA_FRESH_WORKSPACE_SWITCH,
                        (call.arguments as? Map<*, *>)?.get("freshSwitch") == true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                result.success(mapOf("state" to "picker_opened"))
            } catch (_: Exception) {
                result.error("PICKER_UNAVAILABLE", "无法打开系统目录选择器", null)
            }
            return
        }
        val args = call.arguments as? Map<*, *> ?: emptyMap<Any, Any>()
        try {
            ioWorker().execute {
                val outcome = try {
                    val workspace = DocumentsWorkspace(context)
                    val output = when (call.method) {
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
                        "exportFreshNotesBackup" -> workspace.exportFreshNotesBackup(
                            args["confirmed"] == true)
                        "listFreshNotesBackups" -> workspace.listFreshNotesBackups()
                        "restoreFreshNotesBackup" -> workspace.restoreFreshNotesBackup(
                            args["backupName"] as? String
                                ?: throw DocumentsFailure("INVALID_INPUT"),
                            args["archiveSha256"] as? String
                                ?: throw DocumentsFailure("INVALID_INPUT"),
                            args["confirmed"] == true)
                        "openExternalPrimaryNote" -> workspace.openExternalPrimaryNote(
                            args["itemId"] as? String ?: throw DocumentsFailure("INVALID_INPUT"))
                        "inspectExternalPrimaryNote" -> workspace.inspectExternalPrimaryNote(
                            args["itemId"] as? String ?: throw DocumentsFailure("INVALID_INPUT"))
                        "importExternalPrimaryNote" -> workspace.importExternalPrimaryNote(
                            args["itemId"] as? String ?: throw DocumentsFailure("INVALID_INPUT"),
                            (args["expectedRevision"] as? Number)?.toLong()
                                ?: throw DocumentsFailure("INVALID_INPUT"),
                            args["expectedCommitSha256"] as? String
                                ?: throw DocumentsFailure("INVALID_INPUT"),
                            args["expectedExternalSha256"] as? String
                                ?: throw DocumentsFailure("INVALID_INPUT"),
                            (args["updatedAt"] as? Number)?.toLong()
                                ?: throw DocumentsFailure("INVALID_INPUT"),
                            args["confirmed"] == true)
                        "status" -> workspace.status()
                        "inspectProviderCapabilities" -> workspace.inspectProviderCapabilities(
                            args["itemId"] as? String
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
                        "searchPrimaryNotes" -> workspace.searchPrimaryNotes(
                            groupString(args, "query"),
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
                        else -> throw DocumentsFailure("FEATURE_REMOVED")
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
                        if (outcome.second == null &&
                            call.method == "openExternalPrimaryNote") {
                            try {
                                val data = outcome.first as? Map<*, *>
                                    ?: throw DocumentsFailure("PRIMARY_EXTERNAL_BAD_RECEIPT")
                                val target = Uri.parse(data["contentUri"] as? String
                                    ?: throw DocumentsFailure("PRIMARY_EXTERNAL_BAD_RECEIPT"))
                                if (target.scheme != "content")
                                    throw DocumentsFailure("PRIMARY_EXTERNAL_BAD_RECEIPT")
                                val edit = Intent(Intent.ACTION_EDIT).apply {
                                    setDataAndType(target, "text/markdown")
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or
                                        Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                                    clipData = ClipData.newRawUri("Markdown", target)
                                }
                                val chooser = Intent.createChooser(edit, "使用外部 Markdown 编辑器")
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or
                                        Intent.FLAG_GRANT_READ_URI_PERMISSION or
                                        Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                                context.startActivity(chooser)
                                result.success(mapOf("state" to "external_editor_opened",
                                    "fileName" to data["fileName"]))
                            } catch (_: Exception) {
                                result.error("PRIMARY_EXTERNAL_EDITOR_UNAVAILABLE",
                                    "无法打开外部 Markdown 编辑器；工作副本保留", null)
                            }
                        } else if (outcome.second == null) result.success(outcome.first)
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

    private fun groupString(args: Map<*, *>, key: String): String =
        args[key] as? String ?: throw DocumentsFailure("INVALID_INPUT")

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

    @Synchronized
    override fun close() {
        closed = true
        if (autoRegister) channel.setMethodCallHandler(null)
        worker?.shutdown()
        worker = null
    }
}
