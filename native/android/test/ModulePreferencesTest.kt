package dev.omniflow.omniflow

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Before
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class ModulePreferencesTest {
    private lateinit var context: Context

    @Before fun reset() {
        context = ApplicationProvider.getApplicationContext()
        ModuleProfileAssets.configure(context, coreOnly = false)
        context.getSharedPreferences("omniflow_modules_v1", Context.MODE_PRIVATE)
            .edit().clear().commit()
    }

    @After fun resetDeclaration() { ModuleBuildProfile.invalidate() }

    @Test fun coreZipCanDisableGenericModulesWithoutRemovingTheirRegistration() {
        ModuleProfileAssets.configure(context, coreOnly = true)
        context.getSharedPreferences("omniflow_zip_probe_v1_notes", Context.MODE_PRIVATE).edit()
            .putString("active", "1-${"a".repeat(64)}.jar").commit()
        assertTrue(ModulePreferences.isEnabled(context, "notes"))
        val disabled = ModulePreferences.setEnabled(context, "notes", false)
            .single { it["id"] == "notes" }
        assertEquals(true, disabled["installed"])
        assertEquals(true, disabled["canDisable"])
        assertEquals(false, disabled["enabled"])
        assertEquals("signed_zip", disabled["delivery"])
        assertEquals(ModuleCapabilityProtocolV1.Code.MODULE_DISABLED,
            ModulePreferences.resolveCapability(context, "notes.edit", 1).code)
        ModulePreferences.setEnabled(context, "notes", true)
        assertTrue(ModulePreferences.isEnabled(context, "notes"))
    }

    @Test fun aRegisteredSpecialModuleWithoutSystemReadinessIsNeverReportedAvailable() {
        ModuleProfileAssets.configure(context, coreOnly = true)
        context.getSharedPreferences("omniflow_zip_probe_v1_media", Context.MODE_PRIVATE).edit()
            .putString("active", "1-${"a".repeat(64)}.jar").commit()
        val module = ModulePreferences.list(context).single { it["id"] == "media" }
        assertEquals(true, module["installed"])
        assertEquals(true, module["canDisable"])
        assertEquals(false, module["enabled"])
        assertEquals(ModuleCapabilityProtocolV1.Code.MODULE_INCOMPATIBLE,
            ModulePreferences.resolveCapability(context, "media.play", 1).code)
        ModulePreferences.setEnabled(context, "media", false)
        assertEquals(ModuleCapabilityProtocolV1.Code.MODULE_DISABLED,
            ModulePreferences.resolveCapability(context, "media.play", 1).code)
    }

    @Test fun browserOffSurvivesASecondReaderWithoutAffectingOtherCapabilities() {
        assertTrue(ModulePreferences.isEnabled(context, ModuleCatalog.BROWSER))
        val initial = ModulePreferences.list(context)
        assertEquals(ModuleCatalog.modules.size, initial.size)
        assertTrue(initial.all { it["enabled"] == true })
        ModulePreferences.setEnabled(context, "browser", false)
        assertFalse(ModulePreferences.isEnabled(context, "browser"))
        assertTrue(ModulePreferences.isEnabled(context, "rss"))
        assertTrue(ModulePreferences.isEnabled(context, "media"))
        val persisted = context.getSharedPreferences("omniflow_modules_v1", Context.MODE_PRIVATE)
            .getStringSet("disabled_module_ids", null)
        assertEquals(setOf("browser"), persisted)
        ModulePreferences.setEnabled(context, "browser", true)
        assertTrue(ModulePreferences.isEnabled(context, "browser"))
    }

    @Test fun capabilityDiscoveryReportsActualInstallGateAndDisableState() {
        val available = ModulePreferences.resolveCapability(context, "web.open", 1)
        assertEquals("browser", available.moduleId)
        assertEquals(ModuleCapabilityProtocolV1.Code.AVAILABLE, available.code)
        val snapshot = ModulePreferences.capabilities(context)
        assertTrue(snapshot.any {
            it["capabilityId"] == "router.open" && it["moduleId"] == "core" &&
                it["available"] == true
        })
        ModulePreferences.setEnabled(context, "browser", false)
        val disabled = ModulePreferences.resolveCapability(context, "web.reader", 1)
        assertEquals(ModuleCapabilityProtocolV1.Code.MODULE_DISABLED, disabled.code)
        assertEquals(ModuleCapabilityProtocolV1.Code.MODULE_INCOMPATIBLE,
            ModulePreferences.resolveCapability(context, "media.play", 2).code)
        assertEquals(ModuleCapabilityProtocolV1.Code.UNKNOWN_CAPABILITY,
            ModulePreferences.resolveCapability(context, "unknown.foo", 1).code)
    }

    @Test fun unsupportedAndUnknownFlagsMustNotRewritePreferences() {
        assertThrows(IllegalArgumentException::class.java) {
            ModulePreferences.setEnabled(context, "rss", false)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ModulePreferences.setEnabled(context, "legacy_room", false)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ModulePreferences.setEnabled(context, "browser", null)
        }
        assertNull(context.getSharedPreferences("omniflow_modules_v1", Context.MODE_PRIVATE)
            .getStringSet("disabled_module_ids", null))
    }
}
