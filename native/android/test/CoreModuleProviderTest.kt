package dev.omniflow.omniflow

import android.content.Context
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Typed routing/lifecycle tests only. Fixture objects do not prove ART DEX execution. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class CoreModuleProviderTest {
    class ConstructorFixture : ZipModuleProviderEntrypointV1 {
        companion object { var constructed = 0 }
        init { constructed++ }
        override val moduleId = "ai"
        override fun selfTest() = ZipProbePolicy.expectedReply("ai")
    }
    private class Entry(override val moduleId: String, private val version: String) : ZipModuleProviderEntrypointV1 {
        override fun selfTest() = ZipProbePolicy.expectedReply(moduleId)
        override fun createAiDraftPort(): RouterAiDraftPort = object : RouterAiDraftPort {
            override fun createApprovedDraft(context: Context, rawInput: String) = "$version:$rawInput"
            override fun consumeFreshPermit(context: Context, requestId: String, originalInput: String?) = false
        }
    }
    private class Bridge : WorkspaceFeatureBridge {
        var closes = 0
        var dispatches = 0
        override fun dispatch(call: MethodCall, result: MethodChannel.Result) { dispatches++ }
        override fun close() { closes++ }
    }

    @Test fun typedExportComesFromTheVerifiedEntryAndSupportsUpdatedEntries() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<Context>()
        val first = OptionalFeaturePorts.exportFromVerified("ai", Entry("ai", "v1")) { it.createAiDraftPort() }
        val second = OptionalFeaturePorts.exportFromVerified("ai", Entry("ai", "v2")) { it.createAiDraftPort() }
        assertEquals("v1:approved", first.createApprovedDraft(context, "approved"))
        assertEquals("v2:approved", second.createApprovedDraft(context, "approved"))
    }

    @Test fun missingExportAndOldScreenOnlyAbiAreExplicitlyUnavailable() {
        val missing = assertThrows(ModulePortFailure::class.java) {
            OptionalFeaturePorts.exportFromVerified<NativeTodoSearchPort>("ai", Entry("ai", "v1")) { it.createTodoSearchPort() }
        }
        assertEquals("MODULE_CAPABILITY_UNAVAILABLE", missing.code)
        val old = object : ZipProbeEntrypoint { override fun selfTest() = "legacy" }
        assertEquals("MODULE_CAPABILITY_UNAVAILABLE", assertThrows(ModulePortFailure::class.java) {
            ZipProbeRuntime.providerFromVerifiedEntry("browser", old)
        }.code)
    }

    @Test fun providerCannotClaimAnotherModuleIdentity() {
        assertEquals("MODULE_INCOMPATIBLE", assertThrows(ModulePortFailure::class.java) {
            OptionalFeaturePorts.exportFromVerified<RouterAiDraftPort>("ai", Entry("notes", "v1")) { it.createAiDraftPort() }
        }.code)
    }

    @Test fun incompatibleProviderVersionIsRejectedBeforeItsConstructorRuns() {
        ConstructorFixture.constructed = 0
        val manifest = ZipProbeManifest(1, "ai", 1, 11, 1, ModuleHostContractV1.ENTRY_CLASS)
        val failure = assertThrows(java.io.IOException::class.java) {
            ZipProbeRuntime.instantiateCheckedEntry(ConstructorFixture::class.java, manifest)
        }
        assertEquals("INCOMPATIBLE_CORE", failure.message)
        assertEquals(0, ConstructorFixture.constructed)
        ZipProbeRuntime.instantiateCheckedEntry(ConstructorFixture::class.java,
            manifest.copy(minCoreVersionCode = 12))
        assertEquals(1, ConstructorFixture.constructed)
    }

    @Test fun bridgeUpdateAndRollbackReplaceTheExactRegistrationLease() {
        val cache = WorkspaceFeatureBridgeCache()
        val original = Bridge()
        assertSame(original, cache.obtain("ai", "v1-hash") { original })
        assertSame(original, cache.obtain("ai", "v1-hash") { error("must reuse") })
        val updated = Bridge()
        cache.obtain("ai", "v2-hash") { updated }
        assertEquals(1, original.closes)
        assertNull(cache.peek("ai", "v1-hash"))
        val rolledBack = Bridge()
        cache.obtain("ai", "v1-hash") { rolledBack }
        assertEquals(1, updated.closes)
        assertSame(rolledBack, cache.peek("ai", "v1-hash"))
        cache.close()
        assertEquals(1, rolledBack.closes)
    }

    @Test fun failedReplacementOrDisableCannotReuseOldBridge() {
        val cache = WorkspaceFeatureBridgeCache()
        val old = Bridge()
        cache.obtain("ai", "v1") { old }
        assertThrows(ModulePortFailure::class.java) {
            cache.obtain("ai", "bad-update") { throw ModulePortFailure("MODULE_CAPABILITY_UNAVAILABLE") }
        }
        assertEquals(1, old.closes)
        assertNull(cache.peek("ai", "v1"))
        val next = Bridge()
        cache.obtain("ai", "v2") { next }
        cache.discard("ai") // Same path used by the live disable observer or verification refusal.
        assertEquals(1, next.closes)
        assertNull(cache.peek("ai", "v2"))
    }

    @Test fun profileParserKeepsCorruptCoreClosedAndFullMembershipExplicit() {
        val valid = ModuleBuildProfile.parse("""{"schemaVersion":1,"profile":"core","installedModules":[]}""")
        assertTrue(valid.coreOnly)
        assertTrue(valid.builtIn.isEmpty())
        for (raw in listOf(
            """{"schemaVersion":1,"profile":"core","installedModules":["ai"]}""",
            """{"schemaVersion":1,"profile":"full","installedModules":["ai","ai"]}""",
            """{"schemaVersion":1,"profile":"full","installedModules":[42]}""",
            "x".repeat(65537))) {
            val rejected = ModuleBuildProfile.parse(raw)
            assertFalse(rejected.coreOnly)
            assertTrue(rejected.builtIn.isEmpty())
        }
        val full = ModuleBuildProfile.parse("""{"schemaVersion":1,"profile":"full","installedModules":["ai"]}""")
        assertFalse(full.coreOnly)
        assertEquals(setOf("ai"), full.builtIn)
    }
}
