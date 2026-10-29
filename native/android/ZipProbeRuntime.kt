package dev.omniflow.omniflow

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import dalvik.system.DexClassLoader
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.jar.JarFile

/**
 * Import a signed ZIP/JAR from SAF, verify every payload entry against the
 * installed Core signer, then exercise the allowlisted module interface.
 *
 * ZIP code has the host app's privileges; this is NOT a sandbox. Never accept
 * unsigned files or third-party signing keys. No code is loaded at startup.
 */
object ZipProbeRuntime {
    data class Result(val code: String, val message: String)
    private class Rejected(val code: String, val detail: String? = null) : IOException(code)

    private const val PREFS = "omniflow_zip_probe_v1"
    private const val ACTIVE = "active"
    private const val PREVIOUS = "previous"
    private const val DIRECTORY = "omniflow_zip_probe"
    private val VERSION_FILE = Regex("[1-9][0-9]*-[0-9a-f]{64}\\.jar")

    /** Metadata only. Never treat a file name as evidence of valid loaded code. */
    fun registeredVersion(context: Context, moduleId: String = "z1_probe"): Long? {
        val active = preferences(context, moduleId)
            .getString(ACTIVE, null) ?: return null
        return if (VERSION_FILE.matches(active)) active.substringBefore('-').toLongOrNull() else null
    }

    /** Metadata only. Never blocks on the synchronized installation worker. */
    fun status(context: Context, moduleId: String = "z1_probe"): String {
        val active = preferences(context, moduleId)
            .getString(ACTIVE, null)
        return if (active != null && VERSION_FILE.matches(active))
            "已登记：$moduleId v${active.substringBefore('-')}（运行结果见上方）"
        else "尚未安装 $moduleId ZIP"
    }

    @Synchronized
    fun install(context: Context, source: Uri, moduleId: String = "z1_probe"): Result {
        if (source.scheme != "content") return Result("INVALID_SOURCE", "只允许系统文件选择器提供的文件")
        if (ModuleHostContractV1.needsSpecialSystemHost(moduleId) && Build.VERSION.SDK_INT < 28)
            return Result("ANDROID_API_UNSUPPORTED", "此模块需要 Android 9 或更新系统的固定组件宿主")
        if (!ModuleBuildProfile.isCoreOnlyHost(context))
            return Result("NOT_CORE_ONLY", "当前安装包不支持 ZIP 模块，请使用 Core 构建")
        val directory = directory(context, moduleId)
        val pending = File.createTempFile(".incoming-", ".jar", directory)
        var installedFile: File? = null
        var newFile = false
        var phase = "READING_ZIP"
        fun progress(code: String, message: String) {
            phase = code
            ZipProbeOperation.progress(context, code, message)
        }
        try {
            progress("READING_ZIP", "正在读取所选 ZIP；云端文件可能需要先下载。")
            val digest = MessageDigest.getInstance("SHA-256")
            val input = context.contentResolver.openInputStream(source)
                ?: throw Rejected("UNREADABLE_SOURCE")
            var bytes = 0L
            FileOutputStream(pending).use { output ->
                // Android 14+ dynamic code loading: mark read-only before writing,
                // while retaining the already-open file descriptor.
                if (!pending.setReadOnly()) throw Rejected("READ_ONLY_REQUIRED")
                input.use { stream ->
                    val buffer = ByteArray(32 * 1024)
                    while (true) {
                        val count = stream.read(buffer)
                        if (count < 0) break
                        if (count == 0) continue
                        bytes += count
                        if (bytes > ZipProbePolicy.MAX_ARCHIVE_BYTES)
                            throw Rejected("ARCHIVE_TOO_LARGE")
                        output.write(buffer, 0, count)
                        digest.update(buffer, 0, count)
                    }
                }
                output.fd.sync()
            }
            if (bytes == 0L) throw Rejected("EMPTY_ARCHIVE")
            val sha = digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
            progress("VERIFYING_SIGNATURE", "正在校验 ZIP 内容、Core 版本和签名。")
            val manifest = verifySignedJar(context, pending, moduleId)
            val filename = "${manifest.versionCode}-${sha}.jar"
            val prefs = preferences(context, moduleId)
            val active = prefs.getString(ACTIVE, null)
            val alreadyRegistered = active == filename
            if (active != null && VERSION_FILE.matches(active)) {
                val oldVersion = active.substringBefore('-').toLongOrNull() ?: 0L
                if (!alreadyRegistered && manifest.versionCode <= oldVersion)
                    throw Rejected("DOWNGRADE_NOT_ALLOWED")
            }
            val target = File(directory, filename)
            if (target.exists()) {
                if (!target.isFile || !target.canRead() || sha256(target) != sha)
                    throw Rejected("EXISTING_FILE_CONFLICT")
            } else {
                if (!pending.renameTo(target)) throw Rejected("ATOMIC_MOVE_FAILED")
                newFile = true
            }
            installedFile = target
            // Re-verify and load from the final read-only path, never from
            // external storage or a writable/stale temp file.
            verifySignedJar(context, target, moduleId)
            progress("LOADING_PROBE", "签名校验通过，正在加载 DEX 并运行 $moduleId 自检。")
            val verifiedEntry = probe(context, target, moduleId)
            if (ModuleHostContractV1.needsSpecialSystemHost(moduleId)) {
                val hosted = verifiedEntry as? ZipSystemHostedModuleEntrypointV1
                    ?: throw Rejected("HOST_NOT_READY")
                if (!hosted.hostReady(context)) throw Rejected("HOST_NOT_READY")
            }
            progress("REGISTERING", "自检通过，正在保存模块登记。")
            val registration = prefs.edit().putString(ACTIVE, filename)
            if (!alreadyRegistered) registration.putString(PREVIOUS, active)
            if (!registration.commit()) {
                // commit(false) may already change the in-memory registry. Keep the
                // verified target: deleting it could leave that registry dangling.
                return Result("REGISTRY_WRITE_FAILED", "自检通过，但登记保存结果不确定；已保留验证文件，请重启后验证登记版本。")
            }
            if (ModuleHostContractV1.needsSpecialSystemHost(moduleId) &&
                !ModuleSystemComponentSwitch.activateVerified(context, moduleId)) {
                return Result("HOST_ACTIVATION_FAILED",
                    "ZIP 已验签并登记，但系统组件尚不可用；请重新验证模块，原业务文件未变更。")
            }
            return if (alreadyRegistered) Result("ALREADY_INSTALLED", "已登记的同一 ZIP 在最终路径重新验证并自检通过。")
                else Result(if (moduleId in ModuleHostContractV1.genericIds) "MODULE_READY" else "PROBE_OK",
                    "安装成功：签名、完整性、动态加载和自检通过；模块：$moduleId。")
        } catch (error: Rejected) {
            if (newFile) installedFile?.delete()
            return Result(error.code,
                (error.detail ?: rejectionMessage(error.code)) + "；ZIP 未启用，原登记保持不变。")
        } catch (_: SecurityException) {
            if (newFile) installedFile?.delete()
            return if (phase == "READING_ZIP") Result("SOURCE_ACCESS_DENIED", "无权读取所选文件，请重新选择并授权；原登记保持不变。")
                else Result("SIGNATURE_INVALID", "ZIP 签名或内容校验失败，请重新下载与 Core 同签名的模块 ZIP；原登记保持不变。")
        } catch (_: Exception) {
            if (newFile) installedFile?.delete()
            return when (phase) {
                "READING_ZIP" -> Result("SOURCE_READ_FAILED", "文件未能读取完成，请下载到本机后重新选择；原登记保持不变。")
                "VERIFYING_SIGNATURE" -> Result("ARCHIVE_INVALID", "文件不是可验证的签名 ZIP 或清单无效；原登记保持不变。")
                "LOADING_PROBE" -> Result("PROBE_LOAD_FAILED", "ZIP 已验签，但 DEX 加载或自检失败；原登记保持不变。")
                else -> Result("INSTALL_FAILED", "模块登记未完成；请重新验证已登记版本。")
            }
        } catch (_: LinkageError) {
            if (newFile) installedFile?.delete()
            return Result("CODE_LINK_FAILED", "ZIP 代码不兼容；原版本保持不变")
        } finally {
            pending.delete()
        }
    }

    private fun rejectionMessage(code: String): String = when (code) {
        "SIGNER_MISMATCH", "UNKNOWN_CORE_SIGNER" -> "ZIP 签名与当前 Core 不匹配，请使用配套发行的模块包"
        "UNSIGNED_ARCHIVE" -> "ZIP 未签名，只接受与 Core 同签名的模块包"
        "WRONG_MODULE" -> "所选 ZIP 与当前安装入口不匹配"
        "UNSUPPORTED_MODULE" -> "此模块尚无可用的 ZIP 宿主，请核对 Core 的支持范围"
        "DOWNGRADE_NOT_ALLOWED" -> "拒绝同版本不同内容或降级包，请使用更高版本或回退按钮"
        "ARCHIVE_TOO_LARGE", "ZIP_BOMB" -> "ZIP 超出允许的大小限制"
        "EMPTY_ARCHIVE", "EMPTY_CONTENT" -> "ZIP 或必需文件为空，请重新下载"
        "UNREADABLE_SOURCE" -> "文件选择器提供的文件无法读取，请下载到本机再选择"
        "BAD_PROBE_INTERFACE", "PROBE_SELF_TEST_FAILED" -> "模块接口或自检返回值不符合协议"
        "EXISTING_FILE_CONFLICT" -> "已有模块文件与登记内容冲突，请保留当前状态并检查安装包"
        "READ_ONLY_REQUIRED", "UNSAFE_CODE_FILE" -> "无法建立只读的私有代码文件，拒绝加载"
        "REGISTRY_WRITE_FAILED" -> "模块登记写入失败"
        "HOST_NOT_READY" -> "该模块尚未通过 Android 系统宿主资源和生命周期验证，请勿安装未完成的 ZIP"
        else -> "ZIP 未通过安全或兼容性检查（$code）"
    }

    /** Explicit user action only. Failing a check does not execute the file. */
    @Synchronized
    fun verifyActive(context: Context, moduleId: String = "z1_probe"): Result {
        val prefs = preferences(context, moduleId)
        val active = prefs.getString(ACTIVE, null)
        if (active == null || !VERSION_FILE.matches(active))
            return Result("NOT_INSTALLED", "尚未登记 ZIP 模块")
        return try {
            checkFileAndProbe(context, active, moduleId)
            if (ModuleHostContractV1.needsSpecialSystemHost(moduleId) &&
                !ModuleSystemComponentSwitch.activateVerified(context, moduleId))
                Result("HOST_ACTIVATION_FAILED", "签名有效，但 Android 系统组件未能启用")
            else Result("PROBE_OK", "已安装 ZIP 验签并运行自检成功")
        } catch (_: Exception) {
            restorePrevious(context, moduleId)
        } catch (_: LinkageError) {
            restorePrevious(context, moduleId)
        }
    }

    /** Restore only a previously signed, re-verified version. */
    private fun restorePrevious(context: Context, moduleId: String = "z1_probe"): Result {
        val prefs = preferences(context, moduleId)
        val previous = prefs.getString(PREVIOUS, null)
        if (previous == null || !VERSION_FILE.matches(previous))
            return Result("PROBE_FAILED", "当前 ZIP 无法加载；没有可用旧版本")
        return try {
            checkFileAndProbe(context, previous, moduleId)
            if (!prefs.edit().putString(ACTIVE, previous).remove(PREVIOUS).commit())
                Result("REGISTRY_WRITE_FAILED", "回退记录未持久化，请勿加载模块")
            else if (ModuleHostContractV1.needsSpecialSystemHost(moduleId) &&
                !ModuleSystemComponentSwitch.activateVerified(context, moduleId))
                Result("HOST_ACTIVATION_FAILED", "已回退登记，但系统组件未能激活")
            else Result("ROLLED_BACK", "已恢复上一份通过签名和代码自检的版本")
        } catch (_: Exception) {
            Result("PROBE_FAILED", "当前 ZIP 和上一版本均无法通过验证")
        } catch (_: LinkageError) {
            Result("PROBE_FAILED", "当前 ZIP 和上一版本的代码均不兼容")
        }
    }

    /** User-triggered rollback; signed code is checked before changing state. */
    @Synchronized
    fun rollback(context: Context, moduleId: String = "z1_probe"): Result {
        val prefs = preferences(context, moduleId)
        val previous = prefs.getString(PREVIOUS, null)
        if (previous == null || !VERSION_FILE.matches(previous))
            return Result("NO_PREVIOUS_VERSION", "没有可回退的旧版本")
        return try {
            checkFileAndProbe(context, previous, moduleId)
            if (!prefs.edit().putString(ACTIVE, previous).remove(PREVIOUS).commit())
                Result("REGISTRY_WRITE_FAILED", "回退记录保存失败")
            else if (ModuleHostContractV1.needsSpecialSystemHost(moduleId) &&
                !ModuleSystemComponentSwitch.activateVerified(context, moduleId))
                Result("HOST_ACTIVATION_FAILED", "已回退登记，但系统组件未能激活")
            else Result("ROLLED_BACK", "已回退并核验上一份 ZIP")
        } catch (_: Exception) {
            Result("ROLLBACK_REJECTED", "旧版本不可信或无法加载；当前版本未改变")
        } catch (_: LinkageError) {
            Result("ROLLBACK_REJECTED", "旧版本不兼容；当前版本未改变")
        }
    }

    private fun checkFileAndProbe(context: Context, name: String, moduleId: String): ZipProbeEntrypoint {
        if (!VERSION_FILE.matches(name)) throw Rejected("UNSAFE_VERSION_PATH")
        val target = File(directory(context, moduleId), name)
        if (!target.isFile || !target.canRead() || target.canWrite())
            throw Rejected("INVALID_CODE_FILE")
        val expected = name.substringAfter('-').removeSuffix(".jar")
        if (sha256(target) != expected) throw Rejected("CODE_TAMPERED")
        verifySignedJar(context, target, moduleId)
        return probe(context, target, moduleId)
    }

    private fun probe(context: Context, signedJar: File, moduleId: String): ZipProbeEntrypoint {
        val optimized = File(context.codeCacheDir, "omniflow_zip_dex")
        if (!optimized.isDirectory && !optimized.mkdirs()) throw Rejected("NO_CODE_CACHE")
        // Core ABI stays parent-first. Browser's HTTP libraries are private:
        // Flutter may include a different Okio version in the base APK.
        val loader = object : DexClassLoader(signedJar.absolutePath, optimized.absolutePath,
            null, ZipProbeEntrypoint::class.java.classLoader) {
            @Synchronized
            override fun loadClass(name: String, resolve: Boolean): Class<*> {
                if (!ZipProbePolicy.isPrivateDependency(moduleId, name)) return super.loadClass(name, resolve)
                val type = findLoadedClass(name) ?: findClass(name)
                if (resolve) resolveClass(type)
                return type
            }
            override fun getResource(name: String): java.net.URL? =
                if (moduleId in setOf("browser", "media", "rss", "ai") &&
                    name == "okhttp3/internal/publicsuffix/publicsuffixes.gz")
                    findResource(name) else super.getResource(name)
        }
        val implementation = loader.loadClass(ZipProbePolicy.entryClass(moduleId))
            .getDeclaredConstructor().newInstance()
        val entry = implementation as? ZipProbeEntrypoint ?: throw Rejected("BAD_PROBE_INTERFACE")
        if (moduleId == "browser" && entry !is ZipBrowserEntrypoint)
            throw Rejected("BAD_BROWSER_INTERFACE")
        if (moduleId in ModuleHostContractV1.moduleIds - "browser") {
            val signed = entry as? ZipSignedModuleEntrypointV1
                ?: throw Rejected("BAD_HOST_INTERFACE")
            if (signed.moduleId != moduleId) throw Rejected("WRONG_MODULE")
            if (moduleId in ModuleHostContractV1.genericIds &&
                entry !is ZipHostedModuleEntrypointV1) throw Rejected("BAD_HOST_INTERFACE")
            if (moduleId == "media" && entry !is ZipMediaEntrypoint)
                throw Rejected("BAD_MEDIA_INTERFACE")
        }
        if (entry.selfTest() != ZipProbePolicy.expectedReply(moduleId))
            throw Rejected("PROBE_SELF_TEST_FAILED")
        return entry
    }

    private fun verifySignedJar(context: Context, signedJar: File, moduleId: String): ZipProbeManifest {
        if (!signedJar.isFile || signedJar.length() !in 1..ZipProbePolicy.MAX_ARCHIVE_BYTES ||
            signedJar.canWrite()) throw Rejected("UNSAFE_CODE_FILE")
        val coreSigner = coreSigningCertificate(context)
        var manifest: ByteArray? = null
        JarFile(signedJar, true).use { jar ->
            val list = mutableListOf<Pair<String, Boolean>>()
            val entries = jar.entries()
            while (entries.hasMoreElements()) {
                if (list.size >= ZipProbePolicy.MAX_ENTRIES) throw Rejected("TOO_MANY_ENTRIES")
                val item = entries.nextElement()
                list.add(item.name to item.isDirectory)
            }
            ZipProbePolicy.validateEntries(list)?.let { throw Rejected(it) }
            var total = 0L
            for ((name, isDirectory) in list) {
                if (isDirectory) continue
                val entry = jar.getJarEntry(name) ?: throw Rejected("MISSING_ENTRY")
                val limit = when {
                    name == "module.json" -> ZipProbePolicy.MAX_MANIFEST_BYTES.toLong()
                    name == "classes.dex" -> ZipProbePolicy.MAX_ARCHIVE_BYTES
                    name.startsWith("assets/") -> ZipProbePolicy.MAX_RESOURCE_ENTRY_BYTES
                    else -> 64L * 1024
                }
                var count = 0L
                val output = if (name == "module.json") ByteArrayOutputStream() else null
                jar.getInputStream(entry).use { input ->
                    val buffer = ByteArray(8192)
                    while (true) {
                        val got = input.read(buffer)
                        if (got < 0) break
                        count += got
                        total += got
                        if (count > limit || total > ZipProbePolicy.MAX_UNCOMPRESSED_BYTES)
                            throw Rejected("ZIP_BOMB")
                        output?.write(buffer, 0, got)
                    }
                }
                if (!name.startsWith("META-INF/")) {
                    if (count == 0L) throw Rejected("EMPTY_CONTENT")
                    // Java JarFile verifies the digest while an entry is fully
                    // consumed. Compare its signer to Core's installed APK cert.
                    val signers = entry.codeSigners
                    if (signers == null || signers.size != 1 ||
                        signers[0].signerCertPath.certificates.firstOrNull()
                            ?.encoded?.contentEquals(coreSigner) != true)
                        throw Rejected("SIGNER_MISMATCH")
                }
                if (name == "module.json") manifest = output!!.toByteArray()
            }
        }
        val bytes = manifest ?: throw Rejected("MISSING_MANIFEST")
        val raw = JSONObject(bytes.toString(Charsets.UTF_8))
        val expected = setOf("schemaVersion", "id", "versionCode",
            "minCoreVersionCode", "interfaceVersion", "entryClass")
        val keys = raw.keys().asSequence().toSet()
        if (keys != expected) throw Rejected("UNKNOWN_MANIFEST_FIELD")
        fun number(name: String): Long {
            val value = raw.get(name)
            if (value !is Number) throw Rejected("INVALID_MANIFEST_FIELD")
            // Reject 1.5, 1.0, scientific notation and overflow rather than
            // silently truncating JSON numbers to a compatible Core version.
            return value.toString().toLongOrNull()
                ?: throw Rejected("INVALID_MANIFEST_FIELD")
        }
        fun int(name: String): Int {
            val value = number(name)
            return value.toInt().takeIf { it.toLong() == value }
                ?: throw Rejected("INVALID_MANIFEST_FIELD")
        }
        fun long(name: String): Long = number(name)
        val contract = ZipProbeManifest(int("schemaVersion"), raw.getString("id"),
            long("versionCode"), long("minCoreVersionCode"),
            int("interfaceVersion"), raw.getString("entryClass"))
        val pm = context.packageManager
        @Suppress("DEPRECATION")
        val info = pm.getPackageInfo(context.packageName, 0)
        @Suppress("DEPRECATION")
        val currentVersion = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode
            else info.versionCode.toLong()
        ZipProbePolicy.validateManifest(contract, currentVersion)?.let { code ->
            if (code == "INCOMPATIBLE_CORE") {
                throw Rejected(code,
                    "当前 Core versionCode=$currentVersion，ZIP 要求最低 versionCode=${contract.minCoreVersionCode}")
            }
            throw Rejected(code)
        }
        if (contract.id != moduleId) throw Rejected("WRONG_MODULE")
        return contract
    }

    @Suppress("DEPRECATION")
    private fun coreSigningCertificate(context: Context): ByteArray {
        val flag = if (Build.VERSION.SDK_INT >= 28)
            PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val info = context.packageManager.getPackageInfo(context.packageName, flag)
        val signatures = if (Build.VERSION.SDK_INT >= 28)
            info.signingInfo?.apkContentsSigners else info.signatures
        if (signatures == null || signatures.size != 1)
            throw Rejected("UNKNOWN_CORE_SIGNER")
        return signatures[0].toByteArray()
    }

    private fun directory(context: Context, moduleId: String = "z1_probe"): File =
        File(context.noBackupFilesDir, if (moduleId == "z1_probe") DIRECTORY else "${DIRECTORY}_${checkedId(moduleId)}").also {
            if (!it.isDirectory && !it.mkdirs()) throw Rejected("NO_PRIVATE_STORAGE")
        }

    private fun checkedId(id: String): String {
        require(id == "z1_probe" || id in ModuleHostContractV1.moduleIds) {
            "UNSUPPORTED_MODULE"
        }
        return id
    }
    private fun preferences(context: Context, id: String) = context.getSharedPreferences(
        if (checkedId(id) == "z1_probe") PREFS else "${PREFS}_$id", Context.MODE_PRIVATE)

    @Synchronized
    fun loadBrowser(context: Context): ZipBrowserEntrypoint {
        val name = preferences(context, "browser").getString(ACTIVE, null)
            ?: throw Rejected("NOT_INSTALLED")
        return checkFileAndProbe(context, name, "browser") as? ZipBrowserEntrypoint
            ?: throw Rejected("BAD_BROWSER_INTERFACE")
    }

    /**
     * Generic host loading is separate from the Browser and Z1 interfaces.
     * Every Activity/Service invocation reopens the final read-only ZIP,
     * verifies SHA-256, checks all signed entries and executes the fixed ABI
     * self-test before returning an entry. No dynamic class name is accepted
     * from an Intent or catalog.
     */
    @Synchronized
    fun loadHostedModule(context: Context, moduleId: String): ZipHostedModuleEntrypointV1 {
        require(moduleId in ModuleHostContractV1.genericIds) { "UNSUPPORTED_MODULE" }
        val name = preferences(context, moduleId).getString(ACTIVE, null)
            ?: throw Rejected("NOT_INSTALLED")
        return checkFileAndProbe(context, name, moduleId) as? ZipHostedModuleEntrypointV1
            ?: throw Rejected("BAD_HOST_INTERFACE")
    }

    /**
     * A signed ZIP must explicitly satisfy the stable host readiness ABI
     * before the predeclared system components are ever enabled. Verification
     * still runs again for every component instantiation.
     */
    @Synchronized
    fun verifiedSystemHostReady(context: Context, moduleId: String): Boolean {
        if (Build.VERSION.SDK_INT < 28 ||
            !ModuleHostContractV1.needsSpecialSystemHost(moduleId)) return false
        val name = preferences(context, moduleId).getString(ACTIVE, null)
            ?: return false
        val entry = checkFileAndProbe(context, name, moduleId)
        return (entry as? ZipSystemHostedModuleEntrypointV1)?.hostReady(context) == true
    }

    /**
     * Android API 28+ factory asks for an EXACT Core allowlisted system class.
     * No Activity, Service or Receiver class name comes from a downloaded ZIP
     * or an incoming Intent. The module archive is verified on each creation.
     */
    @Synchronized
    fun loadSystemComponent(context: Context, className: String): Class<*> {
        if (Build.VERSION.SDK_INT < 28) throw Rejected("ANDROID_API_UNSUPPORTED")
        val owner = ModuleHostContractV1.systemOwner(className)
            ?: throw Rejected("UNSUPPORTED_SYSTEM_COMPONENT")
        if (!ModuleBuildProfile.isCoreOnlyHost(context) ||
            ZipProbeRuntime.registeredVersion(context, owner) == null)
            throw Rejected("MODULE_NOT_INSTALLED")
        val name = preferences(context, owner).getString(ACTIVE, null)
            ?: throw Rejected("NOT_INSTALLED")
        val entry = checkFileAndProbe(context, name, owner)
        return entry.javaClass.classLoader?.loadClass(className)
            ?: throw Rejected("BAD_COMPONENT_CLASSLOADER")
    }

    private fun sha256(file: File): String {
        val sha = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { stream ->
            val buffer = ByteArray(32 * 1024)
            while (true) {
                val n = stream.read(buffer)
                if (n < 0) break
                sha.update(buffer, 0, n)
            }
        }
        return sha.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}
