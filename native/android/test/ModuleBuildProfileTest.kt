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
    @Test fun onlyKnownPlatformSplitNamesJoinCoreOnlyHost() {
        assertEquals(setOf("media", "browser"), ModuleBuildProfile.mergeInstalledIds(
            "core", emptySet(), setOf("media", "config.en", "fake_media", "browser")))
        assertEquals(emptySet<String>(), ModuleBuildProfile.mergeInstalledIds(
            "core", emptySet(), setOf("config.media", "media_fake")))
        assertEquals(setOf("notes"), ModuleBuildProfile.mergeInstalledIds(
            "core", emptySet(), setOf("notes", "config.en", "not_a_module")))
        assertEquals(emptySet<String>(), ModuleBuildProfile.mergeInstalledIds(
            "core", setOf("notes"), setOf("media")))
        assertEquals(setOf("notes"), ModuleBuildProfile.mergeInstalledIds(
            "full", setOf("notes"), setOf("media")))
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
