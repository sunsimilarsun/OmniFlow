package dev.omniflow.omniflow

import java.util.Locale

/**
 * Allowlisted signed ZIP contracts for the probe, Browser, and Core hosted UI modules.
 * This policy has no Android dependency so malicious archive inputs can be
 * checked without executing any module code.
 */
data class ZipProbeManifest(
    val schemaVersion: Int,
    val id: String,
    val versionCode: Long,
    val minCoreVersionCode: Long,
    val interfaceVersion: Int,
    val entryClass: String
)

interface ZipProbeEntrypoint {
    /** No Context is passed. The probe nevertheless runs with the host UID. */
    fun selfTest(): String
}

object ZipProbePolicy {
    const val PROBE_ID = "z1_probe"
    const val ENTRY_CLASS = "dev.omniflow.z1.ProbeEntry"
    fun entryClass(id: String): String = when {
        id == "browser" -> "dev.omniflow.omniflow.BrowserZipEntry"
        id == "media" -> "dev.omniflow.omniflow.MediaZipEntry"
        id == "home" -> "dev.omniflow.omniflow.HomeZipEntry"
        id in ModuleHostContractV1.genericIds -> ModuleHostContractV1.ENTRY_CLASS
        else -> ENTRY_CLASS
    }
    fun expectedReply(id: String): String = when {
        id == "browser" -> "OMNIFLOW_BROWSER_OK"
        id == "media" -> "OMNIFLOW_MEDIA_ABI_V1"
        id == "home" -> "OMNIFLOW_HOME_ABI_V1"
        id in ModuleHostContractV1.genericIds -> "OMNIFLOW_HOSTED_V1:$id"
        else -> EXPECTED_REPLY
    }
    /**
     * Optional library implementations in a signed module must not resolve
     * against transitive versions in Flutter/Core. Only these exact package
     * prefixes may use child-first loading. Core ABI/platform remain parent.
     */
    fun isPrivateDependency(id: String, className: String): Boolean {
        val httpPrivate = id in setOf("browser", "media", "rss", "ai") &&
            (className.startsWith("okhttp3.") || className.startsWith("okio."))
        val mediaPrivate = id == "media" &&
            (className.startsWith("androidx.") ||
             className.startsWith("android.support.") ||
             className.startsWith("com.google.common.") ||
             className.startsWith("com.google.thirdparty."))
        return httpPrivate || mediaPrivate
    }
    const val EXPECTED_REPLY = "OMNIFLOW_Z1_OK"
    const val MAX_ARCHIVE_BYTES = 32L * 1024 * 1024
    const val MAX_UNCOMPRESSED_BYTES = 64L * 1024 * 1024
    const val MAX_RESOURCE_ENTRY_BYTES = 4L * 1024 * 1024
    const val MAX_MANIFEST_BYTES = 4096
    const val MAX_ENTRIES = 128

    fun validateManifest(value: ZipProbeManifest, coreVersionCode: Long): String? = when {
        value.schemaVersion != 1 -> "UNSUPPORTED_SCHEMA"
        value.id !in (ModuleHostContractV1.moduleIds + PROBE_ID) ->
            "UNSUPPORTED_MODULE"
        value.versionCode <= 0L -> "INVALID_MODULE_VERSION"
        value.minCoreVersionCode <= 0L || coreVersionCode < value.minCoreVersionCode ||
            (value.id == "browser" && coreVersionCode < 10) ||
            (value.id in (ModuleHostContractV1.moduleIds - "browser") &&
                (coreVersionCode < ModuleHostContractV1.MIN_CORE_VERSION_CODE ||
                 value.minCoreVersionCode < ModuleHostContractV1.MIN_CORE_VERSION_CODE)) ->
            "INCOMPATIBLE_CORE"
        value.interfaceVersion != 1 -> "INCOMPATIBLE_INTERFACE"
        value.entryClass != entryClass(value.id) -> "UNTRUSTED_ENTRY"
        else -> null
    }

    /** Browser v1 still works on Core10+, but the optional typed provider ABI starts at Core12. */
    fun validateProviderMinimum(value: ZipProbeManifest): String? =
        if (value.minCoreVersionCode < ModuleHostContractV1.MIN_CORE_VERSION_CODE) "INCOMPATIBLE_CORE" else null

    /**
     * Only the runtime files, a fixed HTTP resource and jarsigner metadata are accepted.
     * No extraction: relative paths, asset links and native libraries cannot
     * escape the app's private directory or introduce extra executable files.
     */
    fun allowedEntryName(name: String, isDirectory: Boolean): Boolean {
        if (name == "META-INF/" && isDirectory) return true
        if (isDirectory) return false
        if (name == "module.json" || name == "classes.dex" ||
            name == "META-INF/MANIFEST.MF") return true
        if (name == "okhttp3/internal/publicsuffix/publicsuffixes.gz") return true
        if (name.startsWith("assets/") && name.length <= 180) {
            val segments = name.removePrefix("assets/").split('/')
            val allowedExtensions = setOf(
                "json", "txt", "md", "html", "css", "png", "jpg",
                "jpeg", "webp", "svg", "xml", "gz", "ttf", "otf", "woff2"
            )
            return segments.size in 1..4 &&
                segments.all {
                    it.length in 1..64 && it != "." && it != ".." &&
                        it.matches(Regex("[A-Za-z0-9_][A-Za-z0-9_.-]*"))
                } && segments.last().substringAfterLast('.', "") in allowedExtensions
        }
        return Regex("META-INF/[A-Z0-9_-]{1,8}\\.(SF|RSA|EC)").matches(name)
    }

    fun validateEntries(entries: List<Pair<String, Boolean>>): String? {
        if (entries.size !in 4..MAX_ENTRIES) return "INVALID_ENTRY_COUNT"
        val seen = hashSetOf<String>()
        val names = hashSetOf<String>()
        for ((name, directory) in entries) {
            if (!allowedEntryName(name, directory)) return "UNSAFE_ARCHIVE_ENTRY"
            if (!seen.add(name.lowercase(Locale.ROOT))) return "DUPLICATE_ARCHIVE_ENTRY"
            names.add(name)
        }
        if (!names.containsAll(setOf("module.json", "classes.dex", "META-INF/MANIFEST.MF")))
            return "MISSING_REQUIRED_ENTRY"
        if (names.none { it.endsWith(".SF") } ||
            names.none { it.endsWith(".RSA") || it.endsWith(".EC") })
            return "UNSIGNED_ARCHIVE"
        return null
    }
}
