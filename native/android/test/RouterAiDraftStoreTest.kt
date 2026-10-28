package dev.omniflow.omniflow

import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Real preference journal and concurrent native CAS; no HTTP or fabricated send receipt. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class RouterAiDraftStoreTest {
    private lateinit var preferences: SharedPreferences
    private lateinit var controlled: ControlledPreferences
    private lateinit var store: RouterAiDraftStore

    @Before fun prepare() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        preferences = context.getSharedPreferences(RouterAiDraftStore.PREFERENCES, Context.MODE_PRIVATE)
        preferences.edit().clear().commit()
        forgetProcessPermits()
        controlled = ControlledPreferences(preferences)
        store = RouterAiDraftStore(controlled)
    }

    /** A recreated store is not a process restart: the live Router->Main handoff shares this map.
     * Clear ONLY this process-local permit cache to model loss on process death. */
    private fun forgetProcessPermits() {
        val field = RouterAiDraftStore::class.java.getDeclaredField("freshPermits")
        field.isAccessible = true
        (field.get(null) as MutableMap<*, *>).clear()
    }

    private fun rejected(code: String, work: () -> Unit) {
        assertEquals(code, assertThrows(RouterAiDraftFailure::class.java) { work() }.code)
    }

    @Test fun restartReadsExactImmutableInputAndOriginalIdentityWithoutGrantingANewPermit() {
        val input = "  原文\r\n保留 Emoji 🧮 和缩进  "
        val created = store.create(input, grantAutomatic = true)
        forgetProcessPermits()
        val restored = RouterAiDraftStore(preferences)
        assertEquals(created, restored.read(created.requestId))
        assertEquals(input, restored.read(created.requestId)!!.rawInput)
        assertFalse(restored.takeFreshAutomaticPermit(created.requestId, input))
    }

    @Test fun explicitLiveTapGrantsExactlyOnePermitAcrossNativeStoreInstances() {
        val draft = store.create("live explicit input", grantAutomatic = true)
        val mainActivityStore = RouterAiDraftStore(preferences)
        assertTrue(mainActivityStore.takeFreshAutomaticPermit(draft.requestId, draft.rawInput))
        assertFalse(store.takeFreshAutomaticPermit(draft.requestId, draft.rawInput))
        assertEquals("pending", store.read(draft.requestId)!!.state)
    }

    @Test fun createApiAndRecoveredReadNeverManufactureAutomaticPermission() {
        val apiDraft = store.create("explicit workspace draft")
        assertFalse(store.takeFreshAutomaticPermit(apiDraft.requestId, apiDraft.rawInput))
        assertFalse(RouterAiDraftStore(preferences).takeFreshAutomaticPermit(apiDraft.requestId, apiDraft.rawInput))
        val fresh = store.create("unaltered original", grantAutomatic = true)
        assertFalse(store.takeFreshAutomaticPermit(fresh.requestId, "edited input"))
        assertFalse(store.takeFreshAutomaticPermit(fresh.requestId, fresh.rawInput))
    }

    @Test fun concurrentClaimersGetOneReservedCommitAndOneRevisionConflict() {
        val draft = store.create("one request")
        val start = CountDownLatch(1)
        val threads = Executors.newFixedThreadPool(2)
        try {
            val jobs = (1..2).map {
                threads.submit<String> {
                    start.await(5, TimeUnit.SECONDS)
                    try {
                        RouterAiDraftStore(preferences).transition(draft.requestId, 1, "dispatchReserved")
                        "reserved"
                    } catch (error: RouterAiDraftFailure) { error.code }
                }
            }
            start.countDown()
            assertEquals(listOf("DRAFT_REVISION_CONFLICT", "reserved"),
                jobs.map { it.get(5, TimeUnit.SECONDS) }.sorted())
            val current = store.read(draft.requestId)!!
            assertEquals(2L, current.revision)
            assertEquals("dispatchReserved", current.state)
            assertEquals(draft.rawInput, current.rawInput)
        } finally { threads.shutdownNow() }
    }

    @Test fun reservedAndUnknownRequestsCannotResetToPendingOrRegainPermission() {
        val draft = store.create("possibly sent", grantAutomatic = true)
        val reserved = store.transition(draft.requestId, 1, "dispatchReserved")
        assertFalse(store.takeFreshAutomaticPermit(draft.requestId, draft.rawInput))
        forgetProcessPermits()
        val recreated = RouterAiDraftStore(preferences)
        assertEquals(reserved, recreated.read(draft.requestId))
        rejected("DRAFT_TRANSITION_REJECTED") { recreated.transition(draft.requestId, 2, "pending") }
        val unknown = recreated.transition(draft.requestId, 2, "deliveryUnknown", "timeout")
        assertEquals("possibly sent", unknown.rawInput)
        assertEquals(3L, unknown.revision)
        rejected("DRAFT_TRANSITION_REJECTED") { recreated.transition(draft.requestId, 3, "pending") }
        assertEquals(unknown, recreated.read(draft.requestId))
    }

    @Test fun acknowledgedAndCancelledRetainOpaqueIdentityButClearRawAndCannotRevive() {
        val first = store.create("sensitive sent text")
        val reserved = store.transition(first.requestId, 1, "dispatchReserved")
        val delivered = store.transition(first.requestId, reserved.revision, "acknowledged", deliveredMessageId = "ai-user-message-1")
        assertNull(delivered.rawInput)
        assertEquals("ai-user-message-1", delivered.deliveredMessageId)
        assertFalse(preferences.getString("journal", null)!!.contains("sensitive sent text"))
        rejected("DRAFT_TRANSITION_REJECTED") { store.transition(first.requestId, delivered.revision, "pending") }
        val second = store.create("sensitive cancelled text")
        val cancelled = store.transition(second.requestId, 1, "cancelled", "cancelled")
        assertNull(cancelled.rawInput)
        assertFalse(preferences.getString("journal", null)!!.contains("sensitive cancelled text"))
        rejected("DRAFT_TRANSITION_REJECTED") { store.transition(second.requestId, cancelled.revision, "dispatchReserved") }
        assertEquals(delivered, RouterAiDraftStore(preferences).read(first.requestId))
        assertEquals(cancelled, RouterAiDraftStore(preferences).read(second.requestId))
    }

    @Test fun supersedeRetiresUnattemptedOriginalAndAddsNewInputInOneCommit() {
        val original = store.create("original", grantAutomatic = true)
        val before = controlled.commits
        val replacement = store.create("edited original", original.requestId)
        assertEquals(before + 1, controlled.commits)
        val retired = store.read(original.requestId)!!
        assertEquals("cancelled", retired.state)
        assertNull(retired.rawInput)
        assertEquals("edited original", store.read(replacement.requestId)!!.rawInput)
        assertNotEquals(original.requestId, replacement.requestId)
        assertFalse(store.takeFreshAutomaticPermit(original.requestId, original.rawInput))
        assertFalse(store.takeFreshAutomaticPermit(replacement.requestId, replacement.rawInput))
        val committed = JSONObject(controlled.lastEncoded!!).getJSONArray("drafts")
        assertEquals(2, committed.length())
        assertEquals("cancelled", committed.getJSONObject(0).getString("state"))
        assertEquals("pending", committed.getJSONObject(1).getString("state"))
    }

    @Test fun failedSupersedeDoesNotDropOldInputOrExposeAPartialReplacement() {
        val original = store.create("keep original")
        val before = preferences.getString("journal", null)
        controlled.failCommits = true
        rejected("DRAFT_WRITE_UNCERTAIN") { store.create("replacement not committed", original.requestId, true) }
        assertEquals(before, preferences.getString("journal", null))
        assertEquals(original, RouterAiDraftStore(preferences).read(original.requestId))
        assertEquals(1, RouterAiDraftStore(preferences).list().size)
        val attemptedId = JSONObject(controlled.lastEncoded!!).getJSONArray("drafts").getJSONObject(1).getString("requestId")
        assertFalse(store.takeFreshAutomaticPermit(attemptedId, "replacement not committed"))
    }

    @Test fun supersedingAnAttemptedRequestKeepsItsUnknownEvidenceAndRequiresCapacityForBoth() {
        val limited = RouterAiDraftStore(preferences, activeLimit = 1, recordLimit = 8)
        val original = limited.create("unknown original")
        limited.transition(original.requestId, 1, "dispatchReserved")
        val unknown = limited.transition(original.requestId, 2, "deliveryUnknown", "transport_failed")
        rejected("DRAFT_ACTIVE_LIMIT") { limited.create("new intentional request", original.requestId) }
        assertEquals(unknown, limited.read(original.requestId))
        val larger = RouterAiDraftStore(preferences, activeLimit = 2, recordLimit = 8)
        val replacement = larger.create("new intentional request", original.requestId)
        assertEquals(unknown, larger.read(original.requestId))
        assertEquals("pending", replacement.state)
        assertFalse(larger.takeFreshAutomaticPermit(replacement.requestId, replacement.rawInput))
    }

    @Test fun falseOrUnverifiableCommitNeverIssuesFreshAutomaticPermit() {
        controlled.failCommits = true
        rejected("DRAFT_WRITE_UNCERTAIN") { store.create("not saved", grantAutomatic = true) }
        var attempted = JSONObject(controlled.lastEncoded!!).getJSONArray("drafts").getJSONObject(0).getString("requestId")
        assertNull(preferences.getString("journal", null))
        assertFalse(store.takeFreshAutomaticPermit(attempted, "not saved"))
        controlled.writeBeforeFailure = true
        rejected("DRAFT_WRITE_UNCERTAIN") { store.create("uncertain write", grantAutomatic = true) }
        attempted = JSONObject(controlled.lastEncoded!!).getJSONArray("drafts").getJSONObject(0).getString("requestId")
        assertEquals("pending", RouterAiDraftStore(preferences).read(attempted)!!.state)
        assertFalse(store.takeFreshAutomaticPermit(attempted, "uncertain write"))
    }

    @Test fun corruptAndUnsupportedJournalsAreNotOverwritten() {
        for (bad in listOf("{broken", "{\"schemaVersion\":999,\"drafts\":[]}")) {
            preferences.edit().putString("journal", bad).commit()
            rejected("DRAFT_CORRUPT") { store.create("must not replace") }
            assertEquals(bad, preferences.getString("journal", null))
        }
    }

    @Test fun coercibleWrongTypesAndInvalidUtcDatesAreCorruptRatherThanNormalized() {
        store.create("valid retained input")
        val original = preferences.getString("journal", null)!!
        val variants = listOf(
            JSONObject(original).put("schemaVersion", "1"),
            JSONObject(original).also { it.getJSONArray("drafts").getJSONObject(0).put("revision", 1.5) },
            JSONObject(original).also { it.getJSONArray("drafts").getJSONObject(0).put("revision", "1") },
            JSONObject(original).also { it.getJSONArray("drafts").getJSONObject(0).put("rawInput", 42) },
            JSONObject(original).also { it.getJSONArray("drafts").getJSONObject(0).put("createdAt", "2026-99-99T25:61:61.000Z") }
        )
        for (variant in variants) {
            val bad = variant.toString()
            preferences.edit().putString("journal", bad).commit()
            rejected("DRAFT_CORRUPT") { store.create("must not normalize old values") }
            assertEquals(bad, preferences.getString("journal", null))
        }
    }

    @Test fun activeAndTotalCapacityFailClosedWithoutEvictingOldRequestIds() {
        val limited = RouterAiDraftStore(preferences, activeLimit = 1, recordLimit = 2)
        val first = limited.create("first")
        rejected("DRAFT_ACTIVE_LIMIT") { limited.create("second") }
        limited.transition(first.requestId, 1, "cancelled", "cancelled")
        val second = limited.create("second")
        limited.transition(second.requestId, 1, "cancelled", "cancelled")
        val before = preferences.getString("journal", null)
        rejected("DRAFT_CAPACITY") { limited.create("third") }
        assertEquals(before, preferences.getString("journal", null))
        assertEquals("cancelled", limited.read(first.requestId)!!.state)
        assertEquals("cancelled", limited.read(second.requestId)!!.state)
    }

    @Test fun boundedListDoesNotEvictOlderTerminalReceiptsOrReExposeTheirText() {
        val ids = mutableListOf<String>()
        repeat(20) {
            val draft = store.create("private terminal text " + it)
            ids += draft.requestId
            store.transition(draft.requestId, 1, "cancelled", "cancelled")
        }
        val listed = RouterAiDraftStore(preferences).list()
        assertEquals(16, listed.size)
        assertTrue(listed.all { it.rawInput == null })
        assertEquals("cancelled", store.read(ids.first())!!.state)
        assertNull(store.read(ids.first())!!.rawInput)
        assertFalse(preferences.getString("journal", null)!!.contains("private terminal text"))
    }

    private class ControlledPreferences(private val backing: SharedPreferences) : SharedPreferences by backing {
        var failCommits = false
        var writeBeforeFailure = false
        var commits = 0
        var lastEncoded: String? = null
        override fun edit(): SharedPreferences.Editor {
            val original = backing.edit()
            return object : SharedPreferences.Editor by original {
                override fun putString(key: String?, value: String?): SharedPreferences.Editor {
                    if (key == "journal") lastEncoded = value
                    original.putString(key, value)
                    return this
                }
                override fun commit(): Boolean {
                    commits++
                    if (failCommits) {
                        if (writeBeforeFailure) original.commit()
                        return false
                    }
                    return original.commit()
                }
            }
        }
    }
}
