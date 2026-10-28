package dev.omniflow.omniflow

/** Pure JVM checks; runnable without an Android SDK. */
internal object BrowserSplitInstallChecks {
    private val policy = BrowserSplitInstallPolicy
    private val digest = "a".repeat(64)
    private val signer = setOf("b".repeat(64))
    private val offer = BrowserSplitInstallPolicy.Offer(
        moduleId = "browser", packageName = "dev.omniflow.omniflow",
        splitName = "browser", versionCode = 9L, sha256 = digest,
        signerSha256 = signer, sizeBytes = 4096L,
        source = BrowserSplitInstallPolicy.Source.LOCAL
    )
    private val host = BrowserSplitInstallPolicy.HostSnapshot(
        packageName = offer.packageName, versionCode = 9L,
        signerSha256 = signer, installedSplits = emptySet(),
        browserIncludedInBase = false
    )
    private val evidence = BrowserSplitInstallPolicy.ArtifactEvidence(
        packageName = offer.packageName, splitName = offer.splitName,
        versionCode = offer.versionCode, signerSha256 = signer,
        sha256 = digest, sizeBytes = 4096L, verifiedSignedApk = true
    )

    fun runAll(): Int {
        var count = 0
        fun expect(code: BrowserSplitInstallPolicy.Code,
                   o: BrowserSplitInstallPolicy.Offer = offer,
                   h: BrowserSplitInstallPolicy.HostSnapshot = host,
                   a: BrowserSplitInstallPolicy.ArtifactEvidence = evidence) {
            val outcome = policy.preflight(o, h, a)
            check(outcome.code == code) { "Expected " + code + ", received " + outcome.code }
            check(outcome.canBeginSystemInstall ==
                (code == BrowserSplitInstallPolicy.Code.READY_FOR_SYSTEM_CONFIRMATION))
            count++
        }
        val invalidOffer = BrowserSplitInstallPolicy.Code.INVALID_OFFER
        val mismatch = BrowserSplitInstallPolicy.Code.ARTIFACT_MISMATCH
        expect(BrowserSplitInstallPolicy.Code.READY_FOR_SYSTEM_CONFIRMATION)
        expect(invalidOffer, o = offer.copy(moduleId = "rss"))
        expect(invalidOffer, o = offer.copy(moduleId = "browser.bad"))
        expect(invalidOffer, o = offer.copy(packageName = "evil.example"))
        expect(invalidOffer, o = offer.copy(splitName = "media"))
        expect(invalidOffer, o = offer.copy(versionCode = 0))
        expect(invalidOffer, o = offer.copy(sha256 = "abcd"))
        expect(invalidOffer, o = offer.copy(sha256 = "A".repeat(64)))
        expect(invalidOffer, o = offer.copy(signerSha256 = emptySet()))
        expect(invalidOffer, o = offer.copy(sizeBytes = 0))
        expect(invalidOffer, o = offer.copy(sizeBytes = policy.MAX_APK_BYTES + 1))
        expect(BrowserSplitInstallPolicy.Code.INVALID_SOURCE,
            o = offer.copy(downloadUrl = "https://example.com"))
        expect(BrowserSplitInstallPolicy.Code.INVALID_SOURCE,
            o = offer.copy(trustedNetworkIndex = true))
        val official = "https://github.com/sunsimilarsun/OmniFlow/releases/download/v1/browser.apk"
        val network = offer.copy(source = BrowserSplitInstallPolicy.Source.NETWORK,
            downloadUrl = official)
        expect(BrowserSplitInstallPolicy.Code.UNTRUSTED_RELEASE_INDEX, o = network)
        expect(BrowserSplitInstallPolicy.Code.READY_FOR_SYSTEM_CONFIRMATION,
            o = network.copy(trustedNetworkIndex = true))
        expect(BrowserSplitInstallPolicy.Code.INVALID_SOURCE,
            o = network.copy(downloadUrl = "http://github.com/sunsimilarsun/OmniFlow/releases/download/v1/a.apk"))
        expect(BrowserSplitInstallPolicy.Code.INVALID_SOURCE,
            o = network.copy(downloadUrl = "https://github.com.evil.com/sunsimilarsun/OmniFlow/releases/download/v1/a.apk"))
        expect(BrowserSplitInstallPolicy.Code.INVALID_SOURCE,
            o = network.copy(downloadUrl = "https://github.com/sunsimilarsun/Other/releases/download/v1/a.apk"))
        expect(BrowserSplitInstallPolicy.Code.INVALID_SOURCE,
            o = network.copy(downloadUrl = "https://github.com/sunsimilarsun/OmniFlow/releases/download/v1"))
        expect(BrowserSplitInstallPolicy.Code.INVALID_SOURCE,
            o = network.copy(downloadUrl = "https://github.com/sunsimilarsun/OmniFlow/releases/download/v1/"))
        expect(BrowserSplitInstallPolicy.Code.INVALID_SOURCE,
            o = network.copy(downloadUrl = official + "?token=abc"))
        expect(BrowserSplitInstallPolicy.Code.INVALID_SOURCE,
            o = network.copy(downloadUrl = official + "#fragment"))
        expect(BrowserSplitInstallPolicy.Code.INVALID_SOURCE,
            o = network.copy(downloadUrl = "https://user@github.com/sunsimilarsun/OmniFlow/releases/download/v1/a.apk"))
        expect(BrowserSplitInstallPolicy.Code.INVALID_SOURCE,
            o = network.copy(downloadUrl = "https://github.com/sunsimilarsun/OmniFlow/releases/download/../a.apk"))
        expect(BrowserSplitInstallPolicy.Code.INVALID_SOURCE,
            o = network.copy(downloadUrl = "https://github.com/sunsimilarsun/OmniFlow/releases/download/%2e%2e/a.apk"))
        expect(BrowserSplitInstallPolicy.Code.INVALID_EVIDENCE,
            a = evidence.copy(verifiedSignedApk = false))
        expect(BrowserSplitInstallPolicy.Code.INVALID_EVIDENCE,
            a = evidence.copy(signerSha256 = emptySet()))
        expect(mismatch, a = evidence.copy(sha256 = "c".repeat(64)))
        expect(mismatch, a = evidence.copy(sizeBytes = 4097))
        expect(mismatch, a = evidence.copy(splitName = "base"))
        expect(mismatch, a = evidence.copy(packageName = "another.app"))
        expect(mismatch, a = evidence.copy(versionCode = 10))
        expect(mismatch, a = evidence.copy(signerSha256 = setOf("c".repeat(64))))
        expect(BrowserSplitInstallPolicy.Code.WRONG_HOST,
            h = host.copy(packageName = "another.app"))
        expect(BrowserSplitInstallPolicy.Code.WRONG_HOST,
            h = host.copy(signerSha256 = emptySet()))
        expect(BrowserSplitInstallPolicy.Code.WRONG_VERSION,
            h = host.copy(versionCode = 10))
        expect(BrowserSplitInstallPolicy.Code.WRONG_SIGNER,
            h = host.copy(signerSha256 = setOf("c".repeat(64))))
        expect(BrowserSplitInstallPolicy.Code.BROWSER_STILL_BUNDLED,
            h = host.copy(browserIncludedInBase = true))
        expect(BrowserSplitInstallPolicy.Code.SPLIT_ALREADY_INSTALLED,
            h = host.copy(installedSplits = setOf("browser")))
        expect(BrowserSplitInstallPolicy.Code.READY_FOR_SYSTEM_CONFIRMATION,
            h = host.copy(installedSplits = setOf("other_feature")))
        return count
    }
    @JvmStatic fun main(args: Array<String>) {
        println("BrowserSplitInstallChecks: " + runAll() + " passed")
    }
}
