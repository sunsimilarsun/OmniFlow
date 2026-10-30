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
class OmniUiPreferencesTest {
    private lateinit var context: Context
    @Before fun reset() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("omniflow_ui_preferences_v1", Context.MODE_PRIVATE).edit().clear().commit()
        OmniUiPreferences.read(context)
    }

    @Test fun nativeMenuUpdateMergesNewestIconAndDisplaySettings() {
        val saved = SearchUiPreferences(sourceIcons = mapOf("web" to "pack:com.example.icons:browser"),
            showSourceLabels = false)
        OmniUiPreferences.write(context, saved)
        val updated = OmniUiPreferences.update(context) { it.copy(theme = OmniThemeMode.DARK) }
        assertEquals(saved.sourceIcons, updated.sourceIcons)
        assertFalse(updated.showSourceLabels)
        assertEquals(OmniThemeMode.DARK, OmniUiPreferences.read(context).theme)
    }

    @Test fun invalidOrOversizedIconConfigurationNeverOverwritesSavedPreferences() {
        val original = SearchUiPreferences(theme = OmniThemeMode.DARK)
        OmniUiPreferences.write(context, original)
        assertThrows(IllegalArgumentException::class.java) {
            OmniUiPreferences.write(context, original.copy(sourceIcons = mapOf("web" to "file:///private")))
        }
        val large = (0 until 200).associate { "r$it".padEnd(200, 'x') to "pack:com.example.icons:${"a".repeat(128)}" }
        assertThrows(IllegalArgumentException::class.java) {
            OmniUiPreferences.write(context, original.copy(sourceIcons = large))
        }
        assertEquals(original, OmniUiPreferences.read(context))
        assertEquals(original, OmniUiPreferences.peek())
    }
}
