package dev.omniflow.omniflow

import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class HomeContractTest {
    @Test fun runPortableContract() { check(HomeContractChecks.runAll() > 0) }

    private fun validHost() = HomeZipHostPolicy.Facts(
        sdk = 33,
        coreOnly = true,
        factoryName = HomeZipHostPolicy.REQUIRED_FACTORY,
        declared = true,
        exported = true,
        homeIntentDeclared = true,
        themeAvailable = true,
        alternativeHomeAvailable = true,
        activityInZip = true,
    )

    @Test fun fixedCore13EntrypointAndProviderExport() {
        val entry = HomeZipEntry()
        check(entry.moduleId == "home")
        check(entry.selfTest() == ZipProbePolicy.expectedReply("home"))
        check(entry is ZipSystemHostedModuleEntrypointV1)
        check(entry is ZipModuleProviderEntrypointV1)
        check(entry.createHomeProjectionPort() is HomeProjectionPortAdapter)
        check(ZipProbePolicy.entryClass("home") == "dev.omniflow.omniflow.HomeZipEntry")
        check(ModuleHostContractV1.systemComponentNames("home") ==
            setOf("dev.omniflow.omniflow.OmniHomeActivity"))
        check(ModuleHostContractV1.needsSpecialSystemHost("home"))
    }

    @Test fun homeNeverActivatesOnAndroid24Through27() {
        for (version in 24..27) check(!HomeZipHostPolicy.canActivate(validHost().copy(sdk = version)))
        check(HomeZipHostPolicy.canActivate(validHost().copy(sdk = 28)))
    }

    @Test fun homeRequiresSameSignedCoreAndFactoryAndRealZipActivity() {
        check(!HomeZipHostPolicy.canActivate(validHost().copy(coreOnly = false)))
        check(!HomeZipHostPolicy.canActivate(validHost().copy(factoryName = null)))
        check(!HomeZipHostPolicy.canActivate(validHost().copy(factoryName = "other.Factory")))
        check(!HomeZipHostPolicy.canActivate(validHost().copy(activityInZip = false)))
    }

    @Test fun missingOrHiddenSystemDeclarationIsNeverActivated() {
        check(!HomeZipHostPolicy.canActivate(validHost().copy(declared = false)))
        check(!HomeZipHostPolicy.canActivate(validHost().copy(exported = false)))
        check(!HomeZipHostPolicy.canActivate(validHost().copy(homeIntentDeclared = false)))
        check(!HomeZipHostPolicy.canActivate(validHost().copy(themeAvailable = false)))
    }

    @Test fun noAlternativeLauncherBlocksActivationAndUpgrade() {
        check(!HomeZipHostPolicy.canActivate(validHost().copy(alternativeHomeAvailable = false)))
    }
}
