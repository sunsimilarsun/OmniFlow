package dev.omniflow.omniflow

import android.app.Activity
import android.app.AlertDialog
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import java.util.IdentityHashMap

/** A visible, cancelable preparation/selection step. Submission is a separate irreversible boundary. */
@OptIn(UnstableApi::class)
internal object MediaDownloadSelectionUi {
    private val operations = IdentityHashMap<Activity, Operation>()

    fun enqueue(activity: Activity, item: MediaPlaylistStore.Item, requireConcurrent: Boolean = false,
                onSubmitted: () -> Unit = {}, callback: (Result<MediaOfflineDownloads.AddResult>) -> Unit) {
        if (activity.isDestroyed || activity.isFinishing) {
            callback(Result.failure(MediaTransferException("SELECTION_CANCELLED"))); return
        }
        if (operations.containsKey(activity)) { callback(Result.success(MediaOfflineDownloads.AddResult.BUSY)); return }
        val operation = Operation(activity, callback) {
            runCatching { MediaOfflineDownloads.rememberTitle(activity.applicationContext,
                MediaOfflineDownloads.stableId(item.url, item.headers()), item.title) }
            onSubmitted()
        }
        operations[activity] = operation
        operation.dialog = AlertDialog.Builder(activity).setTitle("准备保存")
            .setMessage("正在读取媒体信息；HLS/DASH 将先选择清晰度、音轨和字幕。已有任务会保持原轨道。")
            .setNegativeButton("取消") { _, _ -> cancel(activity) }
            .setOnCancelListener { cancel(activity) }.show()
        MediaOfflineDownloads.enqueuePrepared(activity.applicationContext, item.url, item.kind, item.headers(),
            requireConcurrent, operation.control, { catalog, selected ->
                if (operation.control.cancelled || activity.isDestroyed || activity.isFinishing) { selected(null); return@enqueuePrepared }
                operation.dialog?.dismiss()
                val chosen = catalog.options.filter { it.selected }.mapTo(LinkedHashSet()) { it.id }
                val dialog = AlertDialog.Builder(activity).setTitle("选择本次保存的轨道")
                    .setMultiChoiceItems(catalog.options.map { it.label }.toTypedArray(),
                        catalog.options.map { it.id in chosen }.toBooleanArray()) { _, index, checked ->
                        val id = catalog.options[index].id
                        if (checked) chosen.add(id) else chosen.remove(id)
                    }
                    .setPositiveButton("按所选轨道保存", null)
                    .setNegativeButton("取消") { _, _ -> selected(null) }
                    .setOnCancelListener { selected(null) }.create()
                operation.dialog = dialog
                dialog.setOnShowListener {
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                        runCatching { MediaOfflineDownloads.validateAdaptiveSelection(catalog, chosen) }
                            .onSuccess { dialog.dismiss(); selected(chosen.toSet()) }
                            .onFailure { Toast.makeText(activity, MediaUiErrors.describe(it), Toast.LENGTH_LONG).show() }
                    }
                }
                dialog.show()
            }, operation::finish)
    }

    /** Call from onDestroy. After onSubmitted, this cannot cancel or relabel a persistent operation. */
    fun cancel(activity: Activity) {
        val operation = operations[activity] ?: return
        operation.dialog?.dismiss(); operation.dialog = null
        if (!operation.control.submitted) {
            operation.control.cancel()
            operation.finish(Result.failure(MediaTransferException("SELECTION_CANCELLED")))
        } else operations.remove(activity)
    }

    private class Operation(val activity: Activity, val callback: (Result<MediaOfflineDownloads.AddResult>) -> Unit,
                            onSubmitted: () -> Unit) {
        var dialog: AlertDialog? = null
        var finished = false
        val control = MediaOfflineDownloads.SaveControl {
            dialog?.dismiss(); dialog = null
            onSubmitted()
        }
        fun finish(result: Result<MediaOfflineDownloads.AddResult>) {
            if (finished) return
            finished = true
            dialog?.dismiss(); dialog = null
            if (operations[activity] === this) operations.remove(activity)
            callback(result)
        }
    }
}
