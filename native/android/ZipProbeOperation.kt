package dev.omniflow.omniflow

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors

/** One application-owned operation; Activities only observe its durable receipt. */
object ZipProbeOperation {
    private const val PREFS = "omniflow_zip_probe_ui_v1"
    private const val LOG_TAG = "OmniFlowZipProbe"
    private data class Snapshot(val busy: Boolean, val code: String, val message: String)
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { task ->
        Thread(task, "omniflow-zip-probe").apply { isDaemon = true }
    }
    private val observers = CopyOnWriteArraySet<() -> Unit>()
    private var current: Snapshot? = null
    private var sequence = 0L
    private var operationModule = "z1_probe"

    @Synchronized
    private fun snapshot(context: Context): Snapshot {
        current?.let { return it }
        val preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        operationModule = preferences.getString("module_id", "z1_probe")
            ?.takeIf { it in (ModuleHostContractV1.genericIds + "z1_probe" + "browser") } ?: "z1_probe"
        val interrupted = preferences.getBoolean("busy", false)
        val restored = if (interrupted) Snapshot(false, "OPERATION_INTERRUPTED",
            "上次操作因进程退出而中断，未确认成功；请验证已登记版本或重新选择 ZIP。")
        else Snapshot(false, preferences.getString("result_code", null) ?: "NOT_INSTALLED",
            preferences.getString("result_message", null) ?: "尚未执行 ZIP 操作。模块需要完成签名和宿主接口校验。")
        current = restored
        if (interrupted) publish(context, restored)
        return current!!
    }

    /** registeredVersion is metadata, never an assertion of trusted executable code. */
    @Synchronized
    fun state(context: Context, moduleId: String? = null): Map<String, Any?> {
        val value = snapshot(context)
        return mapOf("eligible" to ModuleBuildProfile.isCoreOnlyHost(context),
            "busy" to value.busy, "code" to value.code, "message" to value.message,
            "moduleId" to operationModule,
            "registeredVersion" to ZipProbeRuntime.registeredVersion(context, moduleId ?: operationModule))
    }

    fun observe(context: Context, observer: () -> Unit) {
        snapshot(context.applicationContext)
        observers.add(observer)
    }

    fun removeObserver(observer: () -> Unit) { observers.remove(observer) }

    private fun persist(context: Context, value: Snapshot): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("busy", value.busy)
            .putString("module_id", operationModule)
            .putString("result_code", value.code)
            .putString("result_message", value.message).commit()

    private fun publish(context: Context, value: Snapshot): Boolean {
        current = value
        val saved = try { persist(context, value) } catch (_: RuntimeException) { false }
        if (!saved) current = value.copy(code = "RESULT_SAVE_FAILED",
            message = "${value.code}：${value.message}\n操作记录未能保存；重新打开后请核验登记版本。")
        // No path, URI, file name, or provider/exception messages enter diagnostics.
        Log.i(LOG_TAG, "ZIP phase: ${current!!.code}")
        main.post { observers.forEach { it() } }
        return saved
    }

    /** Picker refusals/cancellation are durable too; never overwrite an active operation. */
    @Synchronized
    fun report(context: Context, code: String, message: String, moduleId: String = "z1_probe") {
        if (snapshot(context).busy) return
        operationModule = moduleId
        publish(context.applicationContext, Snapshot(false, code, message))
    }

    @Synchronized
    fun progress(context: Context, code: String, message: String) {
        if (!snapshot(context).busy) return
        publish(context.applicationContext, Snapshot(true, code, message))
    }

    /** Returns false for a duplicate request; it never queues a second install. */
    @Synchronized
    fun start(context: Context, actionName: String, action: () -> ZipProbeRuntime.Result): Boolean {
        val app = context.applicationContext
        if (snapshot(app).busy) return false
        operationModule = actionName.substringBefore('/').takeIf { it in (ModuleHostContractV1.genericIds + "browser" + "z1_probe") } ?: "z1_probe"
        val token = ++sequence
        if (!publish(app, Snapshot(true, actionName, "正在准备 ZIP 操作，请稍候。"))) {
            current = current!!.copy(busy = false)
            return false // Cannot establish a durable in-progress receipt: do not execute code.
        }
        main.postDelayed({
            synchronized(this) {
                val value = current
                if (sequence == token && value?.busy == true) {
                    publish(app, value.copy(message = value.message +
                        "\n操作尚未完成，可返回模块中心查看进度。请勿重复提交。"))
                }
            }
        }, 12000L)
        try {
            worker.execute {
                val result = try { action() }
                catch (_: SecurityException) {
                    ZipProbeRuntime.Result("SOURCE_ACCESS_DENIED", "系统拒绝读取所选文件，请重新选择并授权。")
                } catch (_: Exception) {
                    ZipProbeRuntime.Result("OPERATION_FAILED", "文件读取或安装异常；未确认安装，请重新选择 ZIP。")
                } catch (_: LinkageError) {
                    ZipProbeRuntime.Result("CODE_LINK_FAILED", "动态代码不兼容，未启用。")
                } catch (_: AssertionError) {
                    ZipProbeRuntime.Result("PROBE_SELF_TEST_FAILED", "模块自检异常退出；未确认启用。")
                }
                synchronized(this) {
                    if (sequence == token) publish(app, Snapshot(false, result.code, result.message))
                }
            }
        } catch (_: RuntimeException) {
            publish(app, Snapshot(false, "WORKER_UNAVAILABLE", "后台任务无法启动，请重新打开此界面。"))
            return false
        }
        return true
    }
}
