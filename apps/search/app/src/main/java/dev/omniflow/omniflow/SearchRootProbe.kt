package dev.omniflow.omniflow

import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** User-initiated identity verification only. No shell interpolation or stored grant. */
internal object SearchRootProbe {
    enum class Status { GRANTED, NOT_GRANTED, UNAVAILABLE, BLOCKED, TIMEOUT, CANCELLED, INVALID_OUTPUT }
    data class Outcome(val status: Status, val elapsedMillis: Long) {
        fun message(): String = when (status) {
            Status.GRANTED -> "本次已验证 Root（uid=0）；尚未接入的增强功能不会因此自动启用。"
            Status.NOT_GRANTED -> "本次未获得 Root 身份。请检查管理器中的 Search 授权；不能据此判断是拒绝还是 su 不兼容。"
            Status.UNAVAILABLE -> "未发现可调用的 su，或 su 无法启动。本功能不会为手机安装 Root。"
            Status.BLOCKED -> "系统拒绝执行身份验证；请检查 Root 管理器授权。"
            Status.TIMEOUT -> "Root 身份验证超时，已结束本次检查；请到管理器授权后重新验证。"
            Status.CANCELLED -> "本次检查已取消；管理器中已作出的授权不会被本操作撤销。"
            Status.INVALID_OUTPUT -> "身份验证返回异常，未确认 Root 权限。"
        }
    }

    private const val OUTPUT_LIMIT = 1024
    private class Capture(stream: InputStream, name: String) {
        val overflow = AtomicBoolean(false)
        val value = AtomicReference("")
        val failed = AtomicBoolean(false)
        val thread = Thread({
            try {
                val captured = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(256)
                stream.use {
                    while (true) {
                        val count = it.read(buffer)
                        if (count < 0) break
                        if (captured.size() + count > OUTPUT_LIMIT) { overflow.set(true); break }
                        captured.write(buffer, 0, count)
                    }
                }
                value.set(captured.toString("UTF-8"))
            } catch (_: Exception) { failed.set(true) }
        }, name).apply { isDaemon = true; start() }
    }

    /** Kept for callers of the previous diagnostic API. */
    fun run(): String = verify().message()

    internal fun verify(
        timeoutMillis: Long = 30_000L,
        start: () -> Process = { ProcessBuilder("su", "-c", "id -u").start() }
    ): Outcome {
        require(timeoutMillis in 1..60_000L)
        val started = System.nanoTime()
        fun elapsed() = ((System.nanoTime() - started) / 1_000_000L).coerceAtLeast(0)
        fun outcome(status: Status) = Outcome(status, elapsed())
        var process: Process? = null
        var output: Capture? = null
        var error: Capture? = null
        try {
            if (Thread.currentThread().isInterrupted) return outcome(Status.CANCELLED)
            process = start()
            process.outputStream.close() // Never send commands/credentials to an interactive shell.
            output = Capture(process.inputStream, "search-root-stdout")
            error = Capture(process.errorStream, "search-root-stderr")
            while (elapsed() < timeoutMillis) {
                if (Thread.currentThread().isInterrupted) return outcome(Status.CANCELLED)
                if (output.overflow.get() || error.overflow.get()) return outcome(Status.INVALID_OUTPUT)
                val exit = try { process.exitValue() } catch (_: IllegalThreadStateException) { null }
                if (exit != null) {
                    // Do not mistake the first partial read ("0") for the complete output.
                    val remaining = (timeoutMillis - elapsed()).coerceAtLeast(1)
                    output.thread.join(remaining.coerceAtMost(500))
                    error.thread.join((timeoutMillis - elapsed()).coerceIn(1, 500))
                    if (output.thread.isAlive || error.thread.isAlive || output.failed.get() || error.failed.get() ||
                        output.overflow.get() || error.overflow.get()) return outcome(Status.INVALID_OUTPUT)
                    return outcome(if (exit == 0 && output.value.get().trim() == "0")
                        Status.GRANTED else Status.NOT_GRANTED)
                }
                Thread.sleep((timeoutMillis - elapsed()).coerceIn(1, 40))
            }
            return outcome(Status.TIMEOUT)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return outcome(Status.CANCELLED)
        } catch (_: SecurityException) {
            return outcome(Status.BLOCKED)
        } catch (_: IOException) {
            return outcome(Status.UNAVAILABLE)
        } catch (_: Exception) {
            return outcome(Status.INVALID_OUTPUT)
        } finally {
            process?.let {
                runCatching { it.destroy() }
                runCatching { it.inputStream.close() }
                runCatching { it.errorStream.close() }
                runCatching { it.outputStream.close() }
            }
            output?.thread?.interrupt()
            error?.thread?.interrupt()
        }
    }
}
