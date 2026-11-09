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
class MediaMp4ExtractorRobolectricTest {
    @Test fun headAndTailMetadataSupportExtractionAndOfflineSeek() {
        val baseUrl = System.getProperty("omniflow.media.fixtureUrl")
        assumeTrue("Generate fixtures and provide mediaFixtureBaseUrl to run MP4 extraction", !baseUrl.isNullOrBlank())
        val reports = MediaMp4ExtractorScenario.run(RuntimeEnvironment.getApplication(), baseUrl!!)
        val values = JSONArray()
        reports.forEach { report ->
            values.put(JSONObject().put("fixture", report.fixture)
                .put("resourceBytes", report.resourceBytes).put("durationUs", report.durationUs)
                .put("seekable", report.seekable).put("trackCount", report.trackCount)
                .put("sampleMimeTypes", JSONArray(report.sampleMimeTypes))
                .put("extractedSamples", report.extractedSamples)
                .put("extractorSeekCount", report.extractorSeekCount)
                .put("nonzeroOpenedOffsets", JSONArray(report.nonzeroOpenedOffsets))
                .put("extractorReadCalls", report.extractorReadCalls)
                .put("extractionElapsedMs", report.extractionElapsedMs)
                .put("cachedResourceBytes", report.cachedResourceBytes)
                .put("networkRequests", report.networkRequests).put("networkBytesRead", report.networkBytesRead)
                .put("serverBodyBytes", report.serverBodyBytes).put("serverOverlapBytes", report.serverOverlapBytes)
                .put("serverRequests", report.serverRequests).put("requestedRanges", JSONArray(report.requestedRanges))
                .put("offlineSeekOffset", report.offlineSeekOffset).put("offlineSamples", report.offlineSamples)
                .put("offlineAdditionalNetworkBytes", report.offlineAdditionalNetworkBytes)
                .put("offlineAdditionalServerBytes", report.offlineAdditionalServerBytes))
        }
        val json = JSONObject().put("reports", values)
            .put("runtime", "Actual Media3 1.9.4 Mp4Extractor and production HTTP/cache adapters under Robolectric")
            .put("networkAccounting", "networkBytesRead counts client consumption; serverBodyBytes and serverOverlapBytes count origin writes")
            .put("offlineDataSource", "CacheDataSource with no upstream factory")
            .put("notVerified", JSONArray(listOf("device decoding", "first rendered frame", "foreground services", "process recovery")))
        val cacheReport = File(System.getProperty("omniflow.media.evidence") ?: "build/reports/cache-byte-plane.json")
        val output = File(cacheReport.parentFile, "mp4-extractor.json")
        output.parentFile?.mkdirs()
        output.writeText(json.toString(2) + "\n")
        println("MEDIA_MP4_EXTRACTOR_EVIDENCE " + json.toString())
    }
}
