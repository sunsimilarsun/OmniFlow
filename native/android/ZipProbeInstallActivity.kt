package dev.omniflow.omniflow

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.Executors

/**
 * A separate Z1 experiment screen: ZIP is imported into app-private storage,
 * not handed to PackageInstaller and not granted unknown-app-install rights.
 * The only accepted module is a Core-signed, fixed-interface z1_probe.
 */
class ZipProbeInstallActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor { task ->
        Thread(task, "omniflow-zip-probe").apply { isDaemon = true }
    }
    private lateinit var status: TextView
    private lateinit var select: Button
    private lateinit var verify: Button
    private lateinit var rollback: Button
    private var busy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 36, 32, 36)
        }
        status = TextView(this).apply { textSize = 16f }
        select = Button(this).apply {
            text = "选择已签名 ZIP（Z1 测试）"
            setOnClickListener { pick() }
        }
        verify = Button(this).apply {
            text = "验证并运行已安装测试模块"
            setOnClickListener { work { ZipProbeRuntime.verifyActive(applicationContext) } }
        }
        rollback = Button(this).apply {
            text = "回退到上一签名版本"
            setOnClickListener { work { ZipProbeRuntime.rollback(applicationContext) } }
        }
        content.addView(status)
        content.addView(select)
        content.addView(verify)
        content.addView(rollback)
        content.addView(Button(this).apply {
            text = "返回模块中心"
            setOnClickListener { finish() }
        })
        setContentView(content)
        val eligible = ModuleBuildProfile.isCoreOnlyHost(this)
        status.text = if (eligible) "ZIP 动态加载实验，仅支持 z1_probe。\n" +
            "不是 Browser/Media 等正式模块，签名必须与本机 Core 相同。\n" +
            ZipProbeRuntime.status(this)
            else "当前不是 Core-only 测试包，ZIP 实验不可用。"
        select.isEnabled = eligible
        verify.isEnabled = eligible
        rollback.isEnabled = eligible
    }

    @Suppress("DEPRECATION")
    private fun pick() {
        if (busy || !ModuleBuildProfile.isCoreOnlyHost(this)) return
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf(
                "application/zip", "application/java-archive", "application/octet-stream"))
        }
        try {
            startActivityForResult(intent, 6159)
        } catch (_: ActivityNotFoundException) {
            status.text = "本机未提供系统文件选择器。"
        } catch (_: SecurityException) {
            status.text = "无法读取选择的 ZIP。"
        }
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 6159) return
        val uri = (if (resultCode == RESULT_OK) data?.data else null)
            ?.takeIf { it.scheme == "content" }
        if (uri == null) {
            status.text = "已取消，或者文件来源不是受支持的系统文档 URI。"
            return
        }
        work { ZipProbeRuntime.install(applicationContext, uri) }
    }

    private fun work(action: () -> ZipProbeRuntime.Result) {
        if (busy) return
        busy = true
        setButtons(false)
        status.text = "正在本地验证签名与代码，尚未启用…"
        worker.execute {
            val result = try {
                action()
            } catch (_: Exception) {
                ZipProbeRuntime.Result("OPERATION_FAILED", "操作失败，未确认模块状态")
            } catch (_: LinkageError) {
                ZipProbeRuntime.Result("CODE_LINK_FAILED", "动态代码不兼容")
            }
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    status.text = "${result.code}：${result.message}\n" +
                        ZipProbeRuntime.status(this)
                    busy = false
                    setButtons(true)
                }
            }
        }
    }

    private fun setButtons(enabled: Boolean) {
        select.isEnabled = enabled
        verify.isEnabled = enabled
        rollback.isEnabled = enabled
    }

    override fun onDestroy() {
        worker.shutdown()
        super.onDestroy()
    }
}
