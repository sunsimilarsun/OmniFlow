package dev.omniflow.omniflow

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Before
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
        context.getSharedPreferences("omniflow_modules_v1", Context.MODE_PRIVATE)
            .edit().clear().commit()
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
