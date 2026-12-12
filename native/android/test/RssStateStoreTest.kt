package dev.omniflow.omniflow

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class RssStateStoreTest {
    private lateinit var context: Context
    private lateinit var store: RssStateStore

    @Before fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        File(context.filesDir, "omniflow_rss_v1").deleteRecursively()
        store = RssStateStore(context)
    }

    private val feed = RssSubscription("feed_a", "Kotlin", "https://example.com/rss.xml",
        folder = "Tech", refreshMinutes = 15)

    @Test fun addingEditingAndRemovingFeedsDoesNotRequireBrowserNotesOrHome() {
        assertTrue(store.upsert(feed))
        assertFalse(store.upsert(feed.copy(title = "Kotlin News")))
        assertEquals("Kotlin News", RssStateStore(context).config().sources.single().title)
        try { store.upsert(feed.copy(id = "another_id")) ; fail("duplicate URL accepted") }
        catch (failure: RssDomainFailure) {
            assertEquals("SUBSCRIPTION_DUPLICATE", failure.code)
        }
        store.remove("feed_a")
        assertTrue(RssStateStore(context).config().sources.isEmpty())
    }

    @Test fun subscriptionsReadStateAndFavoritesPersistAcrossRestart() {
        store.upsert(feed)
        val itemId = RssDomain.articleIdentity("feed_a", "https://example.com/a", "A")
        store.markRead(listOf(itemId))
        store.markRead(listOf(itemId), true)
        val reopened = RssStateStore(context).config()
        assertEquals(setOf(itemId), reopened.read)
        assertEquals(setOf(itemId), reopened.favorites)
        assertEquals(listOf("Tech"), reopened.sources.map { it.folder })
        store.markRead(listOf(itemId), false)
        assertTrue(RssStateStore(context).config().favorites.isEmpty())
    }

    @Test fun opmlImportIsIdempotentAndRecognizesExistingSubscription() {
        store.upsert(feed)
        val opml = """<opml version="2.0"><body>
            <outline text="Technology"><outline text="Existing"
              xmlUrl="https://example.com/rss.xml"/>
              <outline text="Other" xmlUrl="https://example.org/atom.xml"/>
            </outline></body></opml>"""
        assertEquals(1 to 1, store.importOpml(opml))
        assertEquals(2, store.config().sources.size)
        assertEquals(0 to 2, store.importOpml(opml))
        val imported = store.config().sources.first { it.endpoint.contains("example.org") }
        assertEquals("Technology", imported.folder)
        assertEquals(2, RssDomain.decodeOpml(
            RssDomain.encodeOpml(store.config().sources)).size)
    }

    @Test fun corruptedAuthorityCannotBeSilentlyReplacedWithEmptyConfig() {
        store.upsert(feed)
        val config = File(context.filesDir, "omniflow_rss_v1/subscriptions.json")
        config.writeText("this is not JSON")
        try {
            store.config(); fail("Should not silently reset invalid data")
        } catch (failure: RssDomainFailure) {
            assertEquals("STATE_INVALID", failure.code)
        }
        try { store.upsert(feed.copy(title="Overwrite")); fail("Should not overwrite corrupt file") }
        catch (_: RssDomainFailure) { }
        assertEquals("this is not JSON", config.readText())
    }

    @Test fun boundedRefreshPersistsArticlesAndErrorReceipts() {
        store.upsert(feed)
        RssRefresh.run(context, "manual_first") {
            """<rss><channel><item><title>Today</title>
               <link>https://example.com/news</link>
               <description>Fresh</description></item></channel></rss>"""
        }
        val first = RssStateStore(context).cache()
        assertEquals("Today", first.articles.single().title)
        assertEquals("", first.status["feed_a"]!!.error)
        assertEquals(1, first.status["feed_a"]!!.history.size)
        // The same immediate retry is suppressed by the per-feed minimum interval.
        RssRefresh.run(context, "manual_repeat") { fail("Duplicate refresh"); "<rss/>" }
        assertEquals(1, store.cache().status["feed_a"]!!.history.size)
    }

    @Test fun failedRefreshRetainsLastSuccessfulArticlesAndRecordsBackoff() {
        store.upsert(feed)
        val fetchedAt = System.currentTimeMillis() - 3600_000
        val article = RssArticle("a".repeat(32), feed.id,
            "Old", "https://example.com/old", "Kept", "")
        store.finish(feed, listOf(article), null, "", 0, fetchedAt)
        RssRefresh.run(context, "manual_network") {
            throw RssNetworkFailure("NETWORK_FAILED")
        }
        val cached = store.cache()
        assertEquals("Old", cached.articles.single().title)
        assertEquals("NETWORK_FAILED", cached.status[feed.id]!!.error)
        assertTrue(cached.status[feed.id]!!.retryAt > System.currentTimeMillis())
    }

    @Test fun disablingOrDeletingAFeedBeforeRefreshResponseRejectsStaleGeneration() {
        store.upsert(feed)
        store.markStart(feed.id, System.currentTimeMillis())
        store.upsert(feed.copy(endpoint = "https://example.com/new.xml"))
        val article = RssArticle("a".repeat(32), feed.id, "Old source", "", "", "")
        assertFalse(store.finish(feed, listOf(article), null, "", 0, System.currentTimeMillis()))
        assertTrue(store.cache().articles.isEmpty())
        store.remove(feed.id)
        assertTrue(store.config().sources.isEmpty())
    }

    @Test fun concurrentRefreshRequestsCannotDuplicateNetworkWork() {
        store.upsert(feed)
        val started = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)
        try {
            val first = executor.submit {
                RssRefresh.run(context, "manual_one") {
                    started.countDown()
                    if (!resume.await(5, TimeUnit.SECONDS)) fail("timeout")
                    "<rss><channel/></rss>"
                }
            }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            RssRefresh.run(context, "manual_two") { fail("Second fetch must not start"); "<rss/>" }
            resume.countDown()
            first.get(5, TimeUnit.SECONDS)
            assertFalse(RssRefresh.isBusy())
        } finally {
            resume.countDown()
            executor.shutdownNow()
        }
    }

    @Test fun interruptedPersistedRefreshDoesNotClaimSuccess() {
        store.upsert(feed)
        store.markStart(feed.id, System.currentTimeMillis())
        val snapshot = RssStateStore(context).cache().status[feed.id]!!
        assertTrue(snapshot.inFlight)
        assertEquals(0L, snapshot.fetchedAt)
        // The UI reports INTERRUPTED if persisted inflight=true but no task exists.
        assertFalse(RssRefresh.isBusy())
    }

    @Test fun apiCardMetricIsAReadOnlyScalarNotExecutableJsonPath() {
        assertEquals("63", RssNetwork.extractApiMetric(
            """{"data":{"remaining":63,"token":"secret"}}""", "data.remaining"))
        try { RssNetwork.extractApiMetric("""{"data":{}}""", "data.missing")
            fail("Missing metric accepted") } catch (failure: RssNetworkFailure) {
            assertEquals("METRIC_NOT_FOUND", failure.code)
        }
    }
}
