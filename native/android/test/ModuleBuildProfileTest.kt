package dev.omniflow.omniflow

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ModuleBuildProfileTest {
    @Test fun coreDeclarationCannotBundleBusinessModules() {
        assertEquals(emptySet<String>(), ModuleBuildProfile.declaredIds("core", emptySet()))
        assertEquals(emptySet<String>(), ModuleBuildProfile.declaredIds("core", setOf("browser")))
        assertEquals(setOf("browser"), ModuleBuildProfile.declaredIds("full", setOf("browser")))
    }

    @Test fun fullHostEmbedsHonestSignedApkModuleMembership() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manifest = context.assets.open(ModuleBuildProfile.ASSET_NAME).use {
            JSONObject(it.readBytes().toString(Charsets.UTF_8))
        }
        assertEquals(1, manifest.getInt("schemaVersion"))
        assertEquals("full", manifest.getString("profile"))
        val installed = ModuleBuildProfile.installedIds(context)
        assertEquals(ModuleCatalog.modules.map { it.id }.toSet(), installed)
        assertTrue(ModulePreferences.list(context).all { it["installed"] == true })
    }
}
