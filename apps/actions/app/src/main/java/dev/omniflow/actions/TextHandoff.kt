package dev.omniflow.actions

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.database.sqlite.SQLiteException

sealed interface Incoming {
    data object None : Incoming
    data class Plain(val value: String) : Incoming
    data class Rejected(val reason: String) : Incoming
}

object TextHandoff {
    /** PROCESS_TEXT supplies only user-selected text. Never write back into the source app. */
    fun incoming(intent: Intent?): Incoming {
        if (intent == null || intent.action != Intent.ACTION_PROCESS_TEXT) return Incoming.None
        val error = Incoming.Rejected("无法导入所选文字。请选取纯文本，或直接在本页粘贴。")
        if (intent.type != "text/plain" || intent.data != null) return error
        return try {
            val seed = intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT) ?: return error
            if (seed.length > TextFlow.MAX_TEXT) return Incoming.Rejected("所选文字过长，请缩短至 ${TextFlow.MAX_TEXT} 个字符以内。")
            val text = seed.toString()
            TextFlow.inputError(text)?.let { Incoming.Rejected(it) } ?: Incoming.Plain(text)
        } catch (_: RuntimeException) {
            error
        }
    }

    /**
     * Called only from the explicit positive button of the confirmation dialog.
     * Burn consent before checking the system. Never infer delivery from launch.
     */
    fun confirm(activity: Activity, workspace: Workspace, book: LocalBook, approval: ShareApproval): String {
        val text = workspace.consumeShare(approval) ?: return "这次确认已失效，请重新核对。"
        val token = approval.nonce
        val operations = approval.review.output.stages.map { it.step.operation }
        val reserved = try {
            book.record(RecordType.REQUEST, operations, token)
        } catch (_: SQLiteException) {
            return "无法记录本次请求，未打开系统分享。"
        }
        if (!reserved) return "这次请求已使用，未重复打开。"
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        val state = try {
            if (send.resolveActivity(activity.packageManager) == null) RecordType.NO_TARGET
            else {
                activity.startActivity(Intent.createChooser(send, activity.getString(R.string.share_title)))
                RecordType.CHOOSER
            }
        } catch (_: ActivityNotFoundException) {
            RecordType.UNAVAILABLE
        } catch (_: SecurityException) {
            RecordType.UNAVAILABLE
        }
        val recorded = try {
            book.concludeRequest(token, state)
        } catch (_: SQLiteException) {
            false
        }
        return state.title + if (recorded) "。" else "。本地记录未更新。"
    }
}
