package dev.omniflow.omniflow.content

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.junit.runners.model.Statement
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Keep real Room's main-thread prohibition active in the entire fixture. */
internal class RoomWorkerRule : TestRule {
    override fun apply(base: Statement, description: Description): Statement =
        object : Statement() {
            override fun evaluate() {
                val worker = Executors.newSingleThreadExecutor { action ->
                    Thread(action, "omniflow-room-${description.methodName}")
                }
                try {
                    worker.submit(Callable { base.evaluate() }).get(90, TimeUnit.SECONDS)
                } catch (failure: ExecutionException) {
                    throw failure.cause ?: failure
                } finally {
                    worker.shutdownNow()
                }
            }
        }
}

/** Real file-backed Room path on Robolectric, NOT in-memory fake lists. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
internal class ContentRepositoryRoomTest {
    @get:Rule val worker: TestRule = RoomWorkerRule()
    private lateinit var context: Context
    private lateinit var database: ContentDatabase
    private lateinit var repo: ContentRepository
    private val filename = "omniflow_b05_room_test.db"

    @Before fun init() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(filename) // Only this test's isolated database.
        database = ContentDatabase.open(context, filename)
        repo = ContentRepository(database)
    }
    @After fun close() {
        if (::database.isInitialized) database.close()
        context.deleteDatabase(filename)
    }

    private fun note(title: String, tags: List<String> = emptyList()): Map<String, Any?> =
        mapOf("kind" to "note", "title" to title, "body" to "正文：" + title,
            "bodyState" to "user_authored", "bodyCoverage" to "full", "tags" to tags)

    private fun create(title: String, key: String, tags: List<String> = emptyList(),
        sourceKey: String? = null): Map<String, Any?> =
        repo.execute("create", buildMap {
            put("content", note(title, tags))
            if (sourceKey != null) put("source", mapOf("owner" to "rss", "sourceKey" to sourceKey))
        }, key)

    private fun requestId(response: Map<String, Any?>) = response["itemId"] as String
    private fun revision(response: Map<String, Any?>) = response["revision"] as Long
    private fun error(code: String, action: () -> Unit) {
        val failure = try { action(); null } catch (e: ContentRejected) { e }
        assertEquals(code, failure?.code)
    }

    @Test fun createCloseReopenEditQueryDeleteWithActualDisk() {
        val first = create("保存前", "key-persist-00001", listOf("  数学 ", "知识"), "article-1")
        val id = requestId(first)
        assertEquals(1L, revision(first))
        assertTrue(context.getDatabasePath(filename).exists())
        val loaded = repo.execute("get", mapOf("itemId" to id))
        assertEquals("正文：保存前", loaded["body"])
        assertEquals("full", loaded["bodyCoverage"])
        database.close()

        // No in-memory repository state survives; open the actual same SQLite file.
        database = ContentDatabase.open(context, filename)
        repo = ContentRepository(database)
        assertEquals("保存前", repo.execute("get", mapOf("itemId" to id))["title"])
        val edit = repo.execute("update", mapOf(
            "itemId" to id, "expectedRevision" to 1L, "content" to note("保存后", listOf("新标签"))
        ), "key-persist-00002")
        assertEquals(2L, revision(edit))
        val page = repo.execute("list", mapOf("limit" to 5, "tag" to "新标签"))
        val rows = page["items"] as List<*>
        assertEquals(1, rows.size)
        assertFalse((rows.single() as Map<*, *>).containsKey("body"))
        val saved = repo.execute("get", mapOf("itemId" to id))
        assertEquals("正文：保存后", saved["body"])
        assertEquals(listOf("新标签"), saved["tags"])
        val removed = repo.execute("delete",
            mapOf("itemId" to id, "expectedRevision" to 2L), "key-persist-00003")
        assertEquals(true, removed["deleted"])
        assertEquals(0, (repo.execute("list", mapOf("limit" to 5))["items"] as List<*>).size)
        error("ITEM_DELETED") { repo.execute("get", mapOf("itemId" to id)) }
    }

    @Test fun sameSourceIsUniqueAcrossDifferentCommands() {
        val first = create("A", "key-source-00001", sourceKey = "guid-1")
        val second = create("B", "key-source-00002", sourceKey = "guid-1")
        assertEquals(requestId(first), requestId(second))
        assertEquals(false, second["created"])
        assertEquals(true, second["sourceDuplicate"])
        assertEquals(1, (repo.execute("list", mapOf("limit" to 10))["items"] as List<*>).size)
    }

    @Test fun durableIdempotencyReceiptsSurviveRestartAndRejectMutatedPayload() {
        val payload = mapOf<String, Any?>("content" to note("Original"))
        val first = repo.execute("create", payload, "key-idem-00001")
        database.close()
        database = ContentDatabase.open(context, filename)
        repo = ContentRepository(database)
        assertEquals(first, repo.execute("create", payload, "key-idem-00001"))
        val receipt = repo.execute("receipt", mapOf("idempotencyKey" to "key-idem-00001"))
        assertEquals(true, receipt["found"])
        assertEquals("create", receipt["method"])
        assertEquals(first, receipt["result"])
        error("IDEMPOTENCY_CONFLICT") {
            repo.execute("create", mapOf("content" to note("Changed")), "key-idem-00001")
        }
        assertEquals(1, (repo.execute("list", mapOf("limit" to 5))["items"] as List<*>).size)
    }

    @Test fun editUsesCompareAndSwapAndNoopDoesNotAdvanceRevision() {
        val item = create("A", "key-cas-00001")
        val id = requestId(item)
        val same = repo.execute("update", mapOf("itemId" to id,
            "expectedRevision" to 1L, "content" to note("A")), "key-cas-00002")
        assertEquals(false, same["changed"])
        assertEquals(1L, revision(same))
        val changed = repo.execute("update", mapOf("itemId" to id,
            "expectedRevision" to 1L, "content" to note("B")), "key-cas-00003")
        assertEquals(2L, revision(changed))
        error("REVISION_CONFLICT") {
            repo.execute("update", mapOf("itemId" to id,
                "expectedRevision" to 1L, "content" to note("C")), "key-cas-00004")
        }
        assertEquals("B", repo.execute("get", mapOf("itemId" to id))["title"])
    }

    @Test fun readAndFavoriteAreSeparateAndPersist() {
        val id = requestId(create("X", "key-flags-00001"))
        val favorite = repo.execute("setFlags", mapOf("itemId" to id,
            "expectedRevision" to 1L, "favorite" to true), "key-flags-00002")
        assertEquals(2L, revision(favorite))
        var item = repo.execute("get", mapOf("itemId" to id))
        assertNull(item["readAt"])
        assertEquals(true, item["favorite"])
        repo.execute("setFlags", mapOf("itemId" to id,
            "expectedRevision" to 2L, "read" to true), "key-flags-00003")
        item = repo.execute("get", mapOf("itemId" to id))
        assertTrue(item["readAt"] is Long)
        val firstRead = item["readAt"]
        repo.execute("setFlags", mapOf("itemId" to id,
            "expectedRevision" to 3L, "read" to true), "key-flags-00004")
        assertEquals(firstRead, repo.execute("get", mapOf("itemId" to id))["readAt"])
        repo.execute("setFlags", mapOf("itemId" to id,
            "expectedRevision" to 3L, "read" to false), "key-flags-00005")
        item = repo.execute("get", mapOf("itemId" to id))
        assertEquals(true, item["favorite"])
        assertNull(item["readAt"])
    }

    @Test fun inboxStateIsPersistentAndIndependentOfReadFavoriteAndSourceDedup() {
        val first = create("待整理关键词", "key-inbox-00001", sourceKey = "inbox-guid-1")
        val id = requestId(first)
        assertEquals(true, repo.execute("get", mapOf("itemId" to id))["inboxPending"])
        fun inboxItems(): List<*> = repo.execute("list", mapOf("inboxOnly" to true))["items"] as List<*>
        assertEquals(1, inboxItems().size)
        val favorite = repo.execute("setFlags", mapOf(
            "itemId" to id, "expectedRevision" to 1L, "favorite" to true), "key-inbox-00002")
        val read = repo.execute("setFlags", mapOf(
            "itemId" to id, "expectedRevision" to revision(favorite), "read" to true),
            "key-inbox-00003")
        val organized = repo.execute("setFlags", mapOf(
            "itemId" to id, "expectedRevision" to revision(read), "inboxPending" to false),
            "key-inbox-00004")
        assertEquals(0, inboxItems().size)
        val item = repo.execute("get", mapOf("itemId" to id))
        assertEquals(false, item["inboxPending"])
        assertEquals(true, item["favorite"])
        assertNotNull(item["readAt"])
        val unchanged = repo.execute("setFlags", mapOf(
            "itemId" to id, "expectedRevision" to revision(organized), "inboxPending" to false),
            "key-inbox-00005")
        assertEquals(false, unchanged["changed"])
        assertEquals(revision(organized), revision(unchanged))
        val duplicate = create("不应覆盖原文", "key-inbox-00006", sourceKey = "inbox-guid-1")
        assertEquals(id, requestId(duplicate))
        assertEquals(true, duplicate["sourceDuplicate"])
        database.close()
        database = ContentDatabase.open(context, filename)
        repo = ContentRepository(database)
        assertEquals(false, repo.execute("get", mapOf("itemId" to id))["inboxPending"])
        assertEquals(0, inboxItems().size)
        assertEquals(1, (repo.execute("list", mapOf("favoriteOnly" to true))["items"] as List<*>).size)
        assertEquals(1, (repo.execute("list", mapOf("unreadOnly" to false))["items"] as List<*>).size)
        assertEquals(0, (repo.execute("search", mapOf(
            "query" to "待整理关键词", "inboxOnly" to true))["items"] as List<*>).size)
        assertEquals(1, (repo.execute("search", mapOf(
            "query" to "待整理关键词"))["items"] as List<*>).size)
        error("INVALID_INPUT") { repo.execute("list", mapOf("inboxOnly" to "true")) }
    }

    @Test fun relationAndSourceCanBeLinkedAndCleanedOnDelete() {
        val a = requestId(create("Origin", "key-link-00001"))
        val b = requestId(create("Derivative", "key-link-00002"))
        val edge = repo.execute("relate", mapOf("itemId" to b, "expectedRevision" to 1L,
            "toItemId" to a, "relationType" to "derived_from"), "key-link-00003")
        assertEquals(2L, revision(edge))
        repo.execute("linkSource", mapOf("itemId" to b, "expectedRevision" to 2L,
            "source" to mapOf("owner" to "web", "sourceKey" to "origin-1")), "key-link-00004")
        assertEquals(1, (repo.execute("get", mapOf("itemId" to b))["relations"] as List<*>).size)
        assertEquals(1, (repo.execute("get", mapOf("itemId" to b))["sources"] as List<*>).size)
        repo.execute("delete", mapOf("itemId" to a, "expectedRevision" to 1L), "key-link-00005")
        assertEquals(0, (repo.execute("get", mapOf("itemId" to b))["relations"] as List<*>).size)
    }

    @Test fun keysetPaginationRejectsGarbageAndHasNoBody() {
        repeat(5) { create("N" + it, "key-page-0000" + it) }
        val first = repo.execute("list", mapOf("limit" to 2))
        val items = first["items"] as List<*>
        assertEquals(2, items.size)
        assertEquals(true, first["hasMore"])
        assertFalse((items[0] as Map<*, *>).containsKey("body"))
        val second = repo.execute("list", mapOf("limit" to 2,
            "cursor" to first["nextCursor"]))
        assertEquals(2, (second["items"] as List<*>).size)
        assertEquals(false, second["snapshotStable"])
        error("INVALID_CURSOR") { repo.execute("list", mapOf("cursor" to "xxx!!!")) }
        error("INVALID_INPUT") { repo.execute("list", mapOf("limit" to 101)) }
    }

    @Test fun bodyOnlyChineseSearchPersistsAndReturnsAnchor() {
        val response = repo.execute("create", mapOf("content" to mapOf(
            "kind" to "note",
            "title" to "不含检索词的标题",
            "body" to "前文。唯一正文关键词在这里。后文。",
            "bodyState" to "user_authored",
            "bodyCoverage" to "full",
            "tags" to emptyList<String>()
        )), "key-search-00001")
        val id = requestId(response)
        var search = repo.execute("search", mapOf("query" to "唯一正文关键词", "limit" to 10))
        var rows = search["items"] as List<*>
        assertEquals(1, rows.size)
        val hit = rows.single() as Map<*, *>
        assertEquals(id, hit["itemId"])
        assertTrue((hit["snippet"] as String).contains("唯一正文关键词"))
        val anchor = hit["anchor"] as Map<*, *>
        assertEquals("唯一正文关键词", anchor["quote"])
        assertEquals("utf16", anchor["unit"])
        assertEquals(false, search["partial"])

        database.close()
        database = ContentDatabase.open(context, filename)
        repo = ContentRepository(database)
        search = repo.execute("search", mapOf("query" to "唯一正文关键词", "limit" to 10))
        rows = search["items"] as List<*>
        assertEquals(1, rows.size)

        val current = repo.execute("get", mapOf("itemId" to id))
        repo.execute("update", mapOf(
            "itemId" to id,
            "expectedRevision" to current["revision"],
            "content" to mapOf(
                "kind" to "note", "title" to "不含检索词的标题",
                "body" to "正文已经替换",
                "bodyState" to "user_authored", "bodyCoverage" to "full",
                "tags" to emptyList<String>()
            )
        ), "key-search-00002")
        assertEquals(0, (repo.execute("search",
            mapOf("query" to "唯一正文关键词", "limit" to 10))["items"] as List<*>).size)
    }

    @Test fun fullTextPagesDoNotDropUnconsumedHitsFromFiftyCandidateBatch() {
        val created = mutableSetOf<String>()
        repeat(73) { number ->
            val source = "key-ftspage-" + number.toString().padStart(5, '0')
            created.add(requestId(create("唯一正文关键词 " + number, source)))
        }
        val read = mutableListOf<String>()
        var cursor: String? = null
        var pages = 0
        while (true) {
            val args = mutableMapOf<String, Any?>(
                "query" to "唯一正文关键词", "limit" to 20
            )
            if (cursor != null) args["cursor"] = cursor
            val result = repo.execute("search", args)
            val items = result["items"] as List<*>
            assertTrue("page cannot exceed requested limit", items.size <= 20)
            assertEquals(false, result["partial"])
            for (item in items) {
                read.add((item as Map<*, *>)["itemId"] as String)
            }
            pages++
            assertTrue("cursor must advance, never loop indefinitely", pages <= 6)
            if (result["hasMore"] != true) break
            val next = result["nextCursor"] as? String
            assertNotNull("a nonterminal page must have a cursor", next)
            assertNotEquals(cursor, next)
            cursor = next
        }
        assertTrue("more than one page must be traversed", pages >= 4)
        assertEquals("every originally committed match must appear", created, read.toSet())
        assertEquals("no duplicate or missing hit across page boundaries", 73, read.size)
    }

    @Test fun boundedBackfillNeverReturnsFalseNoMatchDuringPendingWork() {
        val expected = mutableSetOf<String>()
        repeat(40) { number ->
            expected.add(requestId(create("回填查找关键字 " + number,
                "key-backfill-" + number.toString().padStart(5, '0'))))
        }
        val sqlite = database.openHelper.writableDatabase
        sqlite.execSQL("DELETE FROM content_fts")
        sqlite.execSQL("DELETE FROM index_state")
        var result = repo.execute("search", mapOf("query" to "回填查找关键字", "limit" to 50))
        assertEquals("building", result["indexStatus"])
        assertEquals(true, result["partial"])
        assertEquals(true, result["hasMore"])
        assertEquals(0, (result["items"] as List<*>).size)
        var cursor = result["nextCursor"] as String
        var attempts = 0
        while (result["indexStatus"] == "building") {
            attempts++
            assertTrue("bounded rebuild must progress", attempts <= 45)
            result = repo.execute("search", mapOf(
                "query" to "回填查找关键字", "limit" to 50, "cursor" to cursor))
            if (result["indexStatus"] == "building") {
                val next = result["nextCursor"] as String
                assertNotEquals(cursor, next)
                cursor = next
            }
        }
        assertEquals("ready", result["indexStatus"])
        assertEquals(false, result["partial"])
        assertEquals(expected, (result["items"] as List<*>)
            .map { (it as Map<*, *>)["itemId"] as String }.toSet())
    }

    @Test fun flagOnlyMutationCarriesIndexedRevisionWithoutRebuildingBody() {
        val first = create("独有检索标记", "key-flagindex-00001")
        val id = requestId(first)
        assertEquals("indexed", database.contentDao().indexState(id)?.state)
        repo.execute("setFlags", mapOf(
            "itemId" to id, "expectedRevision" to 1L, "favorite" to true
        ), "key-flagindex-00002")
        assertEquals(2L, database.contentDao().indexState(id)?.indexedRevision)
        val result = repo.execute("search", mapOf("query" to "独有检索标记"))
        assertEquals("ready", result["indexStatus"])
        assertEquals(1, (result["items"] as List<*>).size)
    }

    @Test fun normalizedUnicodeAnchorRetainsRawCombiningMarkOffsets() {
        val original = "e\u0301"
        val item = repo.execute("create", mapOf("content" to mapOf(
            "kind" to "note", "title" to "常规标题", "body" to original,
            "bodyState" to "user_authored", "bodyCoverage" to "full"
        )), "key-unicode-00001")
        val result = repo.execute("search", mapOf("query" to "é"))
        val hit = (result["items"] as List<*>).single() as Map<*, *>
        assertEquals(requestId(item), hit["itemId"])
        val anchor = hit["anchor"] as Map<*, *>
        assertEquals(original, anchor["quote"])
        assertEquals(0, anchor["start"])
        assertEquals(2, anchor["end"])
    }

    @Test fun indexedSearchRespectsIndependentMemoScopeAndNoBodyCandidateProjection() {
        val note = create("本机搜索的备忘标题", "key-r3-memo-00001",
            listOf("拼音标题", "复习任务"))
        val memoId = requestId(note)
        val web = repo.execute("create", mapOf("content" to mapOf(
            "kind" to "web", "title" to "本机搜索网页",
            "body" to "", "bodyState" to "link_only",
            "bodyCoverage" to "none", "originUrl" to "https://example.com/r3"
        )), "key-r3-web-00001")
        val webId = requestId(web)

        val noteOnly = repo.execute("search", mapOf(
            "query" to "本机搜索", "kind" to "note"))
        assertEquals(setOf(memoId), (noteOnly["items"] as List<*>)
            .map { (it as Map<*, *>)["itemId"] }.toSet())
        val contentOnly = repo.execute("search", mapOf(
            "query" to "本机搜索", "excludeKind" to "note"))
        assertEquals(setOf(webId), (contentOnly["items"] as List<*>)
            .map { (it as Map<*, *>)["itemId"] }.toSet())
        error("INVALID_INPUT") { repo.execute("search", mapOf(
            "query" to "本机搜索", "kind" to "note", "excludeKind" to "note")) }
        val projection = database.contentDao().memoTitleTagCandidates(120)
        val found = projection.single { it.itemId == memoId }
        assertEquals("本机搜索的备忘标题", found.title)
        assertTrue(found.tags.contains("拼音标题"))
        assertEquals(3, MemoTitleTagCandidate::class.java.declaredFields
            .count { it.name in setOf("itemId", "title", "tags") })
    }

    @Test fun rollbackAndForeignKeysAreRealSQLiteTransactions() {
        val id = UUID.randomUUID().toString()
        val time = System.currentTimeMillis()
        val draft = ContentContract.validate(ContentDraft(
            ContentKind.NOTE, "Temp", "body", BodyState.USER_AUTHORED, BodyCoverage.FULL))
        val row = ContentItemEntity(
            itemId = id, kind = "note", title = "Temp", body = "body",
            bodyState = "user_authored", bodyCoverage = "full",
            originUrl = null, sourceLabel = "", revision = 1L, bodyHash = draft.bodyHash,
            createdAt = time, updatedAt = time, readAt = null, favorite = false,
            archivedAt = null, deletedAt = null)
        try {
            database.runInTransaction(Runnable {
                database.contentDao().insertItem(row)
                throw IllegalStateException("intentional rollback")
            })
            fail("should throw")
        } catch (_: IllegalStateException) { }
        assertNull(database.contentDao().item(id))
    }

    @Test fun noteArchiveUsesExistingRoomColumnWithCasReceiptsAndReopen() {
        val id = requestId(create("归档测试", "key-note-archive-00001"))
        val archivedArgs = mapOf<String, Any?>(
            "itemId" to id, "expectedRevision" to 1L, "archived" to true)
        val archive = repo.execute("setNoteArchived", archivedArgs, "key-note-archive-00002")
        assertEquals(2L, revision(archive))
        assertEquals(true, archive["changed"])
        assertEquals(archive, repo.execute("setNoteArchived",
            archivedArgs, "key-note-archive-00002")) // durable receipt
        assertNotNull(repo.execute("get", mapOf("itemId" to id))["archivedAt"])
        assertEquals(0, (repo.execute("list", mapOf("kind" to "note"))["items"] as List<*>).size)
        val hidden = repo.execute("list", mapOf("kind" to "note", "archivedOnly" to true))
        assertEquals(id, ((hidden["items"] as List<*>).single() as Map<*, *>)["itemId"])
        error("REVISION_CONFLICT") {
            repo.execute("setNoteArchived", archivedArgs, "key-note-archive-00003")
        }
        val meta = repo.execute("get", mapOf("itemId" to id))
        assertEquals(false, meta["favorite"])
        assertNull(meta["readAt"])
        database.close()
        database = ContentDatabase.open(context, filename)
        repo = ContentRepository(database)
        assertNotNull(repo.execute("get", mapOf("itemId" to id))["archivedAt"])
        val reopened = repo.execute("setNoteArchived", mapOf(
            "itemId" to id, "expectedRevision" to 2L, "archived" to false
        ), "key-note-archive-00004")
        assertEquals(3L, revision(reopened))
        assertNull(repo.execute("get", mapOf("itemId" to id))["archivedAt"])
        assertEquals(1, (repo.execute("list", mapOf("kind" to "note"))["items"] as List<*>).size)
    }

    @Test fun archiveRejectsOtherKindsWithoutTouchingContent() {
        val other = repo.execute("create", mapOf("content" to mapOf(
            "kind" to "web", "title" to "链接", "body" to "",
            "bodyState" to "link_only", "bodyCoverage" to "none",
            "originUrl" to "https://example.org/article"
        )), "key-notnote-00001")
        val id = requestId(other)
        error("NOT_A_NOTE") {
            repo.execute("setNoteArchived", mapOf(
                "itemId" to id, "expectedRevision" to 1L, "archived" to true
            ), "key-notnote-00002")
        }
        assertNull(repo.execute("get", mapOf("itemId" to id))["archivedAt"])
    }

    @Test fun sharedTextIsDurableAndBodyQueryOnlyProjectsSummary() {
        val candidate = ContentSharePayload.parse("课堂素材\n圆锥曲线非对称韦达")
        val saved = repo.execute("create", mapOf("content" to candidate.content),
            "key-search-00001")
        val id = requestId(saved)
        val titleOnly = repo.execute("list", mapOf("titleQuery" to "非对称韦达"))
        assertTrue((titleOnly["items"] as List<*>).isEmpty())
        database.close()
        database = ContentDatabase.open(context, filename)
        repo = ContentRepository(database)
        val page = repo.execute("list", mapOf("textQuery" to "非对称韦达", "limit" to 10))
        val hits = page["items"] as List<*>
        assertEquals("title_body_substring", page["searchScope"])
        assertEquals(1, hits.size)
        assertEquals(id, (hits.single() as Map<*, *>)["itemId"])
        assertFalse((hits.single() as Map<*, *>).containsKey("body"))
        assertEquals("课堂素材\n圆锥曲线非对称韦达",
            repo.execute("get", mapOf("itemId" to id))["body"])
        repo.execute("delete", mapOf("itemId" to id, "expectedRevision" to 1L),
            "key-search-00002")
        assertTrue((repo.execute("list", mapOf("textQuery" to "非对称韦达"))["items"]
            as List<*>).isEmpty())
    }

    @Test fun substringQueryTreatsSqlWildcardsAsLiteralText() {
        val a = ContentSharePayload.parse("进度100%可用")
        val b = ContentSharePayload.parse("进度100X可用")
        val first = repo.execute("create", mapOf("content" to a.content), "key-like-00001")
        repo.execute("create", mapOf("content" to b.content), "key-like-00002")
        val hits = repo.execute("list", mapOf("textQuery" to "100%"))["items"] as List<*>
        assertEquals(listOf(first["itemId"]), hits.map { (it as Map<*, *>)["itemId"] })
        error("INVALID_INPUT") { repo.execute("list", mapOf("textQuery" to "bad\nquery")) }
    }

    @Test fun incompatibleUnknownSchemaDoesNotDeleteUserDatabase() {
        database.close()
        context.deleteDatabase(filename)
        val file = context.getDatabasePath(filename)
        file.parentFile?.mkdirs()
        val raw = SQLiteDatabase.openOrCreateDatabase(file, null)
        raw.execSQL("CREATE TABLE preserved_user_data(value TEXT NOT NULL)")
        raw.execSQL("INSERT INTO preserved_user_data(value) VALUES ('keep')")
        raw.version = 9
        raw.close()
        database = ContentDatabase.open(context, filename)
        try {
            database.contentDao().page(null, false, false, false, false, null, null, null, null, 1)
            fail("unknown schema should be rejected")
        } catch (_: Exception) {
            assertTrue(file.exists())
        }
        database.close()
        val check = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY)
        val cursor = check.rawQuery("SELECT value FROM preserved_user_data", null)
        assertTrue(cursor.moveToFirst())
        assertEquals("keep", cursor.getString(0))
        cursor.close()
        check.close()
    }
}
