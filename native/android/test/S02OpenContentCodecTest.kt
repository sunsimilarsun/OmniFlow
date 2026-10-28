package dev.omniflow.omniflow.content

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Base64

/**
 * Source-only until B10 registers this new test file in the Android Host
 * source synchronizer; Flutter/Gradle/JUnit/device acceptance is deferred.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class S02OpenContentCodecTest {
    private val webId = "550e8400-e29b-41d4-a716-446655440000"
    private val excerptId = "550e8400-e29b-41d4-a716-446655440001"
    private val otherId = "550e8400-e29b-41d4-a716-446655440002"

    private fun <T> expect(code: String, block: () -> T) {
        try { block(); fail("Expected S02Rejected " + code) }
        catch (e: S02Rejected) { assertEquals(code, e.code) }
    }

    private fun draft(kind: ContentKind = ContentKind.WEB,
                      body: String = "甲😀乙中文\n下一行",
                      state: BodyState = BodyState.EXTRACTED,
                      coverage: BodyCoverage = BodyCoverage.FULL,
                      url: String? = "https://example.org/article?a=1"): ContentDraft =
        ContentDraft(kind, "原始标题", body, state, coverage, url, "示例网站",
            listOf("中文", "收藏"))

    private fun web(body: String = "甲😀乙中文\n下一行"): ContentRecord =
        ContentContract.create(webId, draft(body = body), 123).copy(
            favorite = true, readAt = 200, inboxPending = true
        )

    private fun article(
        record: ContentRecord = web(),
        sources: List<S02SourceLink> = listOf(
            S02SourceLink("browser", "browser:feed:one", "revision-A", 123, null)
        ),
        relations: List<S02Relation> = emptyList(),
        attachments: List<S02Attachment> = emptyList()
    ) = S02OpenContentCodec.fromB05(record, sources, relations, attachments)

    private fun b10Source(
        source: ContentRecord, start: Int = 1, end: Int = 3
    ): S02SourceLink {
        val body = source.content.body
        val anchor = JSONObject().put("unit", "utf16")
            .put("itemId", source.itemId).put("bodyHash", source.content.bodyHash)
            .put("start", start).put("end", end)
            .put("quote", body.substring(start, end))
            .put("before", body.substring(0, start))
            .put("after", body.substring(end))
        val token = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(anchor.toString().toByteArray(Charsets.UTF_8))
        return S02SourceLink("b10_excerpt", "b10:excerpt:v1:" + token,
            source.content.bodyHash, 170, null)
    }

    private fun excerpt(source: ContentRecord = web()): S02OpenRecord {
        val note = ContentContract.create(excerptId, ContentDraft(
            ContentKind.NOTE, "摘录：原始标题", "【原文】\n😀\n\n【批注】\n个人判断",
            BodyState.USER_AUTHORED, BodyCoverage.FULL, tags = listOf("b10_excerpt")
        ), 170)
        return S02OpenContentCodec.fromB05(note, listOf(b10Source(source)),
            listOf(S02Relation(source.itemId, "excerpt_of")))
    }

    @Test fun fullRssLinkAndGeneratedArticleRemainDistinct() {
        val full = article()
        assertEquals(S02DocumentType.ARTICLE, full.documentType)
        assertEquals(BodyCoverage.FULL, S02OpenContentCodec.decode(
            S02OpenContentCodec.encode(full)).bodyCoverage)
        assertEquals(full, S02OpenContentCodec.decode(S02OpenContentCodec.encode(full)))
        val rss = ContentContract.create(otherId, draft(kind = ContentKind.RSS,
            body = "RSS 摘要", coverage = BodyCoverage.EXCERPT), 20)
        val rssRecord = article(rss)
        assertEquals(BodyCoverage.EXCERPT, S02OpenContentCodec.decode(
            S02OpenContentCodec.encode(rssRecord)).bodyCoverage)
        val link = ContentContract.create(otherId, draft(body = "",
            state = BodyState.LINK_ONLY, coverage = BodyCoverage.NONE), 20)
        val linkRecord = article(link)
        assertEquals(BodyCoverage.NONE, S02OpenContentCodec.decode(
            S02OpenContentCodec.encode(linkRecord)).bodyCoverage)
        assertEquals("", S02OpenContentCodec.projection(linkRecord)!!.bodyForFts)
        val generated = ContentContract.create(otherId, draft(
            kind = ContentKind.AI_SUMMARY, body = "AI 生成的摘要",
            state = BodyState.GENERATED, url = null), 20)
        assertEquals(ContentKind.AI_SUMMARY, article(generated).kind)
    }

    @Test fun b10IdentityUtf16RoundTripAndStrictSourceCheck() {
        val source = web()
        val saved = excerpt(source)
        val roundtrip = S02OpenContentCodec.decode(S02OpenContentCodec.encode(saved))
        assertEquals(saved, roundtrip)
        assertEquals(ContentKind.NOTE, roundtrip.kind)
        assertEquals("😀", roundtrip.anchor!!.quote)
        assertEquals("甲", roundtrip.anchor!!.before)
        assertEquals(ContentContract.sha256("😀"), roundtrip.anchor!!.quoteHash)
        assertEquals(S02AnchorStatus.VALID, roundtrip.anchor!!.status(source))
        assertEquals(1, roundtrip.relations.size)
        assertEquals("excerpt_of", roundtrip.relations.single().relationType)
        assertEquals("b10_excerpt", roundtrip.sources.single().owner)
        assertTrue(roundtrip.proposedPath().startsWith("Excerpts/"))
    }

    @Test fun changesAndRevocationNeverRelocateOrphan() {
        val source = web()
        val anchor = excerpt(source).anchor!!
        assertEquals(S02AnchorStatus.ORPHAN, anchor.status(null))
        assertEquals(S02AnchorStatus.PERMISSION_LOST, anchor.status(source, true))
        assertEquals(S02AnchorStatus.ORPHAN, anchor.status(source.copy(deletedAt = 300)))
        val changed = ContentContract.edit(source, 1,
            draft(body = "甲😀乙中文\n下一行（修改）"), 250)
        assertEquals(S02AnchorStatus.STALE, anchor.status(changed))
        val withRevision = anchor.copy(sourceItemRevision = 1)
        assertEquals(S02AnchorStatus.STALE,
            withRevision.status(source.copy(revision = 2)))
        // Same quoted text at a new offset is still stale; never fuzzy-relocate.
        val relocated = ContentContract.edit(source, 1,
            draft(body = "前置甲😀乙中文\n下一行"), 250)
        assertEquals(S02AnchorStatus.STALE, anchor.status(relocated))
    }

    @Test fun excerptSourceRevisionAndSplitSurrogatesAreRejected() {
        val source = web()
        val saved = excerpt(source)
        expect("S02_B10_REVISION") {
            S02OpenContentCodec.fromB05(ContentContract.create(excerptId,
                ContentDraft(ContentKind.NOTE, "摘录", "正文",
                    BodyState.USER_AUTHORED, BodyCoverage.FULL), 30),
                listOf(b10Source(source).copy(sourceRevision = "wrong")),
                listOf(S02Relation(webId, "excerpt_of")))
        }
        expect("S02_ANCHOR_UNICODE") {
            S02OpenContentCodec.encode(saved.copy(anchor =
                saved.anchor!!.copy(quote = "\uD83D", endUtf16 = 2)))
        }
        expect("S02_AI_SCOPE_NOT_CONFIRMED") {
            S02OpenContentCodec.selectedForAi(article(), 1, 3, false)
        }
        expect("S02_AI_INVALID_SELECTION") {
            S02OpenContentCodec.selectedForAi(article(), 1, 2, true)
        }
        assertEquals("😀", S02OpenContentCodec.selectedForAi(article(), 1, 3, true))
    }

    @Test fun sensitiveUrlsAndSourceTuplesAreFailClosed() {
        val signed = ContentContract.create(webId,
            draft(url = "https://example.org/saved?token=abc"), 100)
        expect("S02_SENSITIVE_URL") { article(signed) }
        expect("S02_SENSITIVE_SOURCE_KEY") {
            article(sources = listOf(
                S02SourceLink("browser", "https://example.org/?api_key=secret", null, 1, null)))
        }
        val srcA = S02SourceLink("rss", "same-url-other-source", null, 10, null)
        val srcB = S02SourceLink("browser", "same-url-other-source", null, 10, null)
        val saved = article(sources = listOf(srcA, srcB))
        assertEquals(2, S02OpenContentCodec.decode(
            S02OpenContentCodec.encode(saved)).sources.size)
        expect("S02_DUPLICATE_SOURCE") {
            article(sources = listOf(srcA, srcA))
        }
    }

    @Test fun rejectsTamperedHashUnknownSchemaKindAndAttachmentTraversal() {
        val v = article(attachments = listOf(
            S02Attachment("Attachments/a/one.txt", ContentContract.sha256("file"), 4, "text/plain"),
            S02Attachment("Attachments/a/two.txt", ContentContract.sha256("other"), 5, "text/plain")
        ))
        assertEquals(2, S02OpenContentCodec.decode(
            S02OpenContentCodec.encode(v)).attachments.size)
        expect("S02_INVALID_ATTACHMENT") {
            S02OpenContentCodec.encode(v.copy(attachments = listOf(
                S02Attachment("Attachments/../secrets.txt", ContentContract.sha256("a"), 1, "text/plain"))))
        }
        expect("S02_BODY_HASH_MISMATCH") {
            S02OpenContentCodec.encode(v.copy(bodyHash = ContentContract.sha256("tamper")))
        }
        expect("S02_UNKNOWN_OR_MISSING_FIELDS") {
            S02OpenContentCodec.decode(JSONObject(S02OpenContentCodec.encode(v))
                .put("addedFutureField", "lost if ignored").toString())
        }
        expect("S02_UNSUPPORTED_SCHEMA") {
            S02OpenContentCodec.decode(JSONObject(S02OpenContentCodec.encode(v))
                .put("schemaVersion", 42).toString())
        }
        expect("S02_ENUM") {
            S02OpenContentCodec.decode(JSONObject(S02OpenContentCodec.encode(v))
                .put("kind", "article").toString())
        }
    }

    @Test fun auditRequiresFrozenCompletePaginationAndSourceClosure() {
        val item = article()
        val evidence = S02SnapshotEvidence("frozen-1", "watermark-1", 1, true)
        val page = S02SnapshotPage("frozen-1", "watermark-1", 0, true, listOf(item))
        val report = S02SnapshotAudit.inspect(evidence, listOf(page))
        assertFalse(report.partial)
        assertEquals(1, report.proposedFiles.size)
        assertEquals(1, report.coverageCounts["full"])
        assertEquals(ContentContract.sha256(S02OpenContentCodec.encode(item)),
            report.proposedFiles.single().fullSha256)
        assertTrue(S02SnapshotAudit.inspect(evidence.copy(transactionallyFrozen = false),
            listOf(page)).partial)
        assertTrue(S02SnapshotAudit.inspect(evidence, listOf(page.copy(isLast = false))).partial)
        assertTrue(S02SnapshotAudit.inspect(evidence.copy(expectedEligibleCount = 2),
            listOf(page)).partial)
        assertTrue(S02SnapshotAudit.inspect(evidence.copy(expectedEligibleCount = 2),
            listOf(page.copy(records = listOf(item, item)))).reasons.contains("DUPLICATE_ITEM_ID"))
    }

    @Test fun auditDetectsMissingLinksAnchorLossAndCyclesWithoutDeletingEdges() {
        val a = article(relations = listOf(S02Relation(otherId, "references")))
        val b = article(ContentContract.create(otherId,
            draft(kind = ContentKind.RSS, body = "一个 RSS 摘要",
                coverage = BodyCoverage.EXCERPT), 20),
            sources = listOf(S02SourceLink("rss", "rss:feed:two", "revision-B", 20, null)),
            relations = listOf(S02Relation(webId, "references")))
        val evidence = S02SnapshotEvidence("tx-2", "mark-2", 2, true)
        val page = S02SnapshotPage("tx-2", "mark-2", 0, true, listOf(a, b))
        val audit = S02SnapshotAudit.inspect(evidence, listOf(page))
        assertFalse("Valid cycle fixture must preserve distinct source identities: ${audit.reasons}",
            audit.partial)
        assertTrue(audit.relationCycleCount > 0)
        assertEquals(2, audit.relationCount)
        val unresolved = S02SnapshotAudit.inspect(evidence.copy(expectedEligibleCount = 1),
            listOf(page.copy(records = listOf(a))))
        assertTrue(unresolved.reasons.contains("RELATION_ENDPOINT_UNRESOLVED"))
        val excerpt = excerpt()
        val noLookup = S02SnapshotAudit.inspect(
            S02SnapshotEvidence("tx-3", "mark-3", 1, true),
            listOf(S02SnapshotPage("tx-3", "mark-3", 0, true, listOf(excerpt))))
        assertTrue(noLookup.partial)
        assertEquals(1, noLookup.excerptStatusCounts["unverified"])
        val knownMissing = S02SnapshotAudit.inspect(
            S02SnapshotEvidence("tx-4", "mark-4", 1, true),
            listOf(S02SnapshotPage("tx-4", "mark-4", 0, true, listOf(excerpt))),
            knownExternalIds = setOf(webId), sourceRecords = mapOf(webId to null))
        assertEquals(1, knownMissing.excerptStatusCounts["orphan"])
    }
}
