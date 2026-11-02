package dev.omniflow.omniflow

import android.os.SystemClock
import java.util.concurrent.atomic.AtomicReference

/** Only called by an explicit diagnostic button. No arbitrary commands or stored elevation. */
internal object SearchRootProbe {
    fun run(): String {
        var process: Process? = null
        try {
            process = ProcessBuilder("su", "-c", "id -u").redirectErrorStream(true).start()
            val child = process
            val output = AtomicReference("")
            val reader = Thread({
                val bytes = ByteArray(256)
                runCatching {
                    child.inputStream.use { stream ->
                        val count = stream.read(bytes)
                        if (count > 0) output.set(String(bytes, 0, count, Charsets.UTF_8))
                    }
                }
            }, "search-root-probe-output").apply { isDaemon = true; start() }
            val deadline = SystemClock.elapsedRealtime() + 12_000L
            while (SystemClock.elapsedRealtime() < deadline) {
                if (Thread.currentThread().isInterrupted) return "检查已取消；未启用高权限搜索"
                val exit = try { child.exitValue() } catch (_: IllegalThreadStateException) { null }
                if (exit != null) {
                    reader.join(250L)
                    return if (exit == 0 && output.get().trim() == "0")
                        "本次 Root 检查成功；仅验证 uid=0。Root 搜索执行后端尚未接入。"
                    else "本次未获得可验证的 Root 身份；可能被拒绝或 su 不兼容。"
                }
                Thread.sleep(80L)
            }
            return "Root 授权检查超时；已结束本次检查，未启用高权限搜索。"
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return "检查已取消；未启用高权限搜索"
        } catch (_: Exception) {
            return "无法运行 Root 检查；未发现可调用的 su 或系统拒绝执行。"
        } finally {
            process?.let { child ->
                runCatching { child.destroy() }
                runCatching { child.inputStream.close() }
                runCatching { child.errorStream.close() }
                runCatching { child.outputStream.close() }
            }
        }
    }
}
