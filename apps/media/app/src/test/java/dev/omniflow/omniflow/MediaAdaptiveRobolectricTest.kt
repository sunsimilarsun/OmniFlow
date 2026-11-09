package dev.omniflow.omniflow

import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.SQLiteMode
import org.json.JSONObject
import org.json.JSONArray
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class MediaAdaptiveRobolectricTest {
    @Test fun selectedHlsAndDashResourcesRemainReadableWithoutUpstream() {
        val baseUrl = System.getProperty("omniflow.media.fixtureUrl")
        assumeTrue("Generate fixtures and provide mediaFixtureBaseUrl to run adaptive HTTP integration", !baseUrl.isNullOrBlank())
        val reports = MediaAdaptiveCacheScenario.run(RuntimeEnvironment.getApplication(), baseUrl!!)
        val values = JSONArray()
        reports.forEach { report ->
            values.put(JSONObject().put("kind", report.kind)
                .put("selectedTrackCount", report.selectedTrackCount)
                .put("offlineResourceCount", report.offlineResourceCount)
                .put("cacheBytesAfterScenario", report.cacheBytes)
                .put("onlySelectedTracks", report.onlySelectedTracks))
        }
        val json = JSONObject().put("reports", values)
            .put("runtime", "Actual Media3 1.9.4 HlsDownloader/DashDownloader under Robolectric")
            .put("offlineDataSource", "CacheDataSource with no upstream factory")
            .put("trackSelection", "Explicit frozen StreamKeys; DownloadHelper UI selection not exercised")
            .put("notVerified", JSONArray(listOf("decoder rendering", "Android services", "encrypted HLS", "DRM", "real Browser APK")))
        val cacheReport = File(System.getProperty("omniflow.media.evidence") ?: "build/reports/cache-byte-plane.json")
        val output = File(cacheReport.parentFile, "adaptive-byte-plane.json")
        output.parentFile?.mkdirs()
        output.writeText(json.toString(2) + "\n")
        println("MEDIA_ADAPTIVE_EVIDENCE " + json.toString())
    }
}
