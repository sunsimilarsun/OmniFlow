package dev.omniflow.omniflow

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** A small compiled AXML fixture, not text XML. No Android device required. */
class ModuleSplitInstallPolicyTest {
    private val validAxml = Base64.getDecoder().decode(
        "AwAIAC8BAAABABwAxwAAAAgAAAAAAAAAAAEAADwAAAAAAAAAAAAAAAsAAAAVAAAAHQAAACsAAAA+AAAAawAAAIMAAAAICG1hbmlmZXN0AAcHcGFja2FnZQAFBXNwbGl0AAsLdmVyc2lvbkNvZGUAEBB2ZXJzaW9uQ29kZU1ham9yACoqaHR0cDovL3NjaGVtYXMuYW5kcm9pZC5jb20vYXBrL3Jlcy9hbmRyb2lkABUVZGV2Lm9tbmlmbG93Lm9tbmlmbG93AAUFbWVkaWEAAgEQAGAAAAABAAAA//////////8AAAAAFAAUAAMAAAAAAAAA/////wEAAAD/////CAAAAwYAAAD/////AgAAAP////8IAAADBwAAAAUAAAADAAAA/////wgAABAqAAAA"
    )

    @Test fun compiledSplitManifestIsParsedAndTextManifestRejected() {
        val id = ModuleSplitApkInspector.parse(validAxml)
        assertEquals("dev.omniflow.omniflow", id.packageName)
        assertEquals("media", id.splitName)
        assertEquals(42L, id.versionCode)
        assertThrows(IllegalArgumentException::class.java) {
            ModuleSplitApkInspector.parse("<manifest />".toByteArray())
        }
    }

    @Test fun zippedManifestPreflightRejectsNonSplitOrCorruptInput() {
        val apk = File.createTempFile("omniflow-split-test", ".apk")
        try {
            ZipOutputStream(apk.outputStream()).use { zip ->
                zip.putNextEntry(ZipEntry("AndroidManifest.xml"))
                zip.write(validAxml)
                zip.closeEntry()
            }
            assertEquals("media", ModuleSplitApkInspector.read(apk).splitName)
            apk.writeText("not an apk")
            assertThrows(Exception::class.java) { ModuleSplitApkInspector.read(apk) }
        } finally { apk.delete() }
    }

    @Test fun genericPreflightFailClosedAcrossAllModuleIds() {
        val host = ModuleSplitInstallPolicy.Host("dev.omniflow.omniflow",
            42L, true, emptySet(), emptySet())
        for (name in listOf("browser", "media", "notes", "todo", "rss", "ai", "home", "actions")) {
            val apk = ModuleSplitInstallPolicy.Artifact(host.packageName, name, 42L, 4096L,
                "a".repeat(64))
            assertEquals(ModuleSplitInstallPolicy.Code.READY,
                ModuleSplitInstallPolicy.evaluate(name, host, apk))
            assertEquals(ModuleSplitInstallPolicy.Code.NOT_CORE_ONLY,
                ModuleSplitInstallPolicy.evaluate(name, host.copy(coreOnly = false), apk))
            assertEquals(ModuleSplitInstallPolicy.Code.ALREADY_INSTALLED,
                ModuleSplitInstallPolicy.evaluate(name,
                    host.copy(installedSplits = setOf(name)), apk))
            assertEquals(ModuleSplitInstallPolicy.Code.WRONG_VERSION,
                ModuleSplitInstallPolicy.evaluate(name, host, apk.copy(versionCode = 45L)))
            assertEquals(ModuleSplitInstallPolicy.Code.WRONG_PACKAGE,
                ModuleSplitInstallPolicy.evaluate(name, host, apk.copy(packageName = "other.app")))
        }
        assertEquals(ModuleSplitInstallPolicy.Code.UNKNOWN_MODULE,
            ModuleSplitInstallPolicy.evaluate("untrusted", host,
                ModuleSplitInstallPolicy.Artifact(host.packageName, "untrusted", 42L, 4096L,
                    "a".repeat(64))))
        assertTrue(ModuleSplitInstallPolicy.MAX_APK_BYTES > 0L)
    }
}
