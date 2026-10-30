package dev.omniflow.omniflow

import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.Signature
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.lang.reflect.InvocationTargetException
import java.nio.file.Files
import java.util.jar.JarEntry
import java.util.jar.JarFile
import java.util.jar.JarOutputStream

/** Real signed fixture/Java verification only; deliberately never invokes DexClassLoader or ART. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [27], manifest = Config.NONE)
class ZipSignedProviderVerificationTest {
    private lateinit var context: Context
    private lateinit var fixture: File
    private lateinit var directory: File

    @Before fun prepareSignedFixture() {
        val path = System.getProperty("omniflow.signedZipFixture")
            ?: System.getenv("OMNIFLOW_SIGNED_ZIP_FIXTURE")
        assumeTrue("Provide an existing signed Browser v1 ZIP fixture; no ART execution is performed", !path.isNullOrBlank())
        fixture = File(path!!)
        assumeTrue("Signed fixture is unavailable", fixture.isFile)
        context = ApplicationProvider.getApplicationContext()
        directory = Files.createTempDirectory("omniflow-signed-provider-test").toFile()
        val certificate = JarFile(fixture, true).use { jar ->
            val entry = jar.getJarEntry("module.json")
            jar.getInputStream(entry).use { it.readBytes() }
            entry.codeSigners.single().signerCertPath.certificates.first().encoded
        }
        @Suppress("DEPRECATION")
        val info = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)
        @Suppress("DEPRECATION")
        info.versionCode = 12
        @Suppress("DEPRECATION")
        info.signatures = arrayOf(Signature(certificate))
        shadowOf(context.packageManager).installPackage(info)
    }

    @After fun cleanup() {
        if (::directory.isInitialized) {
            directory.listFiles()?.forEach { it.setWritable(true); it.delete() }
            directory.delete()
        }
    }

    private fun copyFixture(name: String = "signed.jar"): File = File(directory, name).also {
        fixture.copyTo(it)
        assertTrue(it.setReadOnly())
        assertFalse("Fixture must be a read-only private copy", it.canWrite())
    }

    private fun validate(file: File, moduleId: String = "browser"): ZipProbeManifest {
        val method = ZipProbeRuntime::class.java.getDeclaredMethod("verifySignedJar",
            Context::class.java, File::class.java, String::class.java).apply { isAccessible = true }
        return method.invoke(ZipProbeRuntime, context, file, moduleId) as ZipProbeManifest
    }

    @Test fun realSignedBrowserArchiveVerifiesWithoutLoadingAnyDex() {
        val manifest = validate(copyFixture())
        assertEquals("browser", manifest.id)
        assertTrue(manifest.minCoreVersionCode <= 12)
    }

    @Test fun signedArchiveCannotBeDispatchedAsAnotherModule() {
        val failure = assertThrows(InvocationTargetException::class.java) { validate(copyFixture(), "notes") }
        assertEquals("WRONG_MODULE", failure.cause?.message)
    }

    @Test fun anotherCoreSignerRejectsTheArchive() {
        @Suppress("DEPRECATION")
        val info = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)
        @Suppress("DEPRECATION")
        info.signatures = arrayOf(Signature(byteArrayOf(1, 2, 3)))
        shadowOf(context.packageManager).installPackage(info)
        val failure = assertThrows(InvocationTargetException::class.java) { validate(copyFixture()) }
        assertEquals("SIGNER_MISMATCH", failure.cause?.message)
    }

    @Test fun tamperingPayloadWhileKeepingSignatureFilesIsRejected() {
        val changed = File(directory, "tampered.jar")
        JarFile(fixture, false).use { input ->
            JarOutputStream(changed.outputStream()).use { output ->
                val entries = input.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    output.putNextEntry(JarEntry(entry.name))
                    if (!entry.isDirectory) {
                        input.getInputStream(entry).use { output.write(it.readBytes()) }
                        if (entry.name == "module.json") output.write(' '.code)
                    }
                    output.closeEntry()
                }
            }
        }
        assertTrue(changed.setReadOnly())
        val failure = assertThrows(InvocationTargetException::class.java) { validate(changed) }
        assertTrue("Changed signed payload must fail cryptographic verification", failure.cause is SecurityException)
    }
}
