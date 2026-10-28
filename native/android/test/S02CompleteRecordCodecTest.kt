package dev.omniflow.omniflow.content

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Batch B1 test SOURCE. Android Host test registration belongs to B10. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class S02CompleteRecordCodecTest {
    private val id = "550e8400-e29b-41d4-a716-446655440000"
    private val id2 = "550e8400-e29b-41d4-a716-446655440001"
    private val foreign = "550e8400-e29b-41d4-a716-446655440002"
    private val tag1 = "550e8400-e29b-41d4-a716-446655440010"
    private val tag2 = "550e8400-e29b-41d4-a716-446655440011"

    private fun expect(code: String, action: () -> Any?) {
        try { action(); fail("Expected " + code) }
        catch (e: S02Rejected) { assertEquals(code, e.code) }
    }

    private fun item(uuid: String = id): ContentRecord =
        ContentContract.create(uuid, ContentDraft(
            ContentKind.WEB, "阅读样例", "甲😀乙\n第二行",
            BodyState.EXTRACTED, BodyCoverage.FULL,
            "https://example.org/article?view=plain", "站点",
            listOf("新闻", "ＡＩ")
        ), 10).copy(
            revision = 7, updatedAt = 14, readAt = 20,
            favorite = true, inboxPending = true
        )

    private fun links() = listOf(
        S02SourceLink("rss", "feed:item:1", "etag-11", 10, "https://example.org/article"),
        S02SourceLink("browser", "https://example.org/article#saved", "dom-12", 11, null)
    )

    private fun tags() = listOf(
        S02TagBinding(tag1, "新闻", "新闻", 0),
        S02TagBinding(tag2, "ＡＩ", "ai", 1)
    )

    private fun content(
        record: ContentRecord = item(),
        links: List<S02SourceLink> = links(),
        relations: List<S02Relation> = emptyList()
    ): S02OpenRecord = S02OpenContentCodec.fromB05(record, links, relations,
        listOf(S02Attachment("Attachments/screenshot/one.png",
            ContentContract.sha256("byte content"), 12, "image/png")))

    private fun complete(
        record: S02OpenRecord = content(),
        incoming: List<S02IncomingRelation> =
            listOf(S02IncomingRelation(foreign, "references"))
    ) = S02CompleteRecordCodec.seal(record, tags(), incoming)

    private fun evidence(size: Int = 1) =
        S02SnapshotEvidence("same-room-tx", "stable-full-source-watermark", size, true)

    private fun audited(value: S02CompleteRecord): S02AuditReport =
        S02CompleteSnapshotAudit.inspect(evidence(), listOf(
            S02CompleteSnapshotPage("same-room-tx",
                "stable-full-source-watermark", 0, true, listOf(value))
        ), knownExternalIds = setOf(foreign))

    @Test fun v2FullRoundTripRetainsTagIdsOriginalSourcesAndIncomingGraph() {
        val source = item()
        val value = complete()
        val bytes = S02CompleteRecordCodec.encode(value)
        val read = S02CompleteRecordCodec.decodeComplete(bytes)
        assertEquals(value, read)
        assertEquals(bytes, S02CompleteRecordCodec.encode(read))
        assertEquals(2, read.tagBindings.size)
        assertEquals(tag2, read.tagBindings[1].tagId)
        assertEquals("ai", read.tagBindings[1].normalizedName)
        assertEquals(0, read.tagBindings.first().position)
        assertEquals("rss", read.content.sources.first().owner)
        assertEquals("feed:item:1", read.content.sources.first().sourceKey)
        assertEquals("etag-11", read.content.sources.first().sourceRevision)
        assertEquals(foreign, read.incomingRelations.single().fromItemId)
        assertEquals("full", S02OpenContentCodec.projection(read.content)!!.bodyCoverage)
        val reconstructed = S02CompleteRecordCodec.readBack(read)
        assertEquals(source, reconstructed.record)
        assertEquals(value.content.sources, reconstructed.sources)
        assertEquals(value.content.relations, reconstructed.outgoingRelations)
        assertEquals(value.incomingRelations, reconstructed.incomingRelations)
        assertEquals(value.content.attachments, reconstructed.attachments)
        assertEquals(value.tagBindings, reconstructed.tags)
    }

    @Test fun sourceFingerprintIsStableAcrossReorderedJsonEnvelopeAndSensitiveToOriginalFields() {
        val original = complete()
        val canonical = JSONObject(S02CompleteRecordCodec.encode(original))
        val reordered = JSONObject()
            .put("sourceFingerprint", canonical.getString("sourceFingerprint"))
            .put("incomingRelations", canonical.getJSONArray("incomingRelations"))
            .put("tagBindings", canonical.getJSONArray("tagBindings"))
            .put("record", canonical.getJSONObject("record"))
            .put("schemaVersion", 2)
            .put("format", S02CompleteRecordCodec.FORMAT)
        val decoded = S02CompleteRecordCodec.decodeComplete(reordered.toString())
        assertEquals(original.sourceFingerprint, decoded.sourceFingerprint)
        assertEquals(original, decoded)
        assertEquals(original.sourceFingerprint,
            S02CompleteRecordCodec.seal(
                original.content.copy(
                    sources = original.content.sources.reversed(),
                    relations = original.content.relations.reversed(),
                    attachments = original.content.attachments.reversed()
                ),
                original.tagBindings,
                original.incomingRelations.reversed()
            ).sourceFingerprint)
        assertNotEquals(original.sourceFingerprint,
            S02CompleteRecordCodec.seal(
                original.content.copy(readAt = 21L),
                original.tagBindings, original.incomingRelations
            ).sourceFingerprint)
        assertNotEquals(original.sourceFingerprint,
            S02CompleteRecordCodec.seal(
                original.content.copy(sources = original.content.sources.mapIndexed { index, s ->
                    if (index == 0) s.copy(sourceRevision = "changed-etag") else s
                }), original.tagBindings, original.incomingRelations
            ).sourceFingerprint)
    }

    @Test fun v1RemainsReadableButFailsCompletenessGate() {
        val legacy = S02OpenContentCodec.encode(content())
        assertTrue(S02CompleteRecordCodec.decodeAny(legacy) is S02DecodedFile.LegacyV1)
        assertEquals(content(), (S02CompleteRecordCodec.decodeAny(legacy)
            as S02DecodedFile.LegacyV1).content)
        expect("S02_V1_INCOMPLETE_SOURCE") {
            S02CompleteRecordCodec.decodeComplete(legacy)
        }
        assertTrue(S02CompleteRecordCodec.decodeAny(
            S02CompleteRecordCodec.encode(complete())
        ) is S02DecodedFile.CompleteV2)
        expect("S02_UNSUPPORTED_SCHEMA") {
            S02CompleteRecordCodec.decodeAny(JSONObject(
                S02CompleteRecordCodec.encode(complete())
            ).put("schemaVersion", 3).toString())
        }
    }

    @Test fun sourceFingerprintIncludesSameRevisionIncomingEdgesButIsOrderInvariant() {
        val base = content()
        val older = complete(base, incoming = emptyList())
        val newer = complete(base, incoming = listOf(
            S02IncomingRelation(foreign, "references")))
        assertEquals(older.content.revision, newer.content.revision)
        assertEquals(older.content.bodyHash, newer.content.bodyHash)
        assertNotEquals(older.sourceFingerprint, newer.sourceFingerprint)
        assertEquals(newer.sourceFingerprint,
            complete(base.copy(sources = base.sources.reversed()),
                newer.incomingRelations.reversed()).sourceFingerprint)
        assertNotEquals(newer.sourceFingerprint,
            complete(base.copy(relations = listOf(
                S02Relation(foreign, "mentions")))).sourceFingerprint)
    }

    @Test fun reversedTagsWrongTagIdentityAndGraphTamperAreRejected() {
        val v = complete()
        expect("S02_TAG_BINDING_ORDER") {
            S02CompleteRecordCodec.seal(v.content, tags().reversed(), v.incomingRelations)
        }
        expect("S02_TAG_BINDING_IDENTITY") {
            S02CompleteRecordCodec.seal(v.content,
                tags().mapIndexed { idx, tag ->
                    if (idx == 0) tag.copy(normalizedName = "other") else tag
                }, v.incomingRelations)
        }
        val replaced = JSONObject(S02CompleteRecordCodec.encode(v))
        (replaced.getJSONArray("tagBindings").getJSONObject(0))
            .put("tagId", id2)
        expect("S02_SOURCE_FINGERPRINT_MISMATCH") {
            S02CompleteRecordCodec.decodeComplete(replaced.toString())
        }
        val notBound = v.copy(incomingRelations = listOf(
            S02IncomingRelation(foreign, "different")))
        expect("S02_SOURCE_FINGERPRINT_MISMATCH") {
            S02CompleteRecordCodec.encode(notBound)
        }
        val self = S02OpenContentCodec.fromB05(item(), emptyList(),
            listOf(S02Relation(id, "references")))
        expect("S02_SELF_RELATION_MISMATCH") {
            S02CompleteRecordCodec.seal(self, tags(), emptyList())
        }
    }

    @Test fun duplicateJsonKeysEscapedAliasesAndNonStandardJsonRefused() {
        expect("S02_DUPLICATE_JSON_KEY") {
            S02StrictJson.check("""{"title":"first","title":"other"}""")
        }
        expect("S02_DUPLICATE_JSON_KEY") {
            S02StrictJson.check("""{"nested":[{"a":1,"\u0061":2}]}""")
        }
        expect("S02_INVALID_JSON_SYNTAX") {
            S02StrictJson.check("""{"records":[1,2,]}""")
        }
        expect("S02_INVALID_JSON_SYNTAX") {
            S02StrictJson.check("""{"x":NaN}""")
        }
        val legacy = S02OpenContentCodec.encode(content())
        expect("S02_DUPLICATE_JSON_KEY") {
            S02OpenContentCodec.decode(legacy.replace(
                "\"title\":\"阅读样例\"", "\"title\":\"forged\",\"title\":\"阅读样例\""))
        }
        expect("S02_INVALID_UTF8") {
            S02StrictJson.decodeUtf8(byteArrayOf(0xC3.toByte(), 0x28))
        }
    }

    @Test fun percentEncodedSensitiveUrlQueryAndSourceIdentityRejected() {
        val percentToken = item().copy(content = ContentContract.validate(
            ContentDraft(ContentKind.WEB, "x", "正文",
                BodyState.EXTRACTED, BodyCoverage.FULL,
                "https://example.org/?%74oken=secret")))
        expect("S02_SENSITIVE_URL") {
            S02OpenContentCodec.fromB05(percentToken, emptyList(), emptyList())
        }
        expect("S02_SENSITIVE_URL") {
            S02OpenContentCodec.fromB05(item(), listOf(
                S02SourceLink("rss", "feed:one", null, 1,
                    "https://example.org/?%61pi_key=secret")), emptyList())
        }
        expect("S02_SENSITIVE_URL") {
            S02OpenContentCodec.fromB05(item(), listOf(
                S02SourceLink("browser", "https://example.org/?%2574oken=secret",
                    null, 1, null)), emptyList())
        }
    }

    private fun receipt(request: S02StorageStageRequest) = S02StorageReadback(
        request.module, request.nativeId, request.sourceRevision,
        request.sourceHash, request.sourceSnapshotId,
        request.sourceSnapshotWatermark, request.destinationLogicalPath,
        request.fileFormatVersion, request.expectedFileSha256,
        request.expectedByteLength, "verified", 100L, true,
        request.payloadUtf8.toByteArray(Charsets.UTF_8), null
    )

    @Test fun stageRequestAndIndependentByteReadbackMustMatchFullSource() {
        val original = complete()
        val req = S02StorageHandoff.stageRequest(original, evidence(), audited(original))
        assertEquals("b05", req.module)
        assertEquals("Articles/" + id + ".json", req.destinationLogicalPath)
        assertEquals(2, req.fileFormatVersion)
        assertTrue(req.requirePersistedGrant)
        assertEquals(original, S02StorageHandoff.verifiedReadback(req, receipt(req)))
        S02StorageHandoff.requireUnchangedSource(req, original)
        expect("S02_SOURCE_CHANGED") {
            S02StorageHandoff.requireUnchangedSource(req,
                complete(incoming = emptyList()))
        }
        expect("S02_SNAPSHOT_NOT_PROVEN") {
            S02StorageHandoff.stageRequest(original,
                evidence().copy(transactionallyFrozen = false), audited(original))
        }
        expect("S02_AUDIT_NOT_VERIFIED") {
            S02StorageHandoff.stageRequest(original, evidence(),
                audited(original).copy(partial = true, reasons = listOf("CONFLICT")))
        }
        expect("S02_AUDIT_NOT_VERIFIED") {
            S02StorageHandoff.stageRequest(original, evidence(),
                audited(original).copy(proposedFiles = emptyList()))
        }
        expect("S02_SNAPSHOT_NOT_PROVEN") {
            S02StorageHandoff.stageRequest(original,
                evidence().copy(sourceSchemaVersion = 4), audited(original))
        }
        assertTrue(S02SnapshotAudit.inspect(
            evidence().copy(sourceSchemaVersion = 4),
            listOf(S02SnapshotPage("same-room-tx", "stable-full-source-watermark",
                0, true, listOf(original.content)))
        ).reasons.contains("UNSUPPORTED_B05_SCHEMA"))
    }

    @Test fun providerRevocationCollisionAndMalformedReadbackFailClosed() {
        val req = S02StorageHandoff.stageRequest(complete(), evidence(), audited(complete()))
        val receipt = receipt(req)
        expect("S02_PERMISSION_LOST") {
            S02StorageHandoff.verifiedReadback(req,
                receipt.copy(persistedGrantValid = false))
        }
        expect("S02_STORAGE_CONFLICT") {
            S02StorageHandoff.verifiedReadback(req,
                receipt.copy(authorityState = "conflict"))
        }
        expect("S02_READBACK_NOT_VERIFIED") {
            S02StorageHandoff.verifiedReadback(req,
                receipt.copy(authorityState = "file_primary"))
        }
        expect("S02_READBACK_IDENTITY_MISMATCH") {
            S02StorageHandoff.verifiedReadback(req,
                receipt.copy(nativeId = id2))
        }
        expect("S02_READBACK_HASH_MISMATCH") {
            S02StorageHandoff.verifiedReadback(req,
                receipt.copy(readBackBytes = byteArrayOf(1, 2, 3)))
        }
        expect("S02_READBACK_MISSING") {
            S02StorageHandoff.verifiedReadback(req,
                receipt.copy(readBackBytes = null))
        }
        expect("S02_STORAGE_ERROR") {
            S02StorageHandoff.verifiedReadback(req,
                receipt.copy(lastErrorCode = "S00_PROVIDER_IO"))
        }
    }

    @Test fun v2AuditDetectsIncomingOutgoingMismatchAndPartialCases() {
        val first = content(relations = listOf(
            S02Relation(id2, "references")))
        val second = content(item(id2), emptyList())
        val a = complete(first, incoming = emptyList())
        val bWithoutIncoming = complete(second, incoming = emptyList())
        val badPage = S02CompleteSnapshotPage(
            "same-room-tx", "stable-full-source-watermark", 0, true,
            listOf(a, bWithoutIncoming))
        val bad = S02CompleteSnapshotAudit.inspect(evidence(2), listOf(badPage))
        assertTrue(bad.partial)
        assertTrue(bad.reasons.contains("S02_INCOMING_CLOSURE_MISSING"))
        val b = complete(second,
            incoming = listOf(S02IncomingRelation(id, "references")))
        val good = S02CompleteSnapshotAudit.inspect(evidence(2),
            listOf(badPage.copy(records = listOf(a, b))))
        assertFalse(good.partial)
        assertEquals(2, good.proposedFiles.size)
        assertEquals(b.sourceFingerprint,
            good.proposedFiles[1].fullSourceFingerprint)
        val missingExternal = S02CompleteSnapshotAudit.inspect(evidence(),
            listOf(badPage.copy(records = listOf(complete()))))
        assertTrue(missingExternal.reasons.contains("S02_INCOMING_ENDPOINT_UNPROVEN"))
        val knownExternal = S02CompleteSnapshotAudit.inspect(evidence(),
            listOf(badPage.copy(records = listOf(complete()))),
            knownExternalIds = setOf(foreign))
        assertFalse(knownExternal.partial)
    }

    @Test fun conflictingCrossRecordTagIdsAndAttachmentPathsAreFlaggedPartial() {
        val first = complete(incoming = emptyList())
        val secondContent = content(item(id2), emptyList())
        val sameTagIdentity = S02CompleteRecordCodec.seal(
            secondContent, tags(), emptyList())
        val page = S02CompleteSnapshotPage(
            "same-room-tx", "stable-full-source-watermark", 0, true,
            listOf(first, sameTagIdentity)
        )
        assertFalse(S02CompleteSnapshotAudit.inspect(
            evidence(2), listOf(page)).partial)
        val tagCollision = S02CompleteRecordCodec.seal(
            secondContent, listOf(
                tags()[0].copy(tagId = foreign), tags()[1]), emptyList())
        val conflict = S02CompleteSnapshotAudit.inspect(evidence(2),
            listOf(page.copy(records = listOf(first, tagCollision))))
        assertTrue(conflict.reasons.contains("S02_TAG_NORMALIZED_CONFLICT"))
        val differentAttachment = secondContent.copy(attachments = listOf(
            S02Attachment("Attachments/screenshot/one.png",
                ContentContract.sha256("different"), 9, "image/png")))
        val other = S02CompleteRecordCodec.seal(
            differentAttachment, tags(), emptyList())
        val collision = S02CompleteSnapshotAudit.inspect(evidence(2),
            listOf(page.copy(records = listOf(first, other))))
        assertTrue(collision.reasons.contains("S02_ATTACHMENT_PATH_CONFLICT"))
        val caseAlias = secondContent.copy(attachments = listOf(
            S02Attachment("Attachments/Screenshot/ONE.PNG",
                ContentContract.sha256("different"), 9, "image/png")))
        val caseCollision = S02CompleteSnapshotAudit.inspect(evidence(2),
            listOf(page.copy(records = listOf(first,
                S02CompleteRecordCodec.seal(caseAlias, tags(), emptyList())))))
        assertTrue(caseCollision.reasons.contains("S02_ATTACHMENT_PATH_CONFLICT"))
        expect("S02_INVALID_ATTACHMENT") {
            S02OpenContentCodec.encode(first.content.copy(attachments = listOf(
                S02Attachment("Attachments/a/File.TXT",
                    ContentContract.sha256("one"), 3, "text/plain"),
                S02Attachment("Attachments/a/file.txt",
                    ContentContract.sha256("two"), 3, "text/plain"))))
        }
    }

    @Test fun preserveReadFlagsCoverageAndSourceAfterArchivedOrLinkOnly() {
        val original = item().copy(archivedAt = 50)
        val complete = complete(content(original))
        val roundtrip = S02CompleteRecordCodec.decodeComplete(
            S02CompleteRecordCodec.encode(complete))
        assertEquals(50L, roundtrip.content.archivedAt)
        assertEquals(20L, roundtrip.content.readAt)
        assertTrue(roundtrip.content.favorite)
        assertTrue(roundtrip.content.inboxPending)
        assertEquals(null, S02OpenContentCodec.projection(roundtrip.content))
        val link = ContentContract.create(id, ContentDraft(
            ContentKind.WEB, "只有链接", "",
            BodyState.LINK_ONLY, BodyCoverage.NONE,
            "https://example.org/link"), 5)
        val emptyTags = S02CompleteRecordCodec.seal(
            S02OpenContentCodec.fromB05(link, emptyList(), emptyList()),
            emptyList(), emptyList())
        assertEquals(emptyTags, S02CompleteRecordCodec.decodeComplete(
            S02CompleteRecordCodec.encode(emptyTags)))
        assertEquals(BodyCoverage.NONE, emptyTags.content.bodyCoverage)
    }
}
