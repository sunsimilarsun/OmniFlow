package dev.omniflow.omniflow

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

/** Real Media3 cache/network byte-plane test on the JVM; not Android FGS/playback verification. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class MediaCacheRobolectricTest {
    @Test fun sharedCacheConcurrentReadSeekDuplicateAndOffline() {
        val report = MediaCacheIntegrationScenario.run(RuntimeEnvironment.getApplication())
        val json = JSONObject()
            .put("runtime", "Robolectric 4.14.1 / Android 15 shadows / actual Media3 1.9.4 cache and HTTP classes")
            .put("resourceBytes", report.resourceBytes)
            .put("servedBodyBytes", report.servedBodyBytes)
            .put("requestCount", report.requestCount)
            .put("largestRangeBytes", report.largestRangeBytes)
            .put("duplicateSaveAdditionalBytes", report.duplicateSaveAdditionalBytes)
            .put("offlineAdditionalBytes", report.offlineAdditionalBytes)
            .put("seekRequestedBeforeDownloadComplete", report.seekRequestedBeforeDownloadComplete)
            .put("ignoredRangeBodyBytesRead", report.ignoredRangeBodyBytesRead)
            .put("changedVersionRejected", report.changedVersionRejected)
            .put("omittedValidatorRejected", report.omittedValidatorRejected)
            .put("rangeRequests", JSONArray(report.rangeRequests))
            .put("notVerified", JSONArray(listOf("ExoPlayer rendering", "DownloadService lifecycle",
                "process recovery", "HLS or DASH complete offline tracks", "Browser APK handoff")))
        val output = File(System.getProperty("omniflow.media.evidence")
            ?: "build/reports/media-cache-integration.json")
        output.parentFile?.mkdirs()
        output.writeText(json.toString(2) + "\n")
        println("MEDIA_CACHE_EVIDENCE " + json.toString())
    }
}
