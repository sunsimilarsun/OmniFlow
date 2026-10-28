package dev.omniflow.omniflow

import java.net.URI

/**
 * Compatibility/security gate for a future Android PackageInstaller split session.
 *
 * This is NOT an APK parser or installer. The caller MUST derive ArtifactEvidence
 * from the actual signed APK with trusted platform/build tools, and HostSnapshot
 * from the installed PackageManager state. A remote release index must be
 * authenticated before setting trustedNetworkIndex = true.
 *
 * Both local SAF and HTTPS downloads must reach this SAME preflight before the
 * platform installer may be considered. No dynamic DEX/SO loading is supported.
 */
internal object BrowserSplitInstallPolicy {
    const val MODULE_ID = "browser"
    const val PACKAGE_NAME = "dev.omniflow.omniflow"
    const val SPLIT_NAME = "browser"
    const val MAX_APK_BYTES = 200L * 1024 * 1024

    enum class Source { LOCAL, NETWORK }

    enum class Code {
        READY_FOR_SYSTEM_CONFIRMATION,
        INVALID_OFFER,
        INVALID_SOURCE,
        UNTRUSTED_RELEASE_INDEX,
        INVALID_EVIDENCE,
        ARTIFACT_MISMATCH,
        WRONG_SIGNER,
        WRONG_HOST,
        WRONG_VERSION,
        BROWSER_STILL_BUNDLED,
        SPLIT_ALREADY_INSTALLED
    }

    data class Offer(
        val moduleId: String,
        val packageName: String,
        val splitName: String,
        val versionCode: Long,
        val sha256: String,
        val signerSha256: Set<String>,
        val sizeBytes: Long,
        val source: Source,
        val downloadUrl: String? = null,
        val trustedNetworkIndex: Boolean = false
    )

    data class HostSnapshot(
        val packageName: String,
        val versionCode: Long,
        val signerSha256: Set<String>,
        val installedSplits: Set<String>,
        // Must be true for the current monolithic OmniFlow build.
        val browserIncludedInBase: Boolean
    )

    data class ArtifactEvidence(
        val packageName: String,
        val splitName: String,
        val versionCode: Long,
        val signerSha256: Set<String>,
        val sha256: String,
        val sizeBytes: Long,
        // Must mean actual APK signature + manifest were verified.
        val verifiedSignedApk: Boolean
    )

    data class Decision(val code: Code) {
        val canBeginSystemInstall: Boolean
            get() = code == Code.READY_FOR_SYSTEM_CONFIRMATION
    }

    private fun isHash(value: String): Boolean =
        value.length == 64 && value.all { it in '0'..'9' || it in 'a'..'f' }

    private fun validSigners(values: Set<String>): Boolean =
        values.isNotEmpty() && values.size <= 4 && values.all(::isHash)

    private fun validOfficialUrl(raw: String?): Boolean {
        if (raw == null || raw.length !in 50..2048) return false
        return try {
            val uri = URI(raw)
            uri.scheme == "https" &&
                uri.host == "github.com" &&
                uri.port == -1 && uri.rawUserInfo == null &&
                uri.rawQuery == null && uri.rawFragment == null &&
                uri.rawPath.startsWith("/sunsimilarsun/OmniFlow/releases/download/") &&
                !uri.rawPath.contains("%") && !uri.rawPath.contains("//") &&
                uri.rawPath.removePrefix("/sunsimilarsun/OmniFlow/releases/download/")
                    .split('/').let { parts ->
                        parts.size == 2 && parts.all {
                            it.isNotEmpty() && it != "." && it != ".."
                        }
                    }
        } catch (_: IllegalArgumentException) {
            false
        }
    }

    /**
     * Fail closed. A READY result is only permission to request the standard
     * Android system confirmation, never proof that installation succeeded.
     */
    fun preflight(offer: Offer, host: HostSnapshot, apk: ArtifactEvidence): Decision {
        if (offer.moduleId != MODULE_ID ||
            offer.packageName != PACKAGE_NAME || offer.splitName != SPLIT_NAME ||
            offer.versionCode <= 0L || offer.sizeBytes !in 1L..MAX_APK_BYTES ||
            !isHash(offer.sha256) || !validSigners(offer.signerSha256)) {
            return Decision(Code.INVALID_OFFER)
        }
        when (offer.source) {
            Source.LOCAL ->
                if (offer.downloadUrl != null || offer.trustedNetworkIndex)
                    return Decision(Code.INVALID_SOURCE)
            Source.NETWORK -> {
                if (!validOfficialUrl(offer.downloadUrl)) return Decision(Code.INVALID_SOURCE)
                if (!offer.trustedNetworkIndex)
                    return Decision(Code.UNTRUSTED_RELEASE_INDEX)
            }
        }
        if (!apk.verifiedSignedApk || apk.sizeBytes !in 1L..MAX_APK_BYTES ||
            !isHash(apk.sha256) || !validSigners(apk.signerSha256)) {
            return Decision(Code.INVALID_EVIDENCE)
        }
        if (apk.packageName != offer.packageName ||
            apk.splitName != offer.splitName ||
            apk.versionCode != offer.versionCode ||
            apk.sha256 != offer.sha256 ||
            apk.sizeBytes != offer.sizeBytes ||
            apk.signerSha256 != offer.signerSha256) {
            return Decision(Code.ARTIFACT_MISMATCH)
        }
        if (host.packageName != PACKAGE_NAME ||
            host.versionCode <= 0L || !validSigners(host.signerSha256)) {
            return Decision(Code.WRONG_HOST)
        }
        if (host.versionCode != offer.versionCode) return Decision(Code.WRONG_VERSION)
        if (host.signerSha256 != apk.signerSha256) return Decision(Code.WRONG_SIGNER)
        if (host.browserIncludedInBase) return Decision(Code.BROWSER_STILL_BUNDLED)
        if (SPLIT_NAME in host.installedSplits) return Decision(Code.SPLIT_ALREADY_INSTALLED)
        return Decision(Code.READY_FOR_SYSTEM_CONFIRMATION)
    }
}
