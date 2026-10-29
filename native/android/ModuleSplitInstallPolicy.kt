package dev.omniflow.omniflow

/** Pure preflight; PackageInstaller remains the final signature verifier. */
object ModuleSplitInstallPolicy {
    const val PACKAGE = "dev.omniflow.omniflow"
    const val MAX_APK_BYTES = 200L * 1024 * 1024
    private val moduleIds = setOf("browser", "media", "notes", "todo", "rss", "ai", "home", "actions")

    data class Host(val packageName: String, val versionCode: Long,
        val coreOnly: Boolean, val builtInModules: Set<String>, val installedSplits: Set<String>)
    data class Artifact(val packageName: String, val splitName: String?,
        val versionCode: Long, val sizeBytes: Long, val sha256: String)
    enum class Code { READY, UNKNOWN_MODULE, NOT_CORE_ONLY, ALREADY_INSTALLED,
        WRONG_PACKAGE, WRONG_SPLIT, WRONG_VERSION, INVALID_ARTIFACT }

    fun evaluate(moduleId: String?, host: Host, apk: Artifact): Code {
        if (moduleId !in moduleIds) return Code.UNKNOWN_MODULE
        if (!host.coreOnly || host.builtInModules.isNotEmpty()) return Code.NOT_CORE_ONLY
        if (moduleId in host.installedSplits) return Code.ALREADY_INSTALLED
        if (host.packageName != PACKAGE || apk.packageName != PACKAGE)
            return Code.WRONG_PACKAGE
        if (apk.splitName != moduleId) return Code.WRONG_SPLIT
        if (host.versionCode <= 0 || apk.versionCode != host.versionCode)
            return Code.WRONG_VERSION
        if (apk.sizeBytes !in 1..MAX_APK_BYTES ||
            apk.sha256.length != 64 || apk.sha256.any { it !in '0'..'9' && it !in 'a'..'f' })
            return Code.INVALID_ARTIFACT
        return Code.READY
    }
}
