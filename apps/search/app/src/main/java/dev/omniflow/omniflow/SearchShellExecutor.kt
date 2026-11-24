package dev.omniflow.omniflow

import java.io.InputStream
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Dedicated bounded launch lane; never runs on a query/UI worker and never retries with Root. */
internal object SearchShellExecutor {
    data class Outcome(val exitCode: Int?, val output: String, val status: String) {
        fun requireAccepted(): String {
            require(status == "exited" && exitCode == 0 &&
                !Regex("(?im)^(error:|exception|securityexception|java\\.[^ ]*exception)").containsMatchIn(output)) {
                when (status) { "timeout" -> "启动命令超时，已请求终止；已启动目标不保证撤销"; "cancelled" -> "启动已取消；已启动目标不保证撤销"
                    "overflow" -> "启动输出超过上限，已请求终止"; else -> "启动命令未被接受（退出码${exitCode ?: "未知"}）" } +
                    output.takeIf(String::isNotBlank)?.let { "\n$it" }.orEmpty()
            }
            return "启动命令已返回成功；不代表目标功能已完成" + output.takeIf(String::isNotBlank)?.let { "\n$it" }.orEmpty()
        }
    }
    private val pool = ThreadPoolExecutor(1, 1, 15, TimeUnit.SECONDS, ArrayBlockingQueue<Runnable>(4),
        { task -> Thread(task, "search-shell-launch").apply { isDaemon = true } }).apply { allowCoreThreadTimeOut(true) }
    fun submit(action: () -> Unit): Future<*>? = try { pool.submit(action) } catch (_: RejectedExecutionException) { null }

    private class Capture(stream: InputStream) {
        val value = AtomicReference(""); val overflow = AtomicBoolean(); val failed = AtomicBoolean()
        val thread = Thread({
            try {
                val bytes = java.io.ByteArrayOutputStream(); val buffer = ByteArray(512)
                stream.use { input -> while (true) {
                    val size = input.read(buffer); if (size < 0) break
                    if (size == 0) { failed.set(true); break }
                    if (bytes.size() + size > 4096) { overflow.set(true); break }
                    bytes.write(buffer, 0, size)
                } }
                value.set(bytes.toString("UTF-8"))
            } catch (_: Exception) { failed.set(true) }
        }, "search-shell-output").apply { isDaemon = true; start() }
    }
    internal fun run(spec: SearchShellLaunchSpec, timeoutMillis: Long = 5000,
                     start: (List<String>) -> Process = { ProcessBuilder(it).start() }): Outcome {
        val command = SearchShellLaunchPolicy.processArgv(spec)
        check(android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) { "Shell执行不能占用主线程" }
        require(timeoutMillis in 1..30_000) { "启动超时配置无效" }
        val began = System.nanoTime()
        fun remaining() = timeoutMillis - (System.nanoTime() - began) / 1_000_000
        var process: Process? = null; var stdout: Capture? = null; var stderr: Capture? = null
        fun outcome(status: String, exit: Int? = null) = Outcome(exit,
            listOfNotNull(stdout?.value?.get(), stderr?.value?.get()).filter(String::isNotBlank).joinToString("\n").take(8192), status)
        try {
            if (Thread.currentThread().isInterrupted) return outcome("cancelled")
            process = start(command); process.outputStream.close()
            stdout = Capture(process.inputStream); stderr = Capture(process.errorStream)
            while (remaining() > 0) {
                if (Thread.currentThread().isInterrupted) return outcome("cancelled")
                if (stdout.overflow.get() || stderr.overflow.get()) return outcome("overflow")
                val exit = try { process.exitValue() } catch (_: IllegalThreadStateException) { null }
                if (exit != null) {
                    stdout.thread.join(remaining().coerceIn(1, 300)); stderr.thread.join(remaining().coerceIn(1, 300))
                    if (stdout.overflow.get() || stderr.overflow.get()) return outcome("overflow", exit)
                    if (stdout.thread.isAlive || stderr.thread.isAlive || stdout.failed.get() || stderr.failed.get()) return outcome("incomplete_output", exit)
                    return outcome("exited", exit)
                }
                Thread.sleep(remaining().coerceIn(1, 20))
            }
            return outcome("timeout")
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt(); return outcome("cancelled")
        } finally {
            process?.let { p ->
                runCatching { p.destroy() }
                runCatching { p.inputStream.close() }; runCatching { p.errorStream.close() }; runCatching { p.outputStream.close() }
            }
            stdout?.thread?.interrupt(); stderr?.thread?.interrupt()
        }
    }
}
