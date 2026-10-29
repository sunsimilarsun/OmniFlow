package dev.omniflow.omniflow

import dev.omniflow.modules.HostedModuleEntry
import org.junit.Assert.*
import org.junit.Test

class RssEntrypointTest {
    @Test fun fixedSignedZipEntrypointMatchesCore13() {
        val entry = HostedModuleEntry()
        assertEquals("rss", entry.moduleId)
        assertEquals("OMNIFLOW_HOSTED_V1:rss", entry.selfTest())
        assertNotNull(entry.createJob("refresh"))
        assertNull(entry.createJob("delete"))
        for (route in listOf("feeds", "article", "sources", "cards")) {
            assertTrue(ModuleHostContractV1.acceptsScreen("rss", route))
        }
        assertFalse(ModuleHostContractV1.acceptsScreen("rss", "browser"))
        assertTrue(ModuleHostContractV1.acceptsJob("rss", "refresh"))
        assertEquals("dev.omniflow.modules.HostedModuleEntry",
            ModuleHostContractV1.entryClass("rss"))
    }

    @Test fun manifestCannotRegisterWrongEntrypointOrOlderCore() {
        val manifest = ZipProbeManifest(1, "rss", 1, 13, 1,
            "dev.omniflow.modules.HostedModuleEntry")
        assertNull(ZipProbePolicy.validateManifest(manifest, 13))
        assertEquals("INCOMPATIBLE_CORE",
            ZipProbePolicy.validateManifest(manifest, 12))
        assertEquals("UNTRUSTED_ENTRY", ZipProbePolicy.validateManifest(
            manifest.copy(entryClass = "evil.Source"), 13))
        assertFalse(ModuleHostContractV1.needsSpecialSystemHost("rss"))
    }
}
