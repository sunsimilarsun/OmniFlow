package dev.omniflow.omniflow

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import org.junit.Test
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.SQLiteMode
import org.json.JSONObject
import org.json.JSONArray
import java.io.File
import java.util.UUID

/** Real Media3 cache/network byte-plane test on the JVM; not Android FGS/playback verification. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
@OptIn(UnstableApi::class)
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
            .put("seekCompletedBeforeDownloadComplete", report.seekCompletedBeforeDownloadComplete)
            .put("seekElapsedMs", report.seekElapsedMs).put("downloadElapsedMs", report.downloadElapsedMs)
            .put("ignoredRangeBodyBytesRead", report.ignoredRangeBodyBytesRead)
            .put("changedVersionRejected", report.changedVersionRejected)
            .put("omittedValidatorRejected", report.omittedValidatorRejected)
            .put("truncatedRangeHeaderRejected", report.truncatedRangeHeaderRejected)
            .put("shortened416Rejected", report.shortened416Rejected)
            .put("closeFailureReleasedLock", report.closeFailureReleasedLock)
            .put("rangeRequests", JSONArray(report.rangeRequests))
            .put("notVerified", JSONArray(listOf("ExoPlayer rendering", "DownloadService lifecycle",
                "process recovery", "HLS or DASH complete offline tracks", "Browser APK handoff")))
        val output = File(System.getProperty("omniflow.media.evidence")
            ?: "build/reports/media-cache-integration.json")
        output.parentFile?.mkdirs()
        output.writeText(json.toString(2) + "\n")
        println("MEDIA_CACHE_EVIDENCE " + json.toString())
    }

    @Test fun initialHoleIsSmallButUnknownAndNoRangeLocksRemainSequential() {
        val context = RuntimeEnvironment.getApplication()
        val directory = File(context.cacheDir, "media-hole-locks-" + UUID.randomUUID())
        val database = StandaloneDatabaseProvider(context)
        val cache = SimpleCache(directory, NoOpCacheEvictor(), database)
        val bounded = MediaBoundedCache(cache)
        val unset = C.LENGTH_UNSET.toLong()
        try {
            cache.applyContentMetadataMutations("range",
                ContentMetadataMutations().set("custom_media_range", 1L))
            val initial = bounded.startReadWrite("range", 0, unset)
            try {
                assertEquals(MediaBoundedCache.INITIAL_BYTES, initial.length)
                assertNull(bounded.startReadWriteNonBlocking("range", initial.length - 1, 1))
                val next = checkNotNull(bounded.startReadWriteNonBlocking("range", initial.length, unset))
                try { assertEquals(MediaBoundedCache.BLOCK_BYTES, next.length) }
                finally { bounded.releaseHoleSpan(next) }
            } finally { bounded.releaseHoleSpan(initial) }
            val small = checkNotNull(bounded.startReadWriteNonBlocking("range", 0, 48))
            try { assertEquals(48L, small.length) } finally { bounded.releaseHoleSpan(small) }

            cache.applyContentMetadataMutations("no-range",
                ContentMetadataMutations()
                    .set("custom_media_range", 1L).set("custom_media_no_range", 1L))
            for (key in listOf("unknown", "no-range")) {
                val sequential = bounded.startReadWrite(key, 0, unset)
                try {
                    assertEquals(unset, sequential.length)
                    assertNull(bounded.startReadWriteNonBlocking(key, MediaBoundedCache.BLOCK_BYTES * 2, 1))
                } finally { bounded.releaseHoleSpan(sequential) }
            }
        } finally {
            try { cache.release() } finally { database.close(); directory.deleteRecursively() }
        }
    }
}
