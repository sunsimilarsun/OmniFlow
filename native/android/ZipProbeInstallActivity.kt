package dev.omniflow.omniflow

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.Executors

/**
 * Z1 signed-JAR proof only. Never sends a selected ZIP to Android PackageInstaller.
 *
 * All chooser outcomes and worker terminal results are surfaced prominently.
 * A process/activity recreation must not silently lose the last result; the
 * persisted message is diagnostic UI state, NOT evidence that code is trusted.
 */
class ZipProbeInstallActivity : Activity() {
    companion object {
        private const val PICK_ZIP = 6159
        private const val LOG_TAG = "OmniFlowZipProbe"
        private const val UI_PREFS = "omniflow_zip_probe_ui_v1"
        private const val SAVED_RESULT_CODE = "result_code"
        private const val SAVED_RESULT_MESSAGE = "result_message"
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { task ->
        Thread(task, "omniflow-zip-probe").apply { isDaemon = true }
    }
    private lateinit var status: TextView
    private lateinit var select: Button
    private lateinit var verify: Button
    private lateinit var rollback: Button
    private lateinit var progress: ProgressBar
    private var busy = false
    private var waitingForPicker = false
    private var eligible = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.decorView.setBackgroundColor(Color.WHITE)
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 36, 32, 36)
            setBackgroundColor(Color.WHITE)
        }
        status = TextView(this).apply {
            textSize = 16f
            setTextColor(Color.BLACK)
            setPadding(0, 0, 0, 24)
        }
        progress = ProgressBar(this).apply { visibility = View.GONE }
        select = Button(this).apply {
            text = "选择已签名 ZIP（Z1 测试）"
            setOnClickListener { pick() }
        }
        verify = Button(this).apply {
            text = "验证并运行已安装测试模块"
            setOnClickListener { work("VERIFY") { ZipProbeRuntime.verifyActive(applicationContext) } }
        }
        rollback = Button(this).apply {
            text = "回退到上一签名版本"
            setOnClickListener { work("ROLLBACK") { ZipProbeRuntime.rollback(applicationContext) } }
        }
        column.addView(status)
        column.addView(progress)
        column.addView(select)
        column.addView(verify)
        column.addView(rollback)
        column.addView(Button(this).apply {
            text = "返回模块中心"
            setOnClickListener { finish() }
        })
        setContentView(column)
        eligible = ModuleBuildProfile.isCoreOnlyHost(this)
        if (eligible) {
            val version = currentCoreVersionCode()
            val prior = lastDisplayedResult()
            status.text = "ZIP 动态加载实验 · 仅支持 z1_probe\n" +
                "当前 Core versionCode：$version\n" +
                "ZIP 必须由当前 Core 的签名证书签署。\n" +
                (prior ?: ZipProbeRuntime.status(this))
        } else {
            status.text = "NOT_CORE_ONLY：当前 APK 不是 Core-only，无法安装 ZIP 测试模块。"
        }
        setButtons(!busy)
    }

    @Suppress("DEPRECATION")
    private fun currentCoreVersionCode(): Long = try {
        val info = packageManager.getPackageInfo(packageName, 0)
        if (Build.VERSION.SDK_INT >= 28) info.longVersionCode
        else info.versionCode.toLong()
    } catch (_: Exception) { -1L }

    private fun lastDisplayedResult(): String? {
        val preferences = getSharedPreferences(UI_PREFS, MODE_PRIVATE)
        val code = preferences.getString(SAVED_RESULT_CODE, null)
        val message = preferences.getString(SAVED_RESULT_MESSAGE, null)
        return if (code.isNullOrBlank() || message.isNullOrBlank()) null
            else "上一次操作：$code：$message\n" + ZipProbeRuntime.status(this)
    }

    @Suppress("DEPRECATION")
    private fun pick() {
        if (busy || waitingForPicker || !eligible) return
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf(
                "application/zip", "application/java-archive", "application/octet-stream",
                "application/x-zip-compressed"))
        }
        waitingForPicker = true
        status.text = "PICKING_FILE：已打开系统文件选择器，请选择同签名的 Z1 ZIP。\n" +
            "当前 Core versionCode：${currentCoreVersionCode()}"
        try {
            startActivityForResult(intent, PICK_ZIP)
        } catch (_: ActivityNotFoundException) {
            waitingForPicker = false
            showStatus("PICKER_UNAVAILABLE", "设备没有可用的系统文件选择器")
        } catch (_: SecurityException) {
            waitingForPicker = false
            showStatus("PICKER_DENIED", "系统拒绝启动文件选择器")
        }
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != PICK_ZIP) return
        waitingForPicker = false
        if (resultCode != RESULT_OK) {
            showStatus("PICK_CANCELLED", "系统文件选择已取消，未安装模块")
            return
        }
        val uri = data?.data?.takeIf { it.scheme == "content" }
        if (uri == null) {
            showStatus("PICKER_NO_CONTENT_URI", "文件选择器没有返回可读取的 content URI")
            return
        }
        // State must change before doing any file I/O, even when a provider is slow.
        status.text = "FILE_SELECTED：已收到 ZIP，准备读取和验证签名。\n" +
            "当前 Core versionCode：${currentCoreVersionCode()}"
        work("INSTALL") { ZipProbeRuntime.install(applicationContext, uri) }
    }

    override fun onResume() {
        super.onResume()
        // Some document providers return without delivering a result. Do not
        // silently leave the old status as if installation had started.
        if (waitingForPicker) {
            mainHandler.postDelayed({
                if (waitingForPicker && !busy && !isFinishing && !isDestroyed) {
                    waitingForPicker = false
                    showStatus("PICKER_NO_RESULT",
                        "文件选择器已返回，但没有收到文件回执；请重新选择 ZIP")
                }
            }, 1200L)
        }
    }

    private fun showStatus(code: String, message: String) {
        if (isFinishing || isDestroyed) return
        status.text = "$code：$message\n" + ZipProbeRuntime.status(this)
        Log.i(LOG_TAG, "Z1 UI result: $code")
        Toast.makeText(this, "$code：$message", Toast.LENGTH_LONG).show()
        setButtons(!busy)
    }

    private fun work(actionName: String, action: () -> ZipProbeRuntime.Result) {
        if (busy || !eligible) return
        busy = true
        setButtons(false)
        progress.visibility = View.VISIBLE
        status.text = "$actionName：正在读取并验证 ZIP，尚未安装成功…"
        Log.i(LOG_TAG, "Z1 phase: $actionName started")
        mainHandler.postDelayed({
            if (busy && !isFinishing && !isDestroyed) {
                status.text = "$actionName：仍在等待文件读取或签名校验，未报告安装成功。"
            }
        }, 12000L)
        try {
            worker.execute {
                val result = try {
                    action()
                } catch (error: Exception) {
                    // Only report exception type. Never log ZIP path, URI, or user data.
                    Log.w(LOG_TAG, "Z1 worker failure category=${error.javaClass.simpleName}")
                    ZipProbeRuntime.Result("OPERATION_FAILED",
                        "文件读取或安装异常：${error.javaClass.simpleName}；未确认安装")
                } catch (_: LinkageError) {
                    ZipProbeRuntime.Result("CODE_LINK_FAILED", "动态代码不兼容，未启用")
                }
                // Survives Activity recreation while system document picker or
                // verification was active. This is only UI diagnostic state.
                getSharedPreferences(UI_PREFS, MODE_PRIVATE).edit()
                    .putString(SAVED_RESULT_CODE, result.code)
                    .putString(SAVED_RESULT_MESSAGE, result.message)
                    .commit()
                Log.i(LOG_TAG, "Z1 phase: $actionName finished code=${result.code}")
                runOnUiThread {
                    busy = false
                    if (!isFinishing && !isDestroyed) {
                        progress.visibility = View.GONE
                        showStatus(result.code, result.message)
                    }
                }
            }
        } catch (_: RuntimeException) {
            busy = false
            progress.visibility = View.GONE
            showStatus("WORKER_UNAVAILABLE", "后台验证任务无法启动，请重新打开此界面")
        }
    }

    private fun setButtons(enabled: Boolean) {
        val available = enabled && eligible
        select.isEnabled = available
        verify.isEnabled = available
        rollback.isEnabled = available
    }

    override fun onDestroy() {
        worker.shutdown()
        super.onDestroy()
    }
}
