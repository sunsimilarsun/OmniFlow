package dev.omniflow.omniflow

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class ZipModuleRemovalTest {
    private lateinit var directory: File
    private fun name(version: Int) = "$version-${"a".repeat(64)}.jar"
    @Before fun prepare() { directory = Files.createTempDirectory("omniflow-zip-removal").toFile() }
    @After fun cleanup() { directory.deleteRecursively() }

    @Test fun failedRegistryCommitPreservesEveryFileAndDoesNotDeactivate() {
        val archive = File(directory, name(1)).apply { writeText("private-code") }
        var deactivated = false
        val result = ZipProbeRuntime.removeRegisteredCode(directory, { false }) { deactivated = true; true }
        assertEquals("REGISTRY_WRITE_FAILED", result.code)
        assertTrue(archive.isFile)
        assertFalse(deactivated)
    }

    @Test fun successfulRemovalIsOrderedAndOnlyDeletesOwnedExecutableFiles() {
        val archive = File(directory, name(1)).apply { writeText("private-code") }
        val incoming = File(directory, ".incoming-12345.jar").apply { writeText("partial-code") }
        val userFile = File(directory, "notes.md").apply { writeText("business-data") }
        val nested = File(directory, "user-files").apply { mkdir() }
        val nestedArchive = File(nested, name(9)).apply { writeText("not-installer-owned") }
        val order = arrayListOf<String>()
        val result = ZipProbeRuntime.removeRegisteredCode(directory, {
            assertTrue(archive.exists()); order.add("commit"); true
        }) {
            assertTrue(archive.exists()); order.add("deactivate-and-notify"); true
        }
        assertEquals("MODULE_UNINSTALLED", result.code)
        assertEquals(listOf("commit", "deactivate-and-notify"), order)
        assertFalse(archive.exists())
        assertFalse(incoming.exists())
        assertEquals("business-data", userFile.readText())
        assertTrue(nestedArchive.exists())
    }

    @Test fun upgradeRetentionKeepsCurrentAndPreviousAndDoesNotTouchUnknownFiles() {
        (1..4).forEach { File(directory, name(it)).writeText("version-$it") }
        val unknown = File(directory, "unknown.jar").apply { writeText("user-file") }
        assertEquals(0, ZipProbeRuntime.pruneCode(directory, setOf(name(4), name(3))))
        assertTrue(File(directory, name(4)).isFile)
        assertTrue(File(directory, name(3)).isFile)
        assertFalse(File(directory, name(1)).exists())
        assertFalse(File(directory, name(2)).exists())
        assertTrue(unknown.isFile)
    }

    @Test fun componentCleanupFailureDoesNotPretendTheWholeUninstallCompleted() {
        File(directory, name(1)).writeText("private-code")
        val result = ZipProbeRuntime.removeRegisteredCode(directory, { true }) { false }
        assertEquals("MODULE_UNINSTALLED_CLEANUP_PENDING", result.code)
        assertFalse(File(directory, name(1)).exists())
    }
}
