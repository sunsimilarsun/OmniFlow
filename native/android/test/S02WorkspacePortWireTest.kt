package dev.omniflow.omniflow.content

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.json.JSONObject
import java.util.Base64

/** B1 test SOURCE only; B10 build owner registers it in the Android Host.
 * Receipts here are synthetic contract fixtures, never real SAF observations. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
internal class S02WorkspacePortWireTest {
    private val id = "550e8400-e29b-41d4-a716-446655440000"
    private val otherId = "550e8400-e29b-41d4-a716-446655440001"

    private fun reject(code: String, work: () -> Any?) {
        try { work(); fail("Expected $code") }
        catch (e: S02Rejected) { assertEquals(code, e.code) }
    }

    private fun request(): S02StorageStageRequest {
        val source = ContentContract.create(id, ContentDraft(
            ContentKind.WEB, "中文网页", "保存的全文😀\n第二行",
            BodyState.EXTRACTED, BodyCoverage.FULL, "https://example.org/article"
        ), 100L)
        val open = S02OpenContentCodec.fromB05(source, emptyList(), emptyList())
        val complete = S02CompleteRecordCodec.seal(open, emptyList(), emptyList())
        val watermark = ContentContract.sha256("complete transaction snapshot")
        val evidence = S02SnapshotEvidence("snapshot-1", watermark, 1, true, 3)
        val audit = S02CompleteSnapshotAudit.inspect(evidence, listOf(
            S02CompleteSnapshotPage("snapshot-1", watermark, 0, true, listOf(complete))
        ))
        assertFalse(audit.partial)
        return S02StorageHandoff.stageRequest(complete, evidence, audit)
    }

    private fun baseReceipt(req: S02StorageStageRequest): Map<String, Any?> = mapOf(
        "protocolVersion" to 1,
        "protocolFormat" to "omniflow.workspace-port.v1",
        "module" to "b05",
        "nativeId" to req.nativeId,
        "sourceRevision" to req.sourceRevision,
        "sourceHash" to req.sourceHash,
        "destinationLogicalPath" to req.destinationLogicalPath,
        "destinationHash" to req.expectedFileSha256,
        "fileFormatVersion" to "omniflow.s02.content.v2",
        "checkedAt" to 200L,
        "authorityState" to "staged",
        "lastErrorCode" to null,
        "authorityActivated" to false,
        "sourceRevisionChecked" to false,
        "providerCasGuaranteed" to false,
        "headSha256" to null,
        "generation" to null
    )

    private fun stageReceipt(req: S02StorageStageRequest): Map<String, Any?> =
        baseReceipt(req) + mapOf(
            "state" to "staged", "pendingRecovery" to true,
            "stageName" to ("data-r" + req.sourceRevision + "-" +
                req.expectedFileSha256 + ".blob")
        )

    private fun readReceipt(req: S02StorageStageRequest): Map<String, Any?> =
        baseReceipt(req) + mapOf(
            "state" to "observed_bytes",
            "pendingRecovery" to false,
            "fileObservationMatchesHead" to true,
            "headCurrentSourceRevision" to req.sourceRevision,
            "headSha256" to ContentContract.sha256("head"),
            "generation" to 1L,
            "content" to req.payloadUtf8.toByteArray(Charsets.UTF_8)
        )

    @Test fun s00TargetHasExactModuleAndSixFields() {
        val r = request()
        assertEquals("b05", r.module)
        val target = S02WorkspacePortWire.target(r)
        assertEquals(setOf("module", "nativeId", "logicalPath",
            "sourceRevision", "sourceHash", "formatVersion"), target.keys)
        assertEquals("b05", target["module"])
        assertEquals("Articles/$id.json", target["logicalPath"])
        assertEquals("omniflow.s02.content.v2", target["formatVersion"])
        val call = S02WorkspacePortWire.stageCall(r)
        assertEquals("dev.omniflow/documents.v1", call.channel)
        assertEquals("workspaceStageImmutable", call.method)
        assertEquals(target, call.arguments.filterKeys { it != "content" })
        assertTrue((call.arguments["content"] as ByteArray)
            .contentEquals(r.payloadUtf8.toByteArray(Charsets.UTF_8)))
    }

    @Test fun s00ReadAndReconcileHaveNoUnexpectedWriteArgs() {
        val r = request()
        val calls = listOf(
            S02WorkspacePortWire.listCall(r),
            S02WorkspacePortWire.readCall(r),
            S02WorkspacePortWire.reconcileCall(r))
        assertEquals(listOf("workspaceListSnapshot", "workspaceReadVerified",
            "workspaceReconcile"), calls.map { it.method })
        assertTrue(calls.all { it.channel == S02WorkspacePortWire.CHANNEL &&
            it.arguments == S02WorkspacePortWire.target(r) })
    }

    @Test fun stagedReceiptIsPendingRatherThanCommitted() {
        val r = request()
        val stage = S02WorkspacePortWire.inspectStageReceipt(r, stageReceipt(r))
        assertEquals(r.expectedFileSha256, stage.destinationSha256)
        assertTrue(stage.pendingRecovery)
        assertFalse(stage.authorityActivated)
        reject("S02_S00_STAGE_NOT_OBSERVED") {
            S02WorkspacePortWire.inspectStageReceipt(r,
                stageReceipt(r) + mapOf("pendingRecovery" to false))
        }
    }

    @Test fun observedHeadRoundTripStillHasNoFilePrimaryAuthority() {
        val r = request()
        val observed = S02WorkspacePortWire.inspectObservedRead(r, readReceipt(r))
        assertEquals(id, observed.record.content.itemId)
        assertEquals(r.sourceHash, observed.record.sourceFingerprint)
        assertEquals("staged", observed.authorityState)
        assertEquals(1L, observed.generation)
        assertFalse(observed.authorityActivated)
        assertFalse(observed.sourceRevisionChecked)
        assertFalse(observed.providerCasGuaranteed)
    }

    @Test fun fabricatedAuthorityAndFutureProtocolFailClosed() {
        val r = request()
        for (state in listOf("file_primary", "verified", "legacy_authority")) {
            reject("S02_S00_AUTHORITY_UNSUPPORTED") {
                S02WorkspacePortWire.inspectObservedRead(r,
                    readReceipt(r) + mapOf("authorityState" to state))
            }
        }
        for (field in listOf("authorityActivated", "sourceRevisionChecked",
            "providerCasGuaranteed")) {
            reject("S02_S00_AUTHORITY_UNSUPPORTED") {
                S02WorkspacePortWire.inspectObservedRead(r,
                    readReceipt(r) + mapOf(field to true))
            }
        }
        reject("S02_S00_RECEIPT_IDENTITY") {
            S02WorkspacePortWire.inspectObservedRead(r,
                readReceipt(r) + mapOf("protocolVersion" to 2))
        }
    }

    @Test fun wrongModuleUuidPathRevisionOrVersionFailsReceiptIdentity() {
        val r = request()
        for ((key, wrong) in listOf(
            "module" to "s02",
            "nativeId" to otherId,
            "sourceRevision" to 999L,
            "sourceHash" to ContentContract.sha256("tampered"),
            "destinationLogicalPath" to "Articles/renamed.json",
            "fileFormatVersion" to "omniflow.s02.content.v3")) {
            reject("S02_S00_RECEIPT_IDENTITY") {
                S02WorkspacePortWire.inspectObservedRead(r,
                    readReceipt(r) + mapOf(key to wrong))
            }
        }
    }

    @Test fun revokedGrantConflictsOrIncompleteHeadCannotPass() {
        val r = request()
        reject("S02_PERMISSION_LOST") {
            S02WorkspacePortWire.inspectObservedRead(r,
                readReceipt(r) + mapOf("authorityState" to "permission_lost",
                    "lastErrorCode" to "PERMISSION_REVOKED"))
        }
        reject("S02_STORAGE_CONFLICT") {
            S02WorkspacePortWire.inspectObservedRead(r,
                readReceipt(r) + mapOf("authorityState" to "conflict"))
        }
        for ((key, wrong) in listOf(
            "pendingRecovery" to true,
            "fileObservationMatchesHead" to false,
            "headCurrentSourceRevision" to 2L,
            "headSha256" to "bad",
            "generation" to 0L
        )) {
            reject("S02_S00_READBACK_UNVERIFIED") {
                S02WorkspacePortWire.inspectObservedRead(r,
                    readReceipt(r) + mapOf(key to wrong))
            }
        }
    }

    @Test fun changedReadbackBytesFailHashAndMissingBytesFailSafe() {
        val r = request()
        reject("S02_S00_READBACK_MISSING") {
            S02WorkspacePortWire.inspectObservedRead(r,
                readReceipt(r) + mapOf("content" to "not binary"))
        }
        reject("S02_S00_READBACK_HASH") {
            S02WorkspacePortWire.inspectObservedRead(r,
                readReceipt(r) + mapOf("content" to byteArrayOf(1, 2, 3)))
        }
        reject("S02_S00_READBACK_UNVERIFIED") {
            S02WorkspacePortWire.inspectObservedRead(r,
                readReceipt(r) + mapOf("destinationHash" to
                    ContentContract.sha256("incorrect")))
        }
    }

    private fun freshlyRechecked(req: S02StorageStageRequest): S02SourceRecheck {
        val value = S02CompleteRecordCodec.decodeComplete(req.payloadUtf8)
        val evidence = S02SnapshotEvidence(
            req.sourceSnapshotId, req.sourceSnapshotWatermark, 1, true, 3)
        val pages = listOf(S02CompleteSnapshotPage(
            req.sourceSnapshotId, req.sourceSnapshotWatermark, 0, true, listOf(value)))
        val audit = S02CompleteSnapshotAudit.inspect(evidence, pages)
        return S02SourceRecheckGate.verify(req, evidence, audit, pages)
    }

    @Test fun userConfirmedObservedHeadCallMatchesCurrentS00MethodArguments() {
        val r = request()
        val proof = freshlyRechecked(r)
        val expectedParent = ContentContract.sha256("old observed marker")
        val call = S02WorkspacePortWire.observedCommitCall(
            r, proof, expectedParent, userConfirmed = true)
        assertEquals("workspaceCommitObservedHead", call.method)
        assertEquals(S02WorkspacePortWire.CHANNEL, call.channel)
        assertEquals(S02WorkspacePortWire.target(r),
            call.arguments.filterKeys {
                it !in setOf("contentSha256", "expectedParentSha256", "confirmed")
            })
        assertEquals(r.expectedFileSha256, call.arguments["contentSha256"])
        assertEquals(expectedParent, call.arguments["expectedParentSha256"])
        assertEquals(true, call.arguments["confirmed"])
    }

    @Test fun observedHeadCommitRefusesImplicitConfirmationOrStaleSource() {
        val r = request()
        val valid = freshlyRechecked(r)
        reject("S02_S00_CONFIRMATION_REQUIRED") {
            S02WorkspacePortWire.observedCommitCall(
                r, valid, null, userConfirmed = false)
        }
        reject("S02_SOURCE_CHANGED") {
            S02WorkspacePortWire.observedCommitCall(
                r, valid.copy(sourceHash = ContentContract.sha256("other")),
                null, userConfirmed = true)
        }
        reject("S02_SOURCE_CHANGED") {
            S02WorkspacePortWire.observedCommitCall(
                r, valid.copy(snapshotWatermark = ContentContract.sha256("changed")),
                null, userConfirmed = true)
        }
        reject("S02_S00_INVALID_PARENT") {
            S02WorkspacePortWire.observedCommitCall(
                r, valid, "invalid-parent", userConfirmed = true)
        }
    }

    @Test fun observedHeadMarkerReceiptNeverClaimsFileAuthority() {
        val r = request()
        val receipt = baseReceipt(r) + mapOf(
            "state" to "observed_head",
            "headSha256" to ContentContract.sha256("committed observed marker"),
            "generation" to 1L
        )
        val marker = S02WorkspacePortWire.inspectCommitReceipt(r, receipt)
        assertFalse(marker.authorityActivated)
        assertEquals(1L, marker.generation)
        reject("S02_S00_COMMIT_NOT_OBSERVED") {
            S02WorkspacePortWire.inspectCommitReceipt(r,
                receipt + mapOf("state" to "file_primary"))
        }
        reject("S02_S00_COMMIT_NOT_OBSERVED") {
            S02WorkspacePortWire.inspectCommitReceipt(r,
                receipt + mapOf("headSha256" to "bad"))
        }
    }

    @Test fun manuallyChangedTargetAndPayloadRejectedBeforeStage() {
        val r = request()
        val unsafe = listOf(
            r.copy(module = "s02"),
            r.copy(kind = "note"),
            r.copy(destinationLogicalPath = "Notes/$id.json"),
            r.copy(destinationLogicalPath = "Articles/../$id.json"),
            r.copy(fileFormatVersion = 99),
            r.copy(sourceSnapshotWatermark = "unverified")
        )
        unsafe.forEach { bad ->
            reject("S02_S00_TARGET_INCOMPATIBLE") {
                S02WorkspacePortWire.stageCall(bad)
            }
        }
        reject("S02_S00_PAYLOAD_MISMATCH") {
            S02WorkspacePortWire.stageCall(r.copy(
                payloadUtf8 = r.payloadUtf8.replace("中文网页", "更改标题")))
        }
    }
    @Test fun b10ExcerptKeepsOriginalNoteUuidUnderB05AndExcerptsPath() {
        val originalId = otherId
        val original = ContentContract.create(originalId, ContentDraft(
            ContentKind.WEB, "甲文", "甲😀乙",
            BodyState.EXTRACTED, BodyCoverage.FULL,
            "https://example.org/original"
        ), 10L)
        val hash = original.content.bodyHash
        val payload = JSONObject()
            .put("unit", "utf16")
            .put("itemId", originalId)
            .put("bodyHash", hash)
            .put("start", 1)
            .put("end", 3)
            .put("quote", "😀")
            .put("before", "甲")
            .put("after", "乙")
            .toString()
        val sourceKey = "b10:excerpt:v1:" +
            Base64.getUrlEncoder().withoutPadding()
                .encodeToString(payload.toByteArray(Charsets.UTF_8))
        val note = ContentContract.create(id, ContentDraft(
            ContentKind.NOTE, "摘录：甲文", "【原文】\n😀",
            BodyState.USER_AUTHORED, BodyCoverage.FULL
        ), 11L)
        val excerpt = S02OpenContentCodec.fromB05(note,
            listOf(S02SourceLink("b10_excerpt", sourceKey, hash, 11L, null)),
            listOf(S02Relation(originalId, "excerpt_of")))
        val full = S02CompleteRecordCodec.seal(excerpt, emptyList(), emptyList())
        val fingerprint = ContentContract.sha256("consistent article + excerpt")
        val evidence = S02SnapshotEvidence("b10-capture", fingerprint, 1, true, 3)
        val pages = listOf(S02CompleteSnapshotPage("b10-capture",
            fingerprint, 0, true, listOf(full)))
        val audit = S02CompleteSnapshotAudit.inspect(evidence, pages,
            knownExternalIds = setOf(originalId),
            sourceRecords = mapOf(originalId to original))
        assertFalse(audit.partial)
        val req = S02StorageHandoff.stageRequest(full, evidence, audit)
        val target = S02WorkspacePortWire.target(req)
        assertEquals("b05", target["module"])
        assertEquals(id, target["nativeId"])
        assertEquals("Excerpts/$id.json", target["logicalPath"])
        assertEquals(full, S02WorkspacePortWire.inspectObservedRead(
            req, readReceipt(req)).record)
    }

    @Test fun consumesNativeS00ErrorGroupWithoutInventingRetryOrDeletingFiles() {
        val detail: Map<String, Any?> = mapOf(
            "protocolVersion" to 1,
            "protocolFormat" to "omniflow.workspace-port.v1",
            "errorGroup" to "permission",
            "retryAutomatically" to false,
            "preserveOriginalFiles" to true
        )
        val failure = S02WorkspacePortWire.bridgeFailure("PERMISSION_REVOKED", detail)
        assertEquals("PERMISSION_REVOKED", failure.code)
        assertEquals("permission", failure.group)
        assertFalse(failure.retryAutomatically)
        assertTrue(failure.preserveOriginalFiles)
        val absent = S02WorkspacePortWire.bridgeFailure("PROVIDER_UNAVAILABLE", null)
        assertEquals("unknown", absent.group)
        assertFalse(absent.retryAutomatically)
        reject("S02_S00_ERROR_INVALID") {
            S02WorkspacePortWire.bridgeFailure("PERMISSION_REVOKED",
                detail + mapOf("retryAutomatically" to true))
        }
        reject("S02_S00_ERROR_INVALID") {
            S02WorkspacePortWire.bridgeFailure("PERMISSION_REVOKED",
                detail + mapOf("protocolVersion" to 2))
        }
    }

}
