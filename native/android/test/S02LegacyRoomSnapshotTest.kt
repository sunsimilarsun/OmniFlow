package dev.omniflow.omniflow.content

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.rules.TestRule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Base64

/**
 * B1 test SOURCES only; B10 build owner must register this file with the
 * Android Host test mapping before the consolidated Robolectric/JUnit run.
 *
 * Uses the real B05 Room v3 file-backed DB, not a simulated list/get snapshot.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
internal class S02LegacyRoomSnapshotTest {
    @get:Rule val worker: TestRule = RoomWorkerRule()
    private lateinit var context: Context
    private lateinit var db: ContentDatabase
    private lateinit var repo: ContentRepository
    private val testDb = "s02_transaction_snapshot_test.db"

    @Before fun setup() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(testDb) // The isolated test DB only.
        db = ContentDatabase.open(context, testDb)
        repo = ContentRepository(db)
    }

    @After fun tearDown() {
        if (::db.isInitialized) db.close()
        context.deleteDatabase(testDb)
    }

    private fun create(
        kind: String, title: String, body: String, state: String, coverage: String,
        command: String, tags: List<String> = emptyList(),
        owner: String? = null, sourceKey: String? = null,
        sourceRevision: String? = null, originUrl: String? = null,
        relations: List<Map<String, Any?>> = emptyList()
    ): String = repo.execute("create", buildMap {
        put("content", buildMap<String, Any?> {
            put("kind", kind)
            put("title", title)
            put("body", body)
            put("bodyState", state)
            put("bodyCoverage", coverage)
            put("tags", tags)
            if (originUrl != null) put("originUrl", originUrl)
        })
        if (owner != null && sourceKey != null)
            put("source", buildMap<String, Any?> {
                put("owner", owner)
                put("sourceKey", sourceKey)
                if (sourceRevision != null) put("sourceRevision", sourceRevision)
            })
        if (relations.isNotEmpty()) put("relations", relations)
    }, command)["itemId"] as String

    private fun article(body: String = "甲😀乙\n下一行", key: String = "s02-browser-1"): String =
        create("web", "原始网页", body, "extracted", "full", "cmd-s02-web-001",
            tags = listOf("数学", "ＡＩ"), owner = "browser", sourceKey = key,
            originUrl = "https://example.org/read?a=1")

    private fun b10Excerpt(articleId: String): String {
        val source = repo.execute("get", mapOf("itemId" to articleId))
        val body = source["body"] as String
        val hash = source["bodyHash"] as String
        val b10 = JSONObject()
            .put("unit", "utf16").put("itemId", articleId).put("bodyHash", hash)
            .put("start", 1).put("end", 3).put("quote", "😀")
            .put("before", "甲").put("after", body.substring(3))
        val key = "b10:excerpt:v1:" + Base64.getUrlEncoder().withoutPadding()
            .encodeToString(b10.toString().toByteArray(Charsets.UTF_8))
        return create("note", "摘录：原始网页", "【原文】\n😀\n\n【批注】\n重要",
            "user_authored", "full", "cmd-s02-excerpt-001", tags = listOf("b10_excerpt"),
            owner = "b10_excerpt", sourceKey = key, sourceRevision = hash,
            relations = listOf(mapOf(
                "toItemId" to articleId, "relationType" to "excerpt_of"
            )))
    }

    private fun value(c: S02LegacyRoomSnapshot.Capture, id: String): S02CompleteRecord =
        c.pages.flatMap { it.records }.single { it.content.itemId == id }

    private fun reject(code: String, block: () -> Unit) {
        try { block(); fail("Expected " + code) }
        catch (failure: S02LegacyRoomSnapshot.Refused) {
            assertEquals(code, failure.code)
        }
    }

    @Test fun oneTransactionCapturesWebRssAiAndB10WithExactTagsAndBidirectionalGraph() {
        val web = article()
        val rss = create("rss", "订阅摘要", "只有RSS摘要", "extracted", "excerpt",
            "cmd-s02-rss-001", owner = "rss", sourceKey = "rss-article-1")
        val ai = create("ai_summary", "AI整理", "人工选中内容的总结",
            "generated", "full", "cmd-s02-ai-001",
            owner = "ai", sourceKey = "summary-article-1")
        val excerpt = b10Excerpt(web)
        val before = repo.execute("get", mapOf("itemId" to web))
        val capture = S02LegacyRoomSnapshot(db).capture(capturedAt = 100L, pageSize = 2)
        assertEquals(4, capture.evidence.expectedEligibleCount)
        assertEquals(4, capture.audit.sourceCount)
        assertEquals(2, capture.pages.size)
        assertTrue(capture.pages.last().isLast)
        assertFalse(capture.audit.partial)
        assertEquals(1, capture.audit.excerptStatusCounts["valid"])
        assertEquals(1, capture.audit.coverageCounts["excerpt"])
        assertEquals(3, capture.audit.coverageCounts["full"])
        assertEquals("rss", value(capture, rss).content.kind.name.lowercase())
        assertEquals("ai_summary", value(capture, ai).content.kind.name.lowercase())

        val original = value(capture, web)
        assertEquals(listOf("数学", "ＡＩ"), original.tagBindings.map { it.displayName })
        assertEquals(listOf(0, 1), original.tagBindings.map { it.position })
        assertEquals("ai", original.tagBindings.last().normalizedName)
        assertEquals("browser", original.content.sources.single().owner)
        assertEquals("s02-browser-1", original.content.sources.single().sourceKey)
        assertEquals(excerpt, original.incomingRelations.single().fromItemId)
        val highlighted = value(capture, excerpt)
        assertEquals("😀", highlighted.content.anchor!!.quote)
        assertEquals(web, highlighted.content.relations.single().toItemId)
        assertEquals("excerpt_of", highlighted.content.relations.single().relationType)
        assertEquals("b10_excerpt", highlighted.content.sources.single().owner)

        for (record in capture.pages.flatMap { it.records }) {
            val raw = S02CompleteRecordCodec.encode(record)
            assertEquals(record, S02CompleteRecordCodec.decodeComplete(raw))
        }
        assertEquals(before, repo.execute("get", mapOf("itemId" to web)))
        assertEquals(4, capture.fileCandidateCount)
        assertEquals(0, capture.undecidableDeletedNoteCount)
    }

    @Test fun stableWatermarkTracksSameRevisionIncomingEdgesAndB05Updates() {
        val web = article()
        val adapter = S02LegacyRoomSnapshot(db)
        val first = adapter.capture(capturedAt = 300L)
        val second = adapter.capture(capturedAt = 301L)
        assertEquals(first.evidence.sourceWatermark, second.evidence.sourceWatermark)
        val note = create("note", "其他笔记", "正文", "user_authored", "full",
            "cmd-s02-note-001")
        val priorRevision = repo.execute("get", mapOf("itemId" to web))["revision"] as Long
        repo.execute("relate", mapOf(
            "itemId" to note, "expectedRevision" to 1L,
            "toItemId" to web, "relationType" to "references"
        ), "cmd-s02-relate-001")
        val third = adapter.capture(capturedAt = 302L)
        assertNotEquals(first.evidence.sourceWatermark, third.evidence.sourceWatermark)
        assertEquals(priorRevision, repo.execute(
            "get", mapOf("itemId" to web))["revision"])
        assertEquals(note, value(third, web).incomingRelations.single().fromItemId)
        assertEquals("references", value(third, web).incomingRelations.single().relationType)
        assertFalse(third.audit.partial)
        val fourth = adapter.capture(capturedAt = 303L)
        assertEquals(third.evidence.sourceWatermark, fourth.evidence.sourceWatermark)
    }

    @Test fun sourceEditsStaleB10AnchorWithoutGuessingNewSelection() {
        val web = article()
        val excerpt = b10Excerpt(web)
        val old = repo.execute("get", mapOf("itemId" to web))
        val baseline = S02LegacyRoomSnapshot(db).capture(400L)
        assertEquals(1, baseline.audit.excerptStatusCounts["valid"])
        repo.execute("update", mapOf(
            "itemId" to web, "expectedRevision" to old["revision"],
            "content" to mapOf(
                "kind" to "web", "title" to "原始网页", "body" to "前置甲😀乙\n下一行",
                "bodyState" to "extracted", "bodyCoverage" to "full",
                "originUrl" to "https://example.org/read?a=1",
                "tags" to listOf("数学", "ＡＩ")
            )
        ), "cmd-s02-update-001")
        val later = S02LegacyRoomSnapshot(db).capture(401L)
        assertNotEquals(baseline.evidence.sourceWatermark, later.evidence.sourceWatermark)
        assertEquals(1, later.audit.excerptStatusCounts["stale"])
        assertEquals(1, value(later, excerpt).content.anchor!!.startUtf16)
        assertFalse(later.audit.partial) // stale citation is correctly represented
    }

    @Test fun originalDeletionProducesOrphanAndKeepsTombstoneBody() {
        val web = article()
        val excerpt = b10Excerpt(web)
        repo.execute("delete", mapOf(
            "itemId" to web, "expectedRevision" to 1L
        ), "cmd-s02-delete-web")
        val snap = S02LegacyRoomSnapshot(db).capture(500L)
        val deleted = value(snap, web)
        assertNotNull(deleted.content.deletedAt)
        assertTrue(deleted.content.sources.isEmpty())
        assertTrue(deleted.incomingRelations.isEmpty())
        assertEquals("甲😀乙\n下一行", deleted.content.body)
        assertEquals(1, snap.audit.tombstoneCount)
        assertEquals(1, snap.audit.excerptStatusCounts["orphan"])
        assertFalse(snap.audit.partial)
        assertEquals("b10_excerpt", value(snap, excerpt).content.sources.single().owner)
    }

    @Test fun alreadyDeletedExcerptCannotBeInventedFromOldNoteTombstone() {
        val web = article()
        val excerpt = b10Excerpt(web)
        repo.execute("delete", mapOf(
            "itemId" to excerpt, "expectedRevision" to 1L
        ), "cmd-s02-delete-excerpt")
        val snap = S02LegacyRoomSnapshot(db).capture(600L)
        assertEquals(1, snap.evidence.expectedEligibleCount)
        assertTrue(snap.audit.partial)
        assertTrue(snap.audit.reasons.contains("DELETED_NOTE_SUBTYPE_UNRECOVERABLE"))
        assertEquals(1, snap.undecidableDeletedNoteCount)
        assertEquals(0, snap.audit.excerptStatusCounts["valid"] ?: 0)
        assertFalse(snap.readyForS00Integration)
    }

    @Test fun sensitiveOriginRefusesSnapshotWithoutRemovingLegacySource() {
        val web = create("web", "带凭据链接", "正文", "extracted", "full",
            "cmd-s02-secret-001", owner = "browser", sourceKey = "entry-secret-1",
            originUrl = "https://example.org/path?%74oken=secret")
        reject("S02_SENSITIVE_URL") { S02LegacyRoomSnapshot(db).capture(700L) }
        assertEquals(web, repo.execute("get", mapOf("itemId" to web))["itemId"])
    }

    @Test fun emptyAndInvalidCaptureArgsFailWithoutDataChange() {
        val adapter = S02LegacyRoomSnapshot(db)
        val empty = adapter.capture(800L)
        assertEquals(0, empty.audit.sourceCount)
        assertFalse(empty.audit.partial)
        assertEquals(1, empty.pages.size)
        assertTrue(empty.pages.single().records.isEmpty())
        reject("INVALID_CAPTURE_ARGUMENTS") { adapter.capture(-1L) }
        reject("INVALID_CAPTURE_ARGUMENTS") { adapter.capture(800L, 0) }
        reject("INVALID_CAPTURE_ARGUMENTS") { adapter.capture(800L, 101) }
        assertEquals(0L, empty.originalB05ItemCount)
    }

    @Test fun corruptedLegacyBodyHashOrKindIsRejectedWithoutRepairingTheDatabase() {
        val item = article()
        val old = repo.execute("get", mapOf("itemId" to item))
        val sql = db.openHelper.writableDatabase
        sql.execSQL("UPDATE content_item SET body_hash=? WHERE item_id=?",
            arrayOf("0".repeat(64), item))
        reject("SOURCE_BODY_HASH_MISMATCH") {
            S02LegacyRoomSnapshot(db).capture(900L)
        }
        sql.execSQL("UPDATE content_item SET body_hash=? WHERE item_id=?",
            arrayOf(old["bodyHash"] as String, item))
        sql.execSQL("UPDATE content_item SET kind=? WHERE item_id=?",
            arrayOf("article", item))
        reject("UNKNOWN_SOURCE_KIND") {
            S02LegacyRoomSnapshot(db).capture(901L)
        }
        // The adapter did not rewrite or discard either corrupt legacy field.
        sql.query("SELECT kind FROM content_item WHERE item_id=?", arrayOf(item)).use {
            assertTrue(it.moveToFirst())
            assertEquals("article", it.getString(0))
        }
    }

    @Test fun sameContentDifferentSourceRevisionProducesNewWatermark() {
        val articleId = article()
        val adapter = S02LegacyRoomSnapshot(db)
        val earlier = adapter.capture(1000L)
        val sql = db.openHelper.writableDatabase
        sql.execSQL(
            "UPDATE source_link SET source_revision=? WHERE item_id=? AND owner='browser'",
            arrayOf("etag-new", articleId))
        val later = adapter.capture(1001L)
        assertNotEquals(earlier.evidence.sourceWatermark, later.evidence.sourceWatermark)
        assertEquals(earlier.pages.single().records.single().content.bodyHash,
            later.pages.single().records.single().content.bodyHash)
        assertEquals(earlier.pages.single().records.single().content.revision,
            later.pages.single().records.single().content.revision)
    }
}
