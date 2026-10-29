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
 * Z1 on-device prototype: import a jarsigner-signed ZIP/JAR from SAF, verify
 * EVERY executable entry against the currently installed Core APK signer,
 * and exercise one fixed, no-argument probe interface.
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
    fun status(context: Context): String {
        val active = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(ACTIVE, null)
        return if (active != null && VERSION_FILE.matches(active))
            "待核验：Z1 probe v${active.substringBefore('-')}"
        else "尚未安装 Z1 测试模块"
    }

    @Synchronized
    fun install(context: Context, source: Uri): Result {
        if (source.scheme != "content") return Result("INVALID_SOURCE", "只允许系统文件选择器提供的文件")
        if (!ModuleBuildProfile.isCoreOnlyHost(context))
            return Result("NOT_CORE_ONLY", "仅 Core-only 实验构建允许 ZIP 测试")
        val directory = directory(context)
        val pending = File.createTempFile(".incoming-", ".jar", directory)
        var installedFile: File? = null
        var newFile = false
        try {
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
            val manifest = verifySignedJar(context, pending)
            val filename = "${manifest.versionCode}-${sha}.jar"
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val active = prefs.getString(ACTIVE, null)
            if (active != null && VERSION_FILE.matches(active)) {
                if (active == filename) {
                    probe(context, pending)
                    return Result("ALREADY_INSTALLED", "同一签名和内容的测试模块已经登记")
                }
                val oldVersion = active.substringBefore('-').toLongOrNull() ?: 0L
                if (manifest.versionCode <= oldVersion)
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
            verifySignedJar(context, target)
            probe(context, target)
            if (!prefs.edit().putString(ACTIVE, filename)
                    .putString(PREVIOUS, active).commit())
                throw Rejected("REGISTRY_WRITE_FAILED")
            return Result("PROBE_OK", "签名、完整性、动态 DEX 加载和自检均已通过")
        } catch (error: Rejected) {
            if (newFile) installedFile?.delete()
            return Result(error.code,
                (error.detail?.let { "$it；" } ?: "") + "ZIP 未启用；原版本保持不变")
        } catch (_: Exception) {
            if (newFile) installedFile?.delete()
            return Result("INSTALL_FAILED", "无法验证或加载 ZIP；原版本保持不变")
        } catch (_: LinkageError) {
            if (newFile) installedFile?.delete()
            return Result("CODE_LINK_FAILED", "ZIP 代码不兼容；原版本保持不变")
        } finally {
            pending.delete()
        }
    }

    /** Explicit user action only. Failing a check does not execute the file. */
    @Synchronized
    fun verifyActive(context: Context): Result {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val active = prefs.getString(ACTIVE, null)
        if (active == null || !VERSION_FILE.matches(active))
            return Result("NOT_INSTALLED", "尚未登记 ZIP 测试模块")
        return try {
            checkFileAndProbe(context, active)
            Result("PROBE_OK", "已安装 ZIP 验签并运行自检成功")
        } catch (_: Exception) {
            restorePrevious(context)
        } catch (_: LinkageError) {
            restorePrevious(context)
        }
    }

    /** Restore only a previously signed, re-verified version. */
    private fun restorePrevious(context: Context): Result {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val previous = prefs.getString(PREVIOUS, null)
        if (previous == null || !VERSION_FILE.matches(previous))
            return Result("PROBE_FAILED", "当前 ZIP 无法加载；没有可用旧版本")
        return try {
            checkFileAndProbe(context, previous)
            if (prefs.edit().putString(ACTIVE, previous).remove(PREVIOUS).commit())
                Result("ROLLED_BACK", "已恢复上一份通过签名和代码自检的版本")
            else Result("REGISTRY_WRITE_FAILED", "回退记录未持久化，请勿加载模块")
        } catch (_: Exception) {
            Result("PROBE_FAILED", "当前 ZIP 和上一版本均无法通过验证")
        } catch (_: LinkageError) {
            Result("PROBE_FAILED", "当前 ZIP 和上一版本的代码均不兼容")
        }
    }

    /** User-triggered rollback; signed code is checked before changing state. */
    @Synchronized
    fun rollback(context: Context): Result {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val previous = prefs.getString(PREVIOUS, null)
        if (previous == null || !VERSION_FILE.matches(previous))
            return Result("NO_PREVIOUS_VERSION", "没有可回退的测试版本")
        return try {
            checkFileAndProbe(context, previous)
            if (!prefs.edit().putString(ACTIVE, previous).remove(PREVIOUS).commit())
                Result("REGISTRY_WRITE_FAILED", "回退记录保存失败")
            else Result("ROLLED_BACK", "已回退并核验上一份 ZIP")
        } catch (_: Exception) {
            Result("ROLLBACK_REJECTED", "旧版本不可信或无法加载；当前版本未改变")
        } catch (_: LinkageError) {
            Result("ROLLBACK_REJECTED", "旧版本不兼容；当前版本未改变")
        }
    }

    private fun checkFileAndProbe(context: Context, name: String) {
        if (!VERSION_FILE.matches(name)) throw Rejected("UNSAFE_VERSION_PATH")
        val target = File(directory(context), name)
        if (!target.isFile || !target.canRead() || target.canWrite())
            throw Rejected("INVALID_CODE_FILE")
        val expected = name.substringAfter('-').removeSuffix(".jar")
        if (sha256(target) != expected) throw Rejected("CODE_TAMPERED")
        verifySignedJar(context, target)
        probe(context, target)
    }

    private fun probe(context: Context, signedJar: File) {
        val optimized = File(context.codeCacheDir, "omniflow_zip_dex")
        if (!optimized.isDirectory && !optimized.mkdirs()) throw Rejected("NO_CODE_CACHE")
        // Parent-first: the interface is ALWAYS Core's class, never a ZIP copy.
        val loader = DexClassLoader(signedJar.absolutePath, optimized.absolutePath,
            null, ZipProbeEntrypoint::class.java.classLoader)
        val implementation = loader.loadClass(ZipProbePolicy.ENTRY_CLASS)
            .getDeclaredConstructor().newInstance()
        val entry = implementation as? ZipProbeEntrypoint ?: throw Rejected("BAD_PROBE_INTERFACE")
        if (entry.selfTest() != ZipProbePolicy.EXPECTED_REPLY)
            throw Rejected("PROBE_SELF_TEST_FAILED")
    }

    private fun verifySignedJar(context: Context, signedJar: File): ZipProbeManifest {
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
                val limit = if (name == "module.json") ZipProbePolicy.MAX_MANIFEST_BYTES.toLong()
                    else if (name == "classes.dex") ZipProbePolicy.MAX_ARCHIVE_BYTES
                    else 64L * 1024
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
                if (name == "module.json" || name == "classes.dex") {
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

    private fun directory(context: Context): File =
        File(context.noBackupFilesDir, DIRECTORY).also {
            if (!it.isDirectory && !it.mkdirs()) throw Rejected("NO_PRIVATE_STORAGE")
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
