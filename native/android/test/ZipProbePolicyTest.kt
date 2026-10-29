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
        assertEquals("UNSUPPORTED_MODULE", ZipProbePolicy.validateManifest(
            good.copy(id = "media"), 9))
        assertEquals("INCOMPATIBLE_INTERFACE", ZipProbePolicy.validateManifest(
            good.copy(interfaceVersion = 2), 9))
        assertEquals("UNTRUSTED_ENTRY", ZipProbePolicy.validateManifest(
            good.copy(entryClass = "com.attacker.Entry"), 9))
        assertEquals("INVALID_MODULE_VERSION", ZipProbePolicy.validateManifest(
            good.copy(versionCode = 0), 9))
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
        assertFalse(ZipProbePolicy.allowedEntryName("assets/run.sh", false))
        assertFalse(ZipProbePolicy.allowedEntryName("classes2.dex", false))
        assertFalse(ZipProbePolicy.allowedEntryName("META-INF/evil.SF", false))
        assertTrue(ZipProbePolicy.allowedEntryName("META-INF/", true))
    }
}
