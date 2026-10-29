package dev.omniflow.omniflow

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView

/** Signed ZIP installation and verification. The application owns work and its durable receipt. */
class ZipProbeInstallActivity : Activity() {
    companion object {
        private const val PICK_ZIP = 6159
        private const val WAITING_FOR_PICKER = "waiting_for_picker"
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var status: TextView
    private lateinit var select: Button
    private lateinit var verify: Button
    private lateinit var rollback: Button
    private lateinit var uninstall: Button
    private var uninstallConfirmation: AlertDialog? = null
    private lateinit var progress: ProgressBar
    private lateinit var scroll: ScrollView
    private var lastRenderedOperation: Pair<String, Boolean>? = null
    private var waitingForPicker = false
    private var eligible = false
    private var moduleId = "z1_probe"
    private val operationObserver: () -> Unit = { render() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        moduleId = intent.getStringExtra("moduleId") ?: "z1_probe"
        if (moduleId !in (ModuleHostContractV1.moduleIds + "z1_probe")) {
            finish(); return
        }
        waitingForPicker = savedInstanceState?.getBoolean(WAITING_FOR_PICKER) ?: false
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
            text = "选择已签名 ZIP（$moduleId）"
            setOnClickListener { pick() }
        }
        verify = Button(this).apply {
            text = "验证已安装的 ZIP"
            setOnClickListener {
                val app = applicationContext
                work("VERIFY") { ZipProbeRuntime.verifyActive(app, moduleId) }
            }
        }
        rollback = Button(this).apply {
            text = "回退到上一签名版本"
            setOnClickListener {
                val app = applicationContext
                work("ROLLBACK") { ZipProbeRuntime.rollback(app, moduleId) }
            }
        }
        uninstall = Button(this).apply {
            text = "卸载此模块 ZIP"
            setOnClickListener { confirmUninstall() }
        }
        column.addView(status)
        column.addView(progress)
        column.addView(select)
        column.addView(verify)
        column.addView(rollback)
        column.addView(uninstall)
        column.addView(Button(this).apply {
            text = "返回模块中心"
            setOnClickListener { finish() }
        })
        scroll = ScrollView(this).apply { addView(column) }
        setContentView(scroll)
        eligible = ModuleBuildProfile.isCoreOnlyHost(this)
        render()
    }

    override fun onStart() {
        super.onStart()
        ZipProbeOperation.observe(applicationContext, operationObserver)
        render()
    }

    override fun onStop() {
        ZipProbeOperation.removeObserver(operationObserver)
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(WAITING_FOR_PICKER, waitingForPicker)
        super.onSaveInstanceState(outState)
    }

    @Suppress("DEPRECATION")
    private fun currentCoreVersionCode(): Long = try {
        val info = packageManager.getPackageInfo(packageName, 0)
        if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
    } catch (_: Exception) { -1L }

    private fun render() {
        if (isFinishing || isDestroyed) return
        val value = ZipProbeOperation.state(applicationContext, moduleId)
        val busy = value["busy"] == true
        status.text = "ZIP 模块安装 · $moduleId\n" +
            "当前 Core versionCode：${currentCoreVersionCode()}\n" +
            (if (moduleId == "z1_probe") "Z1 仅供诊断。" else
                "模块经签名、版本和宿主 ABI 校验后才能执行。") + "\n\n" +
            (if (!eligible) "NOT_CORE_ONLY：此安装包不支持 ZIP 模块。\n" else "") +
            "${value["moduleId"]} · ${value["code"]}：${value["message"]}\n" + ZipProbeRuntime.status(this, moduleId)
        progress.visibility = if (busy) View.VISIBLE else View.GONE
        val available = eligible && !busy && !waitingForPicker
        select.isEnabled = available
        verify.isEnabled = available && value["registeredVersion"] != null
        rollback.isEnabled = available && value["registeredVersion"] != null
        uninstall.isEnabled = available && value["registeredVersion"] != null
        val operation = value["code"].toString() to busy
        if (operation != lastRenderedOperation) {
            lastRenderedOperation = operation
            scroll.post {
                if (!isFinishing && !isDestroyed) {
                    scroll.smoothScrollTo(0, 0)
                    status.announceForAccessibility("${value["code"]}：${value["message"]}")
                }
            }
        }
    }

    private fun confirmUninstall() {
        if (!eligible || ZipProbeOperation.state(this)["busy"] == true ||
            uninstallConfirmation != null) return
        uninstallConfirmation = AlertDialog.Builder(this)
            .setTitle("卸载 $moduleId？")
            .setMessage("将移除模块登记和私有 ZIP 代码。笔记、下载和其他用户业务数据会保留。")
            .setNegativeButton("取消", null)
            .setPositiveButton("卸载") { _, _ ->
                val app = applicationContext
                val id = moduleId
                work("UNINSTALL") { ZipProbeRuntime.uninstall(app, id) }
            }.create().also { dialog ->
                dialog.setOnDismissListener { uninstallConfirmation = null }
                dialog.show()
            }
    }

    @Suppress("DEPRECATION")
    private fun pick() {
        if (ZipProbeOperation.state(this)["busy"] == true || waitingForPicker || !eligible) return
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            // Providers often label a downloaded ZIP as binary; validation owns format checks.
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/zip", "application/java-archive",
                "application/octet-stream", "application/x-zip-compressed"))
        }
        waitingForPicker = true
        showStatus("PICKING_FILE", "已打开系统文件选择器，请选择与 Core 同签名的对应模块 ZIP。")
        try {
            startActivityForResult(intent, PICK_ZIP)
        } catch (_: ActivityNotFoundException) {
            waitingForPicker = false
            showStatus("PICKER_UNAVAILABLE", "设备没有可用的系统文件选择器。")
        } catch (_: SecurityException) {
            waitingForPicker = false
            showStatus("PICKER_DENIED", "系统拒绝启动文件选择器。")
        }
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != PICK_ZIP) return
        waitingForPicker = false
        if (resultCode != RESULT_OK) {
            showStatus("PICK_CANCELLED", "系统文件选择已取消，未安装模块。")
            return
        }
        val uri = data?.data?.takeIf { it.scheme == "content" }
        if (uri == null) {
            showStatus("PICKER_NO_CONTENT_URI", "文件选择器没有返回可读取的 content URI。")
            return
        }
        showStatus("FILE_SELECTED", "已收到 ZIP，准备读取并验证签名。")
        val app = applicationContext
        work("INSTALL") { ZipProbeRuntime.install(app, uri, moduleId) }
    }

    override fun onResume() {
        super.onResume()
        render()
        if (waitingForPicker) mainHandler.postDelayed({
            if (waitingForPicker && !isFinishing && !isDestroyed && hasWindowFocus()) {
                waitingForPicker = false
                showStatus("PICKER_NO_RESULT", "文件选择器已返回，但未收到文件回执；请重新选择 ZIP。")
            }
        }, 1200L)
    }

    private fun showStatus(code: String, message: String) {
        ZipProbeOperation.report(applicationContext, code, message, moduleId)
        render()
    }

    private fun work(actionName: String, action: () -> ZipProbeRuntime.Result) {
        if (!eligible) return
        ZipProbeOperation.start(applicationContext, "$moduleId/$actionName", action)
        render()
    }

    override fun onDestroy() {
        uninstallConfirmation?.dismiss()
        uninstallConfirmation = null
        mainHandler.removeCallbacksAndMessages(null)
        ZipProbeOperation.removeObserver(operationObserver)
        super.onDestroy()
    }
}
