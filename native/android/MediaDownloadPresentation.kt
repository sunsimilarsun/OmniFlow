package dev.omniflow.omniflow

import androidx.media3.exoplayer.offline.Download
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import java.util.Locale

/** Shared display rules for the player, download list and foreground notification.
 * Percentage comes ONLY from Media3 Download, never from Player.bufferedPercentage.
 */
@OptIn(UnstableApi::class)
object MediaDownloadPresentation {
    fun humanBytes(bytes: Long): String {
        val value = bytes.coerceAtLeast(0L).toDouble()
        return when {
            value >= 1024.0 * 1024 * 1024 -> String.format(Locale.ROOT, "%.2f GiB", value / (1024.0 * 1024 * 1024))
            value >= 1024.0 * 1024 -> String.format(Locale.ROOT, "%.1f MiB", value / (1024.0 * 1024))
            value >= 1024 -> String.format(Locale.ROOT, "%.0f KiB", value / 1024)
            else -> "${value.toLong()} B"
        }
    }

    fun percentLabel(percent: Float): String? =
        percent.takeIf { it.isFinite() && it in 0f..100f }?.let {
            String.format(Locale.ROOT, "%.1f%%", it)
        }

    fun stateLabel(state: Int): String = when (state) {
        Download.STATE_QUEUED -> "等待下载"
        Download.STATE_STOPPED -> "下载已暂停"
        Download.STATE_DOWNLOADING -> "正在下载"
        Download.STATE_COMPLETED -> "保存完成"
        Download.STATE_FAILED -> "下载失败"
        Download.STATE_REMOVING -> "正在删除"
        Download.STATE_RESTARTING -> "正在重新开始"
        else -> "准备下载"
    }

    /** A speed estimate requires positive actual downloaded byte delta. */
    fun speedLabel(bytesPerSecond: Long): String? =
        bytesPerSecond.takeIf { it > 0 }?.let { "${humanBytes(it)}/s" }
}
