package dev.omniflow.omniflow.content

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.rules.TestRule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Tests a real Room v3 SQLite source, not UI list/get pagination. Not yet run. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class S01LegacyNoteRoomSnapshotTest {
    @get:Rule val worker: TestRule = RoomWorkerRule()
    private lateinit var context: Context
    private lateinit var db: ContentDatabase
    private lateinit var repo: ContentRepository
    private val testDb = "s01_legacy_audit_test.db"

    @Before fun setup() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(testDb)
        db = ContentDatabase.open(context, testDb)
        repo = ContentRepository(db)
    }
    @After fun close() {
        if (::db.isInitialized) db.close()
        context.deleteDatabase(testDb)
    }
    private fun create(title: String, key: String): String =
        (repo.execute("create", mapOf(
            "content" to mapOf("kind" to "note", "title" to title,
                "body" to "正文：$title 🤖\r\n下一行", "bodyState" to "user_authored",
                "bodyCoverage" to "full", "bodyFormat" to "markdown",
                "tags" to listOf("数学", title)),
            "source" to mapOf("owner" to "rss", "sourceKey" to "原键/$key")
        ), key)["itemId"] as String)

    @Test fun transactionCapturesArchivedNotesIncomingEdgesAndExactSourceIdentity() {
        val a = create("甲", "key-s01-room-001")
        val b = create("乙", "key-s01-room-002")
        repo.execute("relate", mapOf("itemId" to b, "expectedRevision" to 1L,
            "toItemId" to a, "relationType" to "derived_from"), "key-s01-relate-001")
        repo.execute("setNoteArchived", mapOf("itemId" to a,
            "expectedRevision" to 1L, "archived" to true), "key-s01-archive-001")
        val snapshot = S01LegacyNoteRoomSnapshot(db).capture(100)
        assertEquals(2, snapshot.notes.size)
        assertEquals(1, snapshot.distinctIncidentRelationCount)
        val archived = snapshot.notes.single { it.id == a }
        assertNotNull(archived.archivedAt)
        assertEquals("原键/key-s01-room-001", archived.sources.single().key)
        assertEquals(listOf("数学", "甲"), archived.tags.sortedBy { it.position }.map { it.name })
        assertEquals(b, archived.incoming.single().from)
        assertEquals("derived_from", archived.incoming.single().type)
        assertEquals(a, snapshot.notes.single { it.id == b }.outgoing.single().to)
        val audit = S01LegacyNoteAudit.audit(snapshot)
        assertEquals(2, audit.eligibleCount)
        assertEquals(0, audit.conflictCount)
        assertEquals(0, audit.verifiedCount)
    }

    @Test fun tombstoneRemainsButLegacyDeleteHasAlreadyErasedItsEdgesAndTags() {
        val a = create("甲", "key-s01-delete-001")
        val b = create("乙", "key-s01-delete-002")
        repo.execute("relate", mapOf("itemId" to b, "expectedRevision" to 1L,
            "toItemId" to a, "relationType" to "derived_from"), "key-s01-relate-002")
        repo.execute("delete", mapOf("itemId" to a,
            "expectedRevision" to 1L), "key-s01-delete-003")
        val snapshot = S01LegacyNoteRoomSnapshot(db).capture(101)
        val deleted = snapshot.notes.single { it.id == a }
        assertNotNull(deleted.deletedAt)
        assertTrue(deleted.tags.isEmpty())
        assertTrue(deleted.sources.isEmpty())
        assertEquals(0, snapshot.distinctIncidentRelationCount)
        val audit = S01LegacyNoteAudit.audit(snapshot)
        assertEquals(1, audit.tombstoneCount)
        assertEquals(1, audit.skippedCount)
        assertEquals(0, audit.activatedCount)
        assertEquals(1, audit.eligibleCount)
    }

    @Test fun readOnlyAuditDoesNotChangeOldRowsOrRevisions() {
        val id = create("独立", "key-s01-readonly-001")
        val original = repo.execute("get", mapOf("itemId" to id))
        val adapter = S01LegacyNoteRoomSnapshot(db)
        val first = adapter.audit(100)
        val second = adapter.audit(101)
        assertEquals(first.entries.single().sourceHash, second.entries.single().sourceHash)
        assertEquals(original, repo.execute("get", mapOf("itemId" to id)))
    }
}
