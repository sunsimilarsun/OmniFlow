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

    private fun confirmInstall(prepared: Selection) {
        AlertDialog.Builder(this)
            .setTitle("确认安装 ${ModuleCatalog.find(moduleId)?.title ?: moduleId}")
            .setMessage("模块：$moduleId\n大小：${prepared.bytes / 1024} KiB\n" +
                "SHA-256：${prepared.hash.take(16)}…\n\n" +
                "系统还将核验 APK 的真实签名、版本和包名。" +
                "此操作可能需要系统授权并重新启动 OmniFlow。")
            .setNegativeButton("取消") { _, _ ->
                prepared.file.delete()
                selection = null
                show("已取消，未执行安装。")
            }
            .setPositiveButton("交给系统安装") { _, _ ->
                if (Build.VERSION.SDK_INT >= 26 && !packageManager.canRequestPackageInstalls()) {
                    AlertDialog.Builder(this).setTitle("需要允许此来源安装")
                        .setMessage("请在 Android 设置中允许 OmniFlow 安装应用。" +
                            "授权后重新选择 APK；不会绕过系统权限。")
                        .setNegativeButton("取消", null)
                        .setPositiveButton("打开系统设置") { _, _ ->
                            try {
                                startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                    Uri.parse("package:$packageName")))
                            } catch (_: Exception) { show("无法打开系统安装权限设置。") }
                        }.show()
                    prepared.file.delete()
                    selection = null
                } else install(prepared)
            }.show()
    }

    private fun install(prepared: Selection) {
        if (busy || ModuleInstallJournal.active(this) != null) return
        busy = true
        button.isEnabled = false
        show("正在向 Android 安装会话提交 APK；尚未安装成功…")
        val context = applicationContext
        val id = moduleId
        worker.execute {
            var sessionId: Int? = null
            var committed = false
            try {
                val before = hostSnapshot(context)
                val artifact = ModuleSplitInstallPolicy.Artifact(prepared.identity.packageName,
                    prepared.identity.splitName, prepared.identity.versionCode,
                    prepared.bytes, prepared.hash)
                require(ModuleSplitInstallPolicy.evaluate(id, before, artifact) ==
                    ModuleSplitInstallPolicy.Code.READY) { "State changed before installation" }
                val installer = context.packageManager.packageInstaller
                val params = PackageInstaller.SessionParams(
                    PackageInstaller.SessionParams.MODE_INHERIT_EXISTING).apply {
                    setAppPackageName(context.packageName)
                    setSize(prepared.bytes)
                    if (Build.VERSION.SDK_INT >= 31)
                        setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
                }
                sessionId = installer.createSession(params)
                val token = UUID.randomUUID().toString()
                check(ModuleInstallJournal.begin(context, id, sessionId, token)) {
                    "Unable to persist pending install"
                }
                val callbackIntent = Intent(context, ModuleInstallActivity::class.java).apply {
                    action = ACTION_RESULT
                    addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_NEW_TASK)
                    putExtra(EXTRA_MODULE_ID, id)
                    putExtra(EXTRA_SESSION, sessionId)
                    putExtra(EXTRA_TOKEN, token)
                }
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                    (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                val sender = PendingIntent.getActivity(context, sessionId, callbackIntent, flags)
                installer.openSession(sessionId).use { session ->
                    val digest = MessageDigest.getInstance("SHA-256")
                    var written = 0L
                    session.openWrite("$id.apk", 0, prepared.bytes).use { output ->
                        prepared.file.inputStream().use { input ->
                            val buffer = ByteArray(65536)
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                written += count
                                check(written <= prepared.bytes) { "APK file changed" }
                                digest.update(buffer, 0, count)
                                output.write(buffer, 0, count)
                            }
                        }
                        session.fsync(output)
                    }
                    check(written == prepared.bytes &&
                        digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) } ==
                            prepared.hash) { "APK file changed after validation" }
                    session.commit(sender.intentSender)
                    committed = true
                }
                main.post {
                    if (!isDestroyed) show("等待系统确认安装；尚不能显示模块已安装。")
                }
            } catch (_: Exception) {
                if (!committed) {
                    sessionId?.let { runCatching {
                        context.packageManager.packageInstaller.abandonSession(it)
                    } }
                    ModuleInstallJournal.clear(context, id, sessionId)
                }
                main.post {
                    busy = false
                    if (!isDestroyed) {
                        button.isEnabled = true
                        show("安装会话提交失败，未确认安装成功。")
                    }
                }
            } finally {
                prepared.file.delete()
                main.post { selection = null }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun handleStatus(value: Intent) {
        val id = value.getStringExtra(EXTRA_MODULE_ID).orEmpty()
        val sessionId = value.getIntExtra(EXTRA_SESSION, -1)
        val token = value.getStringExtra(EXTRA_TOKEN).orEmpty()
        if (!ModuleInstallJournal.matches(this, id, sessionId, token)) {
            show("无法核验安装回执，模块状态未更改。")
            button.isEnabled = false
            return
        }
        moduleId = id
        when (value.getIntExtra(PackageInstaller.EXTRA_STATUS, -100)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                show("需要 Android 系统安装确认；仍未安装成功。")
                val confirmation = if (Build.VERSION.SDK_INT >= 33)
                    value.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                    else value.getParcelableExtra(Intent.EXTRA_INTENT)
                if (confirmation != null) {
                    try { startActivity(confirmation) }
                    catch (_: Exception) { show("无法打开系统确认界面，请重新从模块中心检查状态。") }
                }
            }
            PackageInstaller.STATUS_SUCCESS -> {
                ModuleBuildProfile.invalidate()
                val installed = runCatching {
                    id in ModuleBuildProfile.installedIds(this)
                }.getOrDefault(false)
                ModuleInstallJournal.clear(this, id, sessionId)
                show(if (installed) "Android 已确认安装模块 $id。请返回模块中心刷新。"
                    else "系统报告安装成功，但未检测到模块；请重新启动后核对。")
                button.isEnabled = !installed
            }
            else -> {
                ModuleInstallJournal.clear(this, id, sessionId)
                show("Android 安装失败或被取消，状态码：" +
                    value.getIntExtra(PackageInstaller.EXTRA_STATUS, -100))
                button.isEnabled = true
            }
        }
    }

    private fun reviewPending() {
        ModuleBuildProfile.invalidate()
        val pending = ModuleInstallJournal.active(this)
        if (pending == null) {
            show("没有进行中的模块安装。")
            button.isEnabled = moduleId.isNotEmpty() && ModuleBuildProfile.isCoreOnlyHost(this)
            return
        }
        if (pending.moduleId in ModuleBuildProfile.installedIds(this)) {
            ModuleInstallJournal.clear(this, pending.moduleId, pending.sessionId)
            show("系统已安装模块 ${pending.moduleId}；请返回模块中心刷新。")
            return
        }
        val session = runCatching { packageManager.packageInstaller.getSessionInfo(pending.sessionId) }
            .getOrNull()
        if (session != null) {
            show("安装会话仍由 Android 管理；请完成系统安装确认。")
            return
        }
        AlertDialog.Builder(this)
            .setTitle("未找到系统安装会话")
            .setMessage("该模块尚未在系统安装列表中出现，也找不到对应安装会话。" +
                "可以清理本地等待记录后重新选择文件；不会自动重试安装。")
            .setNegativeButton("保留记录", null)
            .setPositiveButton("清理本地记录") { _, _ ->
                ModuleInstallJournal.clear(this, pending.moduleId, pending.sessionId)
                button.isEnabled = moduleId.isNotEmpty() && ModuleBuildProfile.isCoreOnlyHost(this)
                show("已清理本地等待状态。请重新选择文件并明确确认安装。")
            }.show()
    }

    private fun show(message: String) { text.text = message }
    override fun onDestroy() {
        selection?.file?.delete()
        worker.shutdownNow()
        super.onDestroy()
    }
}

/** One durable in-flight session. Never replay a sealed installer session. */
internal object ModuleInstallJournal {
    private const val FILE = "omniflow_module_installer_v1"
    private const val KEY = "pending"
    data class Pending(val moduleId: String, val sessionId: Int, val token: String)

    @Synchronized fun active(context: Context): Pending? {
        val raw = context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(KEY, null)
            ?: return null
        return try {
            val json = JSONObject(raw)
            Pending(json.getString("moduleId"), json.getInt("sessionId"), json.getString("token"))
        } catch (_: Exception) { Pending("unknown", -1, "invalid") }
    }

    @Synchronized fun begin(context: Context, moduleId: String, sessionId: Int, token: String): Boolean {
        if (active(context) != null || ModuleCatalog.find(moduleId) == null || sessionId < 0 ||
            token.length !in 16..96) return false
        val json = JSONObject().put("moduleId", moduleId).put("sessionId", sessionId)
            .put("token", token)
        return context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putString(KEY, json.toString()).commit()
    }

    fun matches(context: Context, moduleId: String, sessionId: Int, token: String): Boolean =
        active(context) == Pending(moduleId, sessionId, token)

    @Synchronized fun clear(context: Context, moduleId: String, sessionId: Int?) {
        val current = active(context) ?: return
        if (current.moduleId == moduleId && current.sessionId == sessionId)
            context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().remove(KEY).commit()
    }
}
