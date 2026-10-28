package dev.omniflow.omniflow

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class FeatureEntryPointsTest {
    @Test fun stableBrowserIntentDoesNotRequireFeatureImplementationClass() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val launch = FeatureEntryPoints.browser(
            context, "https://example.org/article", reader = true)
        assertEquals(FeatureEntryPoints.BROWSER_ACTIVITY, launch.component?.className)
        assertEquals(context.packageName, launch.component?.packageName)
        assertEquals("https://example.org/article",
            launch.getStringExtra(FeatureEntryPoints.BROWSER_URL))
        assertTrue(launch.getBooleanExtra(FeatureEntryPoints.BROWSER_READER, false))
    }

    @Test fun homeCanLaunchBrowserWithoutCreatingAnotherDocument() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val launch = FeatureEntryPoints.browser(context, newDocument = false)
        assertEquals(FeatureEntryPoints.BROWSER_ACTIVITY, launch.component?.className)
        assertEquals(0, launch.flags and
            (android.content.Intent.FLAG_ACTIVITY_NEW_DOCUMENT or
             android.content.Intent.FLAG_ACTIVITY_MULTIPLE_TASK))
    }

    @Test fun stableHomeAndMediaIntents() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val media = FeatureEntryPoints.mediaResume(context)
        assertEquals(FeatureEntryPoints.MEDIA_PLAYER_ACTIVITY, media.component?.className)
        assertTrue(media.getBooleanExtra(FeatureEntryPoints.MEDIA_RESUME_SESSION, false))
        val home = FeatureEntryPoints.homePreview(context)
        assertEquals(FeatureEntryPoints.HOME_ACTIVITY, home.component?.className)
        assertTrue(home.getBooleanExtra(FeatureEntryPoints.HOME_PREVIEW, false))
    }

    @Test fun unknownModuleIsNeverAssumedInstalled() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertFalse(FeatureEntryPoints.isAvailable(context, "nonexistent_module"))
    }
}
