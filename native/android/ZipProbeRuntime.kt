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
import java.io.InterruptedIOException
import java.security.MessageDigest
import java.util.jar.JarFile
import java.util.concurrent.ConcurrentHashMap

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
    private val mutationLocks = ConcurrentHashMap<String, Any>()
    private val loaderLocks = ConcurrentHashMap<String, Any>()
    private data class LoaderRecord(val identity: String, val loader: ClassLoader)
    private val loaders = ConcurrentHashMap<String, LoaderRecord>()
    data class VerifiedProvider(val registration: String, val entry: ZipModuleProviderEntrypointV1)

    private fun storageIdentity(context: Context, moduleId: String): String =
        "${context.applicationInfo.uid}:${context.packageName}:${context.noBackupFilesDir.absolutePath}:${checkedId(moduleId)}"

    /** Metadata-only identity used to reject an update between validation and dispatch. */
    fun registrationIdentity(context: Context, moduleId: String): String? =
        preferences(context, moduleId).getString(ACTIVE, null)?.takeIf { VERSION_FILE.matches(it) }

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

    fun install(context: Context, source: Uri, moduleId: String = "z1_probe"): Result =
        synchronized(mutationLocks.getOrPut(storageIdentity(context, moduleId)) { Any() }) {
            installLocked(context, source, moduleId)
        }

    private fun installLocked(context: Context, source: Uri, moduleId: String): Result {
        if (source.scheme != "content") return Result("INVALID_SOURCE", "只允许系统文件选择器提供的文件")
        if (ModuleHostContractV1.needsSpecialSystemHost(moduleId) && Build.VERSION.SDK_INT < 28)
            return Result("ANDROID_API_UNSUPPORTED", "此模块需要 Android 9 或更新系统的固定组件宿主")
        if (!ModuleBuildProfile.isCoreOnlyHost(context))
            return Result("NOT_CORE_ONLY", "当前安装包不支持 ZIP 模块，请使用 Core 构建")
        homeMutationRejection(context, moduleId, allowFreshInstall = true)?.let { return it }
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
                        checkInterrupted()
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
            val verifiedManifest = verifySignedJar(context, target, moduleId)
            progress("LOADING_PROBE", "签名校验通过，正在加载 DEX 并运行 $moduleId 自检。")
            val verifiedEntry = probe(context, target, moduleId, verifiedManifest)
            if (ModuleHostContractV1.needsSpecialSystemHost(moduleId)) {
                val hosted = verifiedEntry as? ZipSystemHostedModuleEntrypointV1
                    ?: throw Rejected("HOST_NOT_READY")
                if (!hosted.hostReady(context)) throw Rejected("HOST_NOT_READY")
            }
            progress("REGISTERING", "自检通过，正在保存模块登记。")
            prepareHomeCodeMutation(context, moduleId, allowFreshInstall = true)?.let {
                throw Rejected(it.code, it.message)
            }
            val registration = prefs.edit().putString(ACTIVE, filename)
            if (!alreadyRegistered) registration.putString(PREVIOUS, active)
            if (!runCatching { registration.commit() }.getOrDefault(false)) {
                // commit(false) may already change the in-memory registry. Keep the
                // verified target: deleting it could leave that registry dangling.
                notifyRegistration(moduleId)
                return Result("REGISTRY_WRITE_FAILED", "自检通过，但登记保存结果不确定；已保留验证文件，请重启后验证登记版本。")
            }
            // Explicit installation work only, never a startup directory scan.
            pruneCode(directory, setOfNotNull(prefs.getString(ACTIVE, null), prefs.getString(PREVIOUS, null)))
            if (ModuleHostContractV1.needsSpecialSystemHost(moduleId) &&
                !ModuleSystemComponentSwitch.activateVerified(context, moduleId)) {
                notifyRegistration(moduleId)
                return Result("HOST_ACTIVATION_FAILED",
                    "ZIP 已验签并登记，但系统组件尚不可用；请重新验证模块，原业务文件未变更。")
            }
            notifyRegistration(moduleId)
            if (moduleId != "z1_probe" && !ModulePreferences.isRequestedEnabled(context, moduleId))
                return Result("MODULE_REGISTERED_DISABLED", "ZIP 已验签、自检并登记；模块保持停用。")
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
    fun verifyActive(context: Context, moduleId: String = "z1_probe"): Result =
        synchronized(mutationLocks.getOrPut(storageIdentity(context, moduleId)) { Any() }) {
            verifyActiveLocked(context, moduleId)
        }

    private fun verifyActiveLocked(context: Context, moduleId: String): Result {
        val prefs = preferences(context, moduleId)
        val active = prefs.getString(ACTIVE, null)
        if (active == null || !VERSION_FILE.matches(active))
            return Result("NOT_INSTALLED", "尚未登记 ZIP 模块")
        return try {
            checkFileAndProbe(context, active, moduleId)
            if (ModuleHostContractV1.needsSpecialSystemHost(moduleId) &&
                !ModuleSystemComponentSwitch.activateVerified(context, moduleId))
                Result("HOST_ACTIVATION_FAILED", "签名有效，但 Android 系统组件未能启用")
            else if (moduleId != "z1_probe" && !ModulePreferences.isRequestedEnabled(context, moduleId))
                Result("MODULE_REGISTERED_DISABLED", "已登记 ZIP 验签和自检通过；模块保持停用。")
            else Result("PROBE_OK", "已安装 ZIP 验签并运行自检成功")
        } catch (_: Exception) {
            restorePrevious(context, moduleId)
        } catch (_: LinkageError) {
            restorePrevious(context, moduleId)
        }
    }

    /** Restore only a previously signed, re-verified version. */
    private fun restorePrevious(context: Context, moduleId: String = "z1_probe"): Result {
        homeMutationRejection(context, moduleId)?.let { return it }
        val prefs = preferences(context, moduleId)
        val previous = prefs.getString(PREVIOUS, null)
        if (previous == null || !VERSION_FILE.matches(previous)) {
            markUnavailable(context, moduleId)
            return Result("PROBE_FAILED", "当前 ZIP 无法加载；没有可用旧版本")
        }
        return try {
            checkFileAndProbe(context, previous, moduleId)
            prepareHomeCodeMutation(context, moduleId)?.let { return it }
            val saved = runCatching { prefs.edit().putString(ACTIVE, previous).remove(PREVIOUS).commit() }.getOrDefault(false)
            notifyRegistration(moduleId)
            if (saved) pruneCode(directory(context, moduleId), setOf(previous))
            if (!saved)
                Result("REGISTRY_WRITE_FAILED", "回退记录未持久化，请勿加载模块")
            else if (ModuleHostContractV1.needsSpecialSystemHost(moduleId) &&
                !ModuleSystemComponentSwitch.activateVerified(context, moduleId))
                Result("HOST_ACTIVATION_FAILED", "已回退登记，但系统组件未能激活")
            else Result("ROLLED_BACK", "已恢复上一份通过签名和代码自检的版本" + disabledSuffix(context, moduleId))
        } catch (_: Exception) {
            markUnavailable(context, moduleId)
            Result("PROBE_FAILED", "当前 ZIP 和上一版本均无法通过验证")
        } catch (_: LinkageError) {
            markUnavailable(context, moduleId)
            Result("PROBE_FAILED", "当前 ZIP 和上一版本的代码均不兼容")
        }
    }

    /** User-triggered rollback; signed code is checked before changing state. */
    fun rollback(context: Context, moduleId: String = "z1_probe"): Result =
        synchronized(mutationLocks.getOrPut(storageIdentity(context, moduleId)) { Any() }) {
            rollbackLocked(context, moduleId)
        }

    private fun rollbackLocked(context: Context, moduleId: String): Result {
        homeMutationRejection(context, moduleId)?.let { return it }
        val prefs = preferences(context, moduleId)
        val previous = prefs.getString(PREVIOUS, null)
        if (previous == null || !VERSION_FILE.matches(previous))
            return Result("NO_PREVIOUS_VERSION", "没有可回退的旧版本")
        return try {
            checkFileAndProbe(context, previous, moduleId)
            prepareHomeCodeMutation(context, moduleId)?.let { return it }
            val saved = runCatching { prefs.edit().putString(ACTIVE, previous).remove(PREVIOUS).commit() }.getOrDefault(false)
            notifyRegistration(moduleId)
            if (saved) pruneCode(directory(context, moduleId), setOf(previous))
            if (!saved)
                Result("REGISTRY_WRITE_FAILED", "回退记录保存失败")
            else if (ModuleHostContractV1.needsSpecialSystemHost(moduleId) &&
                !ModuleSystemComponentSwitch.activateVerified(context, moduleId))
                Result("HOST_ACTIVATION_FAILED", "已回退登记，但系统组件未能激活")
            else Result("ROLLED_BACK", "已回退并核验上一份 ZIP" + disabledSuffix(context, moduleId))
        } catch (_: Exception) {
            Result("ROLLBACK_REJECTED", "旧版本不可信或无法加载；当前版本未改变")
        } catch (_: LinkageError) {
            Result("ROLLBACK_REJECTED", "旧版本不兼容；当前版本未改变")
        }
    }

    private fun disabledSuffix(context: Context, moduleId: String): String =
        if (moduleId != "z1_probe" && !ModulePreferences.isRequestedEnabled(context, moduleId))
            "；模块保持停用。" else "。"

    /** Removes executable ZIP state only. The module's business files and user toggle remain. */
    fun uninstall(context: Context, moduleId: String): Result {
        if (!ModuleBuildProfile.isCoreOnlyHost(context))
            return Result("NOT_CORE_ONLY", "内置模块不能通过 ZIP 卸载，请使用 Core 构建。")
        if (moduleId != "z1_probe" && moduleId !in ModuleHostContractV1.moduleIds)
            return Result("UNSUPPORTED_MODULE", "未知模块，未删除任何文件。")
        return synchronized(mutationLocks.getOrPut(storageIdentity(context, moduleId)) { Any() }) {
            homeMutationRejection(context, moduleId)?.let { return@synchronized it }
            prepareHomeCodeMutation(context, moduleId)?.let { return@synchronized it }
            val prefs = preferences(context, moduleId)
            val directory = File(context.noBackupFilesDir,
                if (moduleId == "z1_probe") DIRECTORY else "${DIRECTORY}_$moduleId")
            removeRegisteredCode(directory, {
                prefs.edit().remove(ACTIVE).remove(PREVIOUS).commit()
            }) {
                val storage = storageIdentity(context, moduleId)
                loaders[moduleId]?.takeIf { it.identity.startsWith("$storage:") }?.let {
                    loaders.remove(moduleId, it)
                }
                val disabled = runCatching {
                    if (moduleId != "home" && ModuleHostContractV1.needsSpecialSystemHost(moduleId))
                        ModuleSystemComponentSwitch.deactivate(context, moduleId)
                }.isSuccess
                notifyRegistration(moduleId)
                disabled
            }
        }
    }

    private fun homeMutationRejection(context: Context, moduleId: String, allowFreshInstall: Boolean = false): Result? {
        val fresh = allowFreshInstall && moduleId == "home" && preferences(context, moduleId).let {
            !it.contains(ACTIVE) && !it.contains(PREVIOUS)
        }
        return HomeModuleMutationGuard.rejection(context, moduleId, fresh)?.let { Result(it.code, it.explanation) }
    }

    /** Deactivate before changing registration or pruning code, not after commit.
     * A second role check can reject a newly selected default without changing
     * the old registration. Once disabled, this component is not a HOME candidate.
     */
    private fun prepareHomeCodeMutation(context: Context, moduleId: String, allowFreshInstall: Boolean = false): Result? {
        if (moduleId != "home") return null
        val fresh = allowFreshInstall && preferences(context, moduleId).let {
            !it.contains(ACTIVE) && !it.contains(PREVIOUS)
        }
        if (fresh) return homeMutationRejection(context, moduleId, allowFreshInstall = true)
        return try {
            ModuleSystemComponentSwitch.deactivate(context, moduleId)
            null
        } catch (error: HomeModuleMutationGuard.Blocked) {
            Result(error.code, error.explanation)
        } catch (_: Exception) {
            Result("MODULE_COMPONENT_STATE_FAILED", "Home 系统入口未能安全停用；未更改模块登记或删除代码，请重试。")
        }
    }

    /** Commit ordering is shared by production and filesystem regression tests. */
    internal fun removeRegisteredCode(
        directory: File, commitRemoval: () -> Boolean, afterCommit: () -> Boolean = { true }
    ): Result {
        if (!runCatching(commitRemoval).getOrDefault(false))
            return Result("REGISTRY_WRITE_FAILED", "卸载登记保存结果不确定；私有代码已保留，请重启后核对。")
        val componentsRemoved = runCatching(afterCommit).getOrDefault(false)
        val leftovers = pruneCode(directory, emptySet())
        return if (componentsRemoved && leftovers == 0)
            Result("MODULE_UNINSTALLED", "ZIP 登记和私有代码已移除；用户业务数据保持不变。")
        else Result("MODULE_UNINSTALLED_CLEANUP_PENDING", "ZIP 登记已移除；部分私有代码或系统入口清理待重试，用户业务数据保持不变。")
    }

    /** Never recurse or remove unknown/user data; only this installer's owned file names. */
    internal fun pruneCode(directory: File, keep: Set<String>): Int {
        if (!directory.exists()) return 0
        return try {
            val root = directory.canonicalFile
            var failed = 0
            val files = directory.listFiles() ?: return 1
            for (file in files) {
                if (file.name in keep || !(VERSION_FILE.matches(file.name) ||
                        Regex("\\.incoming-[-0-9]+\\.jar").matches(file.name))) continue
                if (!file.isFile || file.canonicalFile.parentFile != root ||
                    file.canonicalFile.name != file.name) { failed++; continue }
                if (!file.delete()) failed++
            }
            failed
        } catch (_: Exception) { 1 }
    }

    private fun notifyRegistration(moduleId: String) {
        if (moduleId != "z1_probe") ModulePreferences.notifyAvailabilityChanged(moduleId)
    }

    private fun markUnavailable(context: Context, moduleId: String) {
        if (ModuleHostContractV1.needsSpecialSystemHost(moduleId))
            runCatching { ModuleSystemComponentSwitch.deactivate(context, moduleId) }
        notifyRegistration(moduleId)
    }

    private fun checkFileAndProbe(context: Context, name: String, moduleId: String): ZipProbeEntrypoint {
        if (!VERSION_FILE.matches(name)) throw Rejected("UNSAFE_VERSION_PATH")
        val target = File(directory(context, moduleId), name)
        if (!target.isFile || !target.canRead() || target.canWrite())
            throw Rejected("INVALID_CODE_FILE")
        val expected = name.substringAfter('-').removeSuffix(".jar")
        if (sha256(target) != expected) throw Rejected("CODE_TAMPERED")
        val manifest = verifySignedJar(context, target, moduleId)
        return probe(context, target, moduleId, manifest)
    }

    private fun probe(context: Context, signedJar: File, moduleId: String, manifest: ZipProbeManifest): ZipProbeEntrypoint {
        val loader = loaderForVerifiedArchive(context, signedJar, moduleId)
        val entry = instantiateCheckedEntry(loader.loadClass(ZipProbePolicy.entryClass(moduleId)), manifest)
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
        val selfTest = try { entry.selfTest() } catch (_: AssertionError) { throw Rejected("PROBE_SELF_TEST_FAILED") }
        if (selfTest != ZipProbePolicy.expectedReply(moduleId))
            throw Rejected("PROBE_SELF_TEST_FAILED")
        return entry
    }

    /** The caller has verified the archive; type/version checks still precede all constructor code. */
    internal fun instantiateCheckedEntry(type: Class<*>, manifest: ZipProbeManifest): ZipProbeEntrypoint {
        if (!ZipProbeEntrypoint::class.java.isAssignableFrom(type)) throw Rejected("BAD_PROBE_INTERFACE")
        if (ZipModuleProviderEntrypointV1::class.java.isAssignableFrom(type))
            ZipProbePolicy.validateProviderMinimum(manifest)?.let { throw Rejected(it,
                "typed provider 模块必须声明最低 Core versionCode=${ModuleHostContractV1.MIN_CORE_VERSION_CODE}") }
        return type.getDeclaredConstructor().newInstance() as ZipProbeEntrypoint
    }

    /** Reuse classes/static module state, never a signature-validation result. */
    private fun loaderForVerifiedArchive(context: Context, signedJar: File, moduleId: String): ClassLoader {
        val storage = storageIdentity(context, moduleId)
        val identity = "$storage:${context.applicationInfo.sourceDir}:${signedJar.canonicalPath}"
        loaders[moduleId]?.takeIf { it.identity == identity }?.let { return it.loader }
        return synchronized(loaderLocks.getOrPut(storage) { Any() }) {
            loaders[moduleId]?.takeIf { it.identity == identity }?.loader
                ?: createLoader(context, signedJar, moduleId).also {
                    // At most one current loader per known module is retained here.
                    // Old Activities retain their own loader until their lifecycle ends.
                    loaders[moduleId] = LoaderRecord(identity, it)
                }
        }
    }

    private fun createLoader(context: Context, signedJar: File, moduleId: String): ClassLoader {
        val optimized = File(context.codeCacheDir, "omniflow_zip_dex")
        if (!optimized.isDirectory && !optimized.mkdirs()) throw Rejected("NO_CODE_CACHE")
        // Core ABI stays parent-first. Browser's HTTP libraries are private:
        // Flutter may include a different Okio version in the base APK.
        return object : DexClassLoader(signedJar.absolutePath, optimized.absolutePath,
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
                        checkInterrupted()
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

    fun loadBrowser(context: Context): ZipBrowserEntrypoint {
        return registeredEntry(context, "browser").second as? ZipBrowserEntrypoint
            ?: throw Rejected("BAD_BROWSER_INTERFACE")
    }

    /** Blocking full verification. Call from an explicit-action worker, never startup. */
    fun loadProvider(context: Context, moduleId: String): VerifiedProvider {
        ensureAvailable(context, moduleId)
        return try {
            val (registration, entry) = registeredEntry(context, moduleId)
            VerifiedProvider(registration, providerFromVerifiedEntry(moduleId, entry))
        } catch (failure: ModulePortFailure) { throw failure }
        catch (_: Exception) { throw ModulePortFailure("MODULE_VERIFICATION_FAILED") }
        catch (_: LinkageError) { throw ModulePortFailure("MODULE_INCOMPATIBLE") }
    }

    internal fun providerFromVerifiedEntry(moduleId: String, entry: ZipProbeEntrypoint): ZipModuleProviderEntrypointV1 {
        val provider = entry as? ZipModuleProviderEntrypointV1
            ?: throw ModulePortFailure("MODULE_CAPABILITY_UNAVAILABLE")
        if (provider.moduleId != moduleId) throw ModulePortFailure("MODULE_INCOMPATIBLE")
        return provider
    }

    private fun ensureAvailable(context: Context, moduleId: String) {
        if (moduleId !in ModuleHostContractV1.moduleIds) throw ModulePortFailure("UNKNOWN_MODULE")
        if (!ModuleBuildProfile.isCoreOnlyHost(context) || registrationIdentity(context, moduleId) == null)
            throw ModulePortFailure("MODULE_NOT_INSTALLED")
        if (!ModulePreferences.isRequestedEnabled(context, moduleId)) throw ModulePortFailure("MODULE_DISABLED")
        if (!ModulePreferences.isEnabled(context, moduleId)) throw ModulePortFailure("MODULE_INCOMPATIBLE")
    }

    private fun registeredEntry(
        context: Context, moduleId: String, forActivation: Boolean = false
    ): Pair<String, ZipProbeEntrypoint> {
        if (!forActivation) ensureAvailable(context, moduleId)
        if (!ModuleBuildProfile.isCoreOnlyHost(context)) throw Rejected("NOT_CORE_ONLY")
        val name = registrationIdentity(context, moduleId) ?: throw Rejected("NOT_INSTALLED")
        val entry = checkFileAndProbe(context, name, moduleId)
        if (registrationIdentity(context, moduleId) != name) {
            // An uninstall/update can finish while validation is reading the old
            // file. Do not retain a loader created after that invalidation event.
            val storage = storageIdentity(context, moduleId)
            loaders[moduleId]?.takeIf { it.identity.startsWith("$storage:") &&
                it.identity.endsWith("${File.separator}$name") }?.let { loaders.remove(moduleId, it) }
            throw ModulePortFailure("MODULE_CHANGED")
        }
        if (!forActivation) ensureAvailable(context, moduleId)
        return name to entry
    }

    /**
     * Generic host loading is separate from the Browser and Z1 interfaces.
     * Every Activity/Service invocation reopens the final read-only ZIP,
     * verifies SHA-256, checks all signed entries and executes the fixed ABI
     * self-test before returning an entry. No dynamic class name is accepted
     * from an Intent or catalog.
     */
    fun loadHostedModule(context: Context, moduleId: String): ZipHostedModuleEntrypointV1 {
        require(moduleId in ModuleHostContractV1.genericIds) { "UNSUPPORTED_MODULE" }
        return registeredEntry(context, moduleId).second as? ZipHostedModuleEntrypointV1
            ?: throw Rejected("BAD_HOST_INTERFACE")
    }

    /**
     * A signed ZIP must explicitly satisfy the stable host readiness ABI
     * before the predeclared system components are ever enabled. Verification
     * still runs again for every component instantiation.
     */
    fun verifiedSystemHostReady(context: Context, moduleId: String): Boolean {
        if (Build.VERSION.SDK_INT < 28 ||
            !ModuleHostContractV1.needsSpecialSystemHost(moduleId)) return false
        if (registrationIdentity(context, moduleId) == null) return false
        val entry = registeredEntry(context, moduleId, forActivation = true).second
        return (entry as? ZipSystemHostedModuleEntrypointV1)?.hostReady(context) == true
    }

    /** One complete validation for an explicit activation of the fixed component set. */
    fun loadSystemComponents(context: Context, moduleId: String): Map<String, Class<*>> {
        if (Build.VERSION.SDK_INT < 28 || !ModuleHostContractV1.needsSpecialSystemHost(moduleId))
            throw Rejected("ANDROID_API_UNSUPPORTED")
        val (registration, entry) = registeredEntry(context, moduleId, forActivation = true)
        if ((entry as? ZipSystemHostedModuleEntrypointV1)?.hostReady(context) != true)
            throw Rejected("HOST_NOT_READY")
        val loader = entry.javaClass.classLoader ?: throw Rejected("BAD_COMPONENT_CLASSLOADER")
        val result = ModuleHostContractV1.systemComponentNames(moduleId).associateWith { loader.loadClass(it) }
        if (registrationIdentity(context, moduleId) != registration) throw ModulePortFailure("MODULE_CHANGED")
        return result
    }

    /**
     * Android API 28+ factory asks for an EXACT Core allowlisted system class.
     * No Activity, Service or Receiver class name comes from a downloaded ZIP
     * or an incoming Intent. The module archive is verified on each creation.
     */
    fun loadSystemComponent(context: Context, className: String): Class<*> {
        if (Build.VERSION.SDK_INT < 28) throw Rejected("ANDROID_API_UNSUPPORTED")
        val owner = ModuleHostContractV1.systemOwner(className)
            ?: throw Rejected("UNSUPPORTED_SYSTEM_COMPONENT")
        val entry = registeredEntry(context, owner).second
        return entry.javaClass.classLoader?.loadClass(className)
            ?: throw Rejected("BAD_COMPONENT_CLASSLOADER")
    }

    private fun sha256(file: File): String {
        val sha = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { stream ->
            val buffer = ByteArray(32 * 1024)
            while (true) {
                checkInterrupted()
                val n = stream.read(buffer)
                if (n < 0) break
                sha.update(buffer, 0, n)
            }
        }
        return sha.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    private fun checkInterrupted() {
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException("MODULE_OPERATION_CANCELLED")
    }
}
