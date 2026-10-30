package dev.omniflow.omniflow

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Z1 source-level behavior; Android PackageManager/DexClassLoader still need device tests. */
class ZipProbePolicyTest {
    private val good = ZipProbeManifest(
        1, ZipProbePolicy.PROBE_ID, 1, 9, 1, ZipProbePolicy.ENTRY_CLASS
    )

    @Test fun acceptsOnlyMatchingProbeAbiAndCoreVersion() {
        assertNull(ZipProbePolicy.validateManifest(good, 9))
        assertEquals("INCOMPATIBLE_CORE", ZipProbePolicy.validateManifest(good, 8))
        assertEquals("INCOMPATIBLE_CORE", ZipProbePolicy.validateManifest(
            good.copy(id = "media"), 9))
        assertEquals("INCOMPATIBLE_INTERFACE", ZipProbePolicy.validateManifest(
            good.copy(interfaceVersion = 2), 9))
        assertEquals("UNTRUSTED_ENTRY", ZipProbePolicy.validateManifest(
            good.copy(entryClass = "com.attacker.Entry"), 9))
        assertEquals("INVALID_MODULE_VERSION", ZipProbePolicy.validateManifest(
            good.copy(versionCode = 0), 9))
    }

    @Test fun universalHostHasStableModuleIdentityAndVersionGate() {
        for (id in ModuleHostContractV1.genericIds) {
            val v12 = good.copy(
                id = id, minCoreVersionCode = 12,
                entryClass = ModuleHostContractV1.ENTRY_CLASS
            )
            assertNull(ZipProbePolicy.validateManifest(v12, 12))
            assertEquals("INCOMPATIBLE_CORE", ZipProbePolicy.validateManifest(v12.copy(minCoreVersionCode = 11), 12))
            assertEquals("INCOMPATIBLE_CORE",
                ZipProbePolicy.validateManifest(v12, 10))
            assertEquals("UNTRUSTED_ENTRY",
                ZipProbePolicy.validateManifest(v12.copy(entryClass = "evil.Custom"), 12))
        }
        val media = good.copy(
            id = "media", minCoreVersionCode = 12,
            entryClass = "dev.omniflow.omniflow.MediaZipEntry"
        )
        assertNull(ZipProbePolicy.validateManifest(media, 12))
        assertEquals("UNTRUSTED_ENTRY",
            ZipProbePolicy.validateManifest(media.copy(entryClass = "evil.Exploit"), 12))
        assertEquals("UNSUPPORTED_MODULE",
            ZipProbePolicy.validateManifest(media.copy(id = "random_module"), 12))
    }

    @Test fun archiveNamesAreFailClosed() {
        val signed = listOf(
            "module.json" to false,
            "classes.dex" to false,
            "META-INF/MANIFEST.MF" to false,
            "META-INF/OMNI.SF" to false,
            "META-INF/OMNI.RSA" to false
        )
        assertNull(ZipProbePolicy.validateEntries(signed))
        assertEquals("UNSIGNED_ARCHIVE", ZipProbePolicy.validateEntries(signed.dropLast(1)))
        assertEquals("DUPLICATE_ARCHIVE_ENTRY",
            ZipProbePolicy.validateEntries(signed + ("classes.dex" to false)))
        assertEquals("UNSAFE_ARCHIVE_ENTRY",
            ZipProbePolicy.validateEntries(signed + ("../bad.dex" to false)))
        assertTrue(ZipProbePolicy.allowedEntryName("assets/note/help.json", false))
        assertFalse(ZipProbePolicy.allowedEntryName("assets/../secrets.txt", false))
        assertFalse(ZipProbePolicy.allowedEntryName("assets/run.sh/../../", false))
        assertFalse(ZipProbePolicy.allowedEntryName("classes2.dex", false))
        assertFalse(ZipProbePolicy.allowedEntryName("META-INF/evil.SF", false))
        assertTrue(ZipProbePolicy.allowedEntryName("META-INF/", true))
    }

    @Test fun browserRequiresItsOwnEntryAndNewHostAbi() {
        val browser = good.copy(id = "browser", minCoreVersionCode = 10,
            entryClass = "dev.omniflow.omniflow.BrowserZipEntry")
        assertNull(ZipProbePolicy.validateManifest(browser, 10))
        assertNull(ZipProbePolicy.validateManifest(browser, 12))
        assertEquals("INCOMPATIBLE_CORE", ZipProbePolicy.validateProviderMinimum(browser.copy(minCoreVersionCode = 11)))
        assertNull(ZipProbePolicy.validateProviderMinimum(browser.copy(minCoreVersionCode = 12)))
        assertEquals("INCOMPATIBLE_CORE", ZipProbePolicy.validateManifest(browser, 9))
        assertEquals("INCOMPATIBLE_CORE", ZipProbePolicy.validateManifest(browser.copy(minCoreVersionCode=9), 9))
        assertEquals("UNTRUSTED_ENTRY", ZipProbePolicy.validateManifest(browser.copy(entryClass=good.entryClass),10))
        assertEquals("UNTRUSTED_ENTRY", ZipProbePolicy.validateManifest(good.copy(entryClass=browser.entryClass),10))
    }

    @Test fun privateHttpDependenciesNeverShadowCoreOrPlatformClasses() {
        assertTrue(ZipProbePolicy.isPrivateDependency("browser", "okio.Buffer"))
        assertTrue(ZipProbePolicy.isPrivateDependency("browser", "okhttp3.OkHttpClient"))
        for (name in listOf("dev.omniflow.omniflow.HostedBrowserScreen", "android.app.Activity",
                "kotlin.Unit", "okioFake.Buffer", "java.lang.String")) {
            assertFalse(ZipProbePolicy.isPrivateDependency("browser", name))
        }
        assertFalse(ZipProbePolicy.isPrivateDependency("z1_probe", "okio.Buffer"))
    }

    @Test fun mediaOwnsItsCompleteAndroidxRuntimeWithoutShadowingAndroidOrCore() {
        for (name in listOf("androidx.media3.ui.PlayerView", "androidx.recyclerview.widget.RecyclerView",
                "androidx.core.app.NotificationCompat", "android.support.v4.media.session.MediaSessionCompat",
                "com.google.thirdparty.publicsuffix.PublicSuffixPatterns")) {
            assertTrue(ZipProbePolicy.isPrivateDependency("media", name))
            assertFalse(ZipProbePolicy.isPrivateDependency("browser", name))
        }
        for (name in listOf("android.app.Activity", "android.media.MediaCodec", "kotlin.Unit",
                "dev.omniflow.omniflow.MediaCapabilityRouter", "androidxFake.View"))
            assertFalse(ZipProbePolicy.isPrivateDependency("media", name))
    }
}
