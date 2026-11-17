package dev.omniflow.media

import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.net.Uri
import dev.omniflow.omniflow.MediaExternalPlayer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [24, 35])
class MediaTrialExternalPlayerTest {
    private val app: Context get() = RuntimeEnvironment.getApplication()
    private val url = "https://media.example/play?token=a%2Bb&token=c+d&empty=&quality=1080"
    private fun candidate(mime: String? = "application/vnd.apple.mpegurl", uri: String = url) =
        MediaTrialPlaybackContract.Candidate(uri, "Selected media", mime)

    private fun register(packageId: String, mime: String, exported: Boolean = true, enabled: Boolean = true,
        permission: String? = null, scheme: String? = null): ComponentName {
        val component = ComponentName(packageId, "$packageId.PlayerActivity")
        val pm = shadowOf(app.packageManager)
        pm.addActivityIfNotPresent(component).apply {
            this.exported = exported
            this.enabled = enabled
            this.permission = permission
            applicationInfo.enabled = true
        }
        pm.addIntentFilterForActivity(component, IntentFilter(Intent.ACTION_VIEW).apply {
            addCategory(Intent.CATEGORY_DEFAULT)
            if (scheme != null) addDataScheme(scheme) else {
                addDataScheme("https")
                addDataScheme("http")
            }
            addDataType(mime)
        })
        return component
    }

    @Suppress("DEPRECATION")
    private fun targets(chooser: Intent): List<Intent> {
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        val first = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        return listOf(first) + chooser.getParcelableArrayExtra(Intent.EXTRA_INITIAL_INTENTS).orEmpty().map { it as Intent }
    }

    @Test fun packageManagerMatchesOnlyActualExternalPlayersAndPreservesTheUrlWithoutContext() {
        register("dev.omniflow.media", "application/vnd.apple.mpegurl")
        register("dev.omniflow.browser", "application/vnd.apple.mpegurl")
        val one = register("test.player.one", "application/vnd.apple.mpegurl")
        val two = register("test.player.two", "application/vnd.apple.mpegurl")
        val requestContext = MediaTrialPlaybackContract.RequestContext("https://media.example/", mapOf(
            "Cookie" to "synthetic_secret=1", "Referer" to "https://page.example/private", "User-Agent" to "SyntheticAgent"))
        val chooser = MediaTrialExternalPlayer.chooser(app, candidate("application/x-mpegURL").copy(requestContext = requestContext))!!
        val intents = targets(chooser)
        assertEquals(setOf(one, two), intents.map { it.component }.toSet())
        intents.forEach {
            assertEquals(Intent.ACTION_VIEW, it.action)
            assertEquals(url, it.dataString)
            assertEquals("application/vnd.apple.mpegurl", it.type)
            assertTrue(it.extras == null || it.extras!!.isEmpty)
            assertNull(it.clipData)
            assertNull(it.selector)
        }
    }

    @Test fun currentContextPackageIsExcludedEvenWhenItIsNotTheProductionMediaPackage() {
        register("test.host", "application/vnd.apple.mpegurl")
        val external = register("test.player", "application/vnd.apple.mpegurl")
        val host = object : ContextWrapper(app) { override fun getPackageName() = "test.host" }
        assertEquals(listOf(external), targets(MediaTrialExternalPlayer.chooser(host, candidate())!!).map { it.component })
    }

    @Test fun adaptiveTypesFallBackToVideoOnlyAfterExternalMatchesHaveBeenFilteredOut() {
        register("dev.omniflow.media", "application/vnd.apple.mpegurl")
        val player = register("test.video", "video/*")
        for (mime in listOf("application/vnd.apple.mpegurl", "application/dash+xml")) {
            val targets = targets(MediaTrialExternalPlayer.chooser(app, candidate(mime))!!)
            assertEquals(listOf(player), targets.map { it.component })
            assertEquals("video/*", targets.single().type)
        }
    }

    @Test fun aSpecificAdaptiveHandlerIsPreferredToTheGenericVideoFallback() {
        val exact = register("test.dash", "application/dash+xml")
        register("test.generic", "video/*")
        val targets = targets(MediaTrialExternalPlayer.chooser(app, candidate("application/dash+xml"))!!)
        assertEquals(listOf(exact), targets.map { it.component })
        assertEquals("application/dash+xml", targets.single().type)
    }

    @Test fun declaredAudioAndVideoTypesRemainLowercaseAndCorrect() {
        val audio = register("test.audio", "audio/*")
        val video = register("test.video", "video/*")
        assertEquals(audio, targets(MediaTrialExternalPlayer.chooser(app, candidate("Audio/MP4"))!!).single().component)
        assertEquals("audio/mp4", targets(MediaTrialExternalPlayer.chooser(app, candidate("Audio/MP4"))!!).single().type)
        assertEquals(video, targets(MediaTrialExternalPlayer.chooser(app, candidate("VIDEO/WEBM"))!!).single().component)
        assertEquals("video/webm", targets(MediaTrialExternalPlayer.chooser(app, candidate("VIDEO/WEBM"))!!).single().type)
    }

    @Test fun audioFileExtensionsAreInferredWithoutReadingQueryParametersAsExtensions() {
        register("test.audio", "audio/*")
        val expected = mapOf("mp3" to "audio/mpeg", "m4a" to "audio/mp4", "aac" to "audio/aac",
            "ogg" to "audio/ogg", "flac" to "audio/flac", "wav" to "audio/wav", "opus" to "audio/opus")
        expected.forEach { (extension, mime) ->
            val target = targets(MediaTrialExternalPlayer.chooser(app,
                candidate("application/octet-stream", "https://media.example/audio.$extension?file=video.mp4"))!!).single()
            assertEquals(mime, target.type)
        }
        assertNull(MediaTrialExternalPlayer.chooser(app, candidate(null, "https://media.example/play?file=audio.mp3")))
    }

    @Test fun privateDisabledAndPermissionProtectedActivitiesAreExcluded() {
        val lookup = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(url), "video/*")
        val pm = shadowOf(app.packageManager)
        fun result(packageId: String, exported: Boolean = true, enabled: Boolean = true, appEnabled: Boolean = true,
            permission: String? = null) = ResolveInfo().apply {
            isDefault = true
            activityInfo = ActivityInfo().apply {
                packageName = packageId; this.name = "$packageId.PlayerActivity"; this.exported = exported
                this.enabled = enabled; this.permission = permission
                applicationInfo = ApplicationInfo().apply { packageName = packageId; this.enabled = appEnabled }
            }
        }
        pm.addResolveInfoForIntent(lookup, listOf(result("test.private", exported = false),
            result("test.disabled", enabled = false), result("test.disabledapp", appEnabled = false),
            result("test.permission", permission = "test.permission.NOT_GRANTED"), result("test.available")))
        assertEquals(PackageManager.PERMISSION_DENIED, app.checkSelfPermission("test.permission.NOT_GRANTED"))
        val targets = targets(MediaTrialExternalPlayer.chooser(app, candidate(null))!!)
        assertEquals(listOf("test.available"), targets.map { it.component!!.packageName })
    }

    @Test fun noExternalMatchReturnsNullRatherThanAnEmptyOrSelfReferencingChooser() {
        register("dev.omniflow.media", "application/vnd.apple.mpegurl")
        register("dev.omniflow.browser", "video/*")
        assertNull(MediaTrialExternalPlayer.chooser(app, candidate()))
        assertNull(MediaTrialExternalPlayer.chooser(app, candidate(null, "blob:https://page.example/token")))
    }

    @Test fun localContentTargetsReceiveOnlyReadGrantsAndTheSelectedUri() {
        val uri = "content://synthetic.media/files/selected.mp4"
        register("dev.omniflow.media", "video/*", scheme = "content")
        val first = register("test.local.one", "video/*", scheme = "content")
        val second = register("test.local.two", "video/*", scheme = "content")
        val chooser = MediaExternalPlayer.chooser(app, uri, "video/mp4", isLocal = true)!!
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, chooser.flags and
            (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION))
        assertEquals(uri, chooser.clipData!!.getItemAt(0).uri.toString())
        val intents = targets(chooser)
        assertEquals(setOf(first, second), intents.map { it.component }.toSet())
        intents.forEach {
            assertEquals(uri, it.dataString)
            assertEquals(uri, it.clipData!!.getItemAt(0).uri.toString())
            assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, it.flags)
            assertTrue(it.extras == null || it.extras!!.isEmpty)
        }
    }

    @Test fun localCapabilityFlagDoesNotPermitFilesNetworkOrUnvalidatedContent() {
        register("test.local", "video/*", scheme = "content")
        val uri = "content://synthetic.media/files/selected.mp4"
        assertNull(MediaExternalPlayer.chooser(app, uri, "video/mp4"))
        assertNull(MediaExternalPlayer.chooser(app, "file:///sdcard/private.mp4", "video/mp4", isLocal = true))
        assertNull(MediaExternalPlayer.chooser(app, url, "video/mp4", isLocal = true))
        assertNull(MediaExternalPlayer.chooser(app, "content://user:password@synthetic.media/files/a.mp4", "video/mp4", isLocal = true))
    }
}
