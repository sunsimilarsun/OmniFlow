package dev.omniflow.omniflow

import android.app.Activity
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.Executors

/**
 * Core-only local Split APK installer. Never downloads executable code.
 * A parsed manifest is NOT signing evidence; Android PackageInstaller must
 * verify signer and version against the installed base.
 */
class ModuleInstallActivity : Activity() {
    companion object {
        const val EXTRA_MODULE_ID = "dev.omniflow.module.install.id"
        private const val EXTRA_TOKEN = "dev.omniflow.module.install.token"
        private const val EXTRA_SESSION = "dev.omniflow.module.install.session"
        private const val ACTION_RESULT = "dev.omniflow.module.install.RESULT"
        private const val PICK_APK = 7541
        private const val MAX_BYTES = ModuleSplitInstallPolicy.MAX_APK_BYTES
    }

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "omniflow-module-install").apply { isDaemon = true }
    }
    private lateinit var text: TextView
    private lateinit var button: Button
    private var moduleId = ""
    private var busy = false
    private var selection: Selection? = null
    private data class Selection(val file: File, val identity: ModuleSplitApkInspector.Identity,
                                 val bytes: Long, val hash: String)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        moduleId = (intent.getStringExtra(EXTRA_MODULE_ID) ?: "")
            .takeIf { ModuleCatalog.find(it) != null }.orEmpty()
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 36, 32, 32)
        }
        text = TextView(this).apply { textSize = 16f }
        button = Button(this).apply {
            text = "选择本地 Split APK"
            setOnClickListener { chooseFile() }
        }
        column.addView(text)
        column.addView(button)
        column.addView(Button(this).apply {
            text = "核对安装状态"
            setOnClickListener { reviewPending() }
        })
        column.addView(Button(this).apply {
            text = "返回模块中心"
            setOnClickListener { finish() }
        })
        setContentView(column)
        if (intent.action == ACTION_RESULT) {
            handleStatus(intent)
        } else if (moduleId.isEmpty()) {
            show("未知模块，无法安装。")
            button.isEnabled = false
        } else if (!ModuleBuildProfile.isCoreOnlyHost(this)) {
            show("当前安装包不是 Core-only，不允许追加模块。")
            button.isEnabled = false
        } else {
            val pending = ModuleInstallJournal.active(this)
            show(if (pending == null) "模块：$moduleId\n请选择同版本、同签名的本地 Split APK。"
                 else "系统安装任务正在等待确认或回执。\n不能同时发起第二次安装。")
            button.isEnabled = pending == null
        }
    }

    override fun onNewIntent(newIntent: Intent) {
        super.onNewIntent(newIntent)
        setIntent(newIntent)
        if (newIntent.action == ACTION_RESULT) handleStatus(newIntent)
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != PICK_APK) return
        if (resultCode != RESULT_OK) {
            show("已取消选择，未执行安装。")
            return
        }
        val uri = data?.data
        if (uri?.scheme != "content") {
            show("仅支持通过系统文件选择器选择本地 APK。")
            return
        }
        prepare(uri)
    }

    @Suppress("DEPRECATION")
    private fun chooseFile() {
        if (busy || ModuleInstallJournal.active(this) != null || moduleId.isEmpty()) return
        val picker = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf(
                "application/vnd.android.package-archive", "application/octet-stream"))
        }
        try {
            startActivityForResult(picker, PICK_APK)
        } catch (_: ActivityNotFoundException) {
            show("设备没有可用的系统文件选择器。")
        } catch (_: SecurityException) {
            show("文件选择权限不可用。")
        }
    }

    private fun prepare(uri: Uri) {
        busy = true
        button.isEnabled = false
        show("正在核对安装文件…")
        val expectedModule = moduleId
        val app = applicationContext
        worker.execute {
            var candidate: File? = null
            try {
                val folder = File(app.cacheDir, "omniflow_split_staging")
                require(folder.isDirectory || folder.mkdirs()) { "Cannot create staging" }
                val file = File.createTempFile("split-", ".apk", folder)
                candidate = file
                val sha = MessageDigest.getInstance("SHA-256")
                var length = 0L
                val source = app.contentResolver.openInputStream(uri)
                    ?: throw IllegalArgumentException("Unreadable APK")
                source.use { input ->
                    file.outputStream().use { output ->
                        val buffer = ByteArray(65536)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            require(count > 0 && length + count <= MAX_BYTES) { "Invalid APK length" }
                            output.write(buffer, 0, count)
                            sha.update(buffer, 0, count)
                            length += count
                        }
                    }
                }
                val metadata = ModuleSplitApkInspector.read(file)
                val fingerprint = sha.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
                val prepared = Selection(file, metadata, length, fingerprint)
                val verdict = ModuleSplitInstallPolicy.evaluate(expectedModule, hostSnapshot(app),
                    ModuleSplitInstallPolicy.Artifact(metadata.packageName, metadata.splitName,
                        metadata.versionCode, length, fingerprint))
                main.post {
                    busy = false
                    if (isFinishing || isDestroyed || moduleId != expectedModule) {
                        file.delete()
                        return@post
                    }
                    if (verdict != ModuleSplitInstallPolicy.Code.READY) {
                        file.delete()
                        button.isEnabled = ModuleInstallJournal.active(this) == null
                        show("文件不符合当前 Core 的安装要求：${verdict.name}。")
                        return@post
                    }
                    selection?.file?.delete()
                    selection = prepared
                    button.isEnabled = true
                    confirmInstall(prepared)
                }
            } catch (_: Exception) {
                candidate?.delete()
                main.post {
                    busy = false
                    if (!isFinishing && !isDestroyed) {
                        button.isEnabled = ModuleInstallJournal.active(this) == null
                        show("APK 读取或校验失败；未创建安装会话。")
                    }
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun hostSnapshot(context: Context): ModuleSplitInstallPolicy.Host {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        val version = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode
            else info.versionCode.toLong()
        return ModuleSplitInstallPolicy.Host(context.packageName, version,
            ModuleBuildProfile.isCoreOnlyHost(context),
            ModuleBuildProfile.builtInIds(context), info.splitNames?.toSet().orEmpty())
    }

