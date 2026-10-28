package dev.omniflow.omniflow.content

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class OpenFileRevisionPolicyTest {
    private val a = "a".repeat(64)
    private val b = "b".repeat(64)
    private fun decide(
        existing: Boolean = true,
        occupied: Boolean = true,
        base: String? = a,
        disk: String? = a,
        next: String = b,
        oldRevision: Long? = 2,
        newRevision: Long = 3,
        formatChanged: Boolean = false
    ) = OpenFileRevisionPolicy.decide(
        existing, occupied, base, disk, next, oldRevision, newRevision, formatChanged
    )

    @Test fun newDocumentNeverOverwritesExistingName() {
        assertEquals(OpenFileRevisionPolicy.Verdict.CREATE, decide(false, false))
        assertEquals(OpenFileRevisionPolicy.Verdict.FILE_CONFLICT, decide(false, true))
    }

    @Test fun externalChangesWinOverStaleAppRevision() {
        assertEquals(OpenFileRevisionPolicy.Verdict.EXTERNAL_EDIT_CONFLICT, decide(disk = b))
        assertEquals(OpenFileRevisionPolicy.Verdict.STALE_REVISION, decide(newRevision = 1))
        assertEquals(OpenFileRevisionPolicy.Verdict.FORMAT_CHANGE_REQUIRED, decide(formatChanged = true))
    }

    @Test fun idempotentRetryRequiresSamePayload() {
        assertEquals(OpenFileRevisionPolicy.Verdict.UNCHANGED,
            decide(next = a, newRevision = 2))
        assertEquals(OpenFileRevisionPolicy.Verdict.REVISION_PAYLOAD_CONFLICT,
            decide(next = b, newRevision = 2))
        assertEquals(OpenFileRevisionPolicy.Verdict.WRITE_NEW_VERSION, decide())
    }

    @Test fun corruptInputsMustNotProduceWriteApproval() {
        assertThrows(IllegalArgumentException::class.java) { decide(base = "broken") }
        assertThrows(IllegalArgumentException::class.java) { decide(disk = "broken") }
        assertThrows(IllegalArgumentException::class.java) { decide(newRevision = 0) }
        assertThrows(IllegalArgumentException::class.java) { decide(oldRevision = null) }
    }

    @Test fun filenamesAreStableAndBoundedToKnownFormats() {
        val id = "550e8400-e29b-41d4-a716-446655440000"
        assertEquals("note-$id.md", OpenFileRevisionPolicy.noteFilename(id, "markdown"))
        assertEquals("note-$id.txt", OpenFileRevisionPolicy.noteFilename(id, "plain"))
        assertThrows(IllegalArgumentException::class.java) {
            OpenFileRevisionPolicy.noteFilename("../../escape", "markdown")
        }
    }
    @Test fun providerCapabilityMatrixIsConservative() {
        val missing = OpenSafProviderPolicy.Inspection(false, false, false)
        assertEquals("permission_lost", missing.immutableCreateState())
        assertEquals("PERMISSION_REVOKED", missing.stableReplacementError())
        val readOnly = OpenSafProviderPolicy.Inspection(true, false, true)
        assertEquals("read_only", readOnly.immutableCreateState())
        assertEquals("READ_ONLY", readOnly.stableReplacementError())
        val cannotCreate = OpenSafProviderPolicy.Inspection(true, true, false)
        assertEquals("unsupported", cannotCreate.immutableCreateState())
        val canCreate = OpenSafProviderPolicy.Inspection(true, true, true)
        assertEquals("create_candidate", canCreate.immutableCreateState())
        assertEquals(false, canCreate.receipt()["stableReplaceSupported"])
        assertEquals("none", canCreate.receipt()["authority"])
    }

    @Test fun documentWriteAndRenameFlagsNeverEnableUnsafeReplacement() {
        val allFlags = OpenSafProviderPolicy.Inspection(
            true, true, true, targetWritable = true,
            targetRenameable = true, targetDeletable = true
        )
        assertEquals("UNSAFE_REPLACE_UNSUPPORTED", allFlags.stableReplacementError())
        assertEquals(false, allFlags.receipt()["stableReplaceSupported"])
        val noWrite = allFlags.copy(targetWritable = false)
        assertEquals("READ_ONLY", noWrite.stableReplacementError())
        val unknownFlags = allFlags.copy(targetWritable = null, targetRenameable = null)
        assertEquals("UNSAFE_REPLACE_UNSUPPORTED", unknownFlags.stableReplacementError())
    }

    @Test fun creatingImmutableFilesDoesNotProveStablePrimaryAuthority() {
        val policy = OpenSafProviderPolicy.Inspection(true, true, true)
        assertEquals(true, policy.receipt()["immutableCreateCandidate"])
        assertEquals(false, policy.receipt()["stableReplaceSupported"])
        assertEquals("UNSAFE_REPLACE_UNSUPPORTED", policy.receipt()["stableReplaceError"])
    }

    @Test fun stableExportReconciliationRecognizesOrphansAfterPreferenceLoss() {
        val id = "550e8400-e29b-41d4-a716-446655440000"
        val saved = "note-" + id + ".md"
        val absent = OpenStableFileRecoveryPolicy.reconcile(id, null, emptyList(), false)
        assertEquals(OpenStableFileRecoveryPolicy.State.NOT_EXPORTED, absent.state)
        val orphan = OpenStableFileRecoveryPolicy.reconcile(id, null,
            listOf(OpenStableFileRecoveryPolicy.Observed("newDoc", saved, a)), false)
        assertEquals(OpenStableFileRecoveryPolicy.State.UNTRACKED, orphan.state)
        val interrupted = OpenStableFileRecoveryPolicy.reconcile(id, null,
            listOf(OpenStableFileRecoveryPolicy.Observed("newDoc", saved, a)), true)
        assertEquals(OpenStableFileRecoveryPolicy.State.PENDING_RECOVERY, interrupted.state)
        val ambiguous = OpenStableFileRecoveryPolicy.reconcile(id, null,
            listOf(OpenStableFileRecoveryPolicy.Observed("x", saved, a),
                OpenStableFileRecoveryPolicy.Observed("y", saved, b)), false)
        assertEquals(OpenStableFileRecoveryPolicy.State.AMBIGUOUS, ambiguous.state)
    }

    @Test fun stableExportReconciliationSeparatesIdentityAndByteConflicts() {
        val id = "550e8400-e29b-41d4-a716-446655440000"
        val filename = "note-" + id + ".md"
        val baseline = OpenStableFileRecoveryPolicy.Projection(
            "originalDoc", filename, "markdown", 7L, a
        )
        fun one(doc: String, name: String, sha: String?) =
            listOf(OpenStableFileRecoveryPolicy.Observed(doc, name, sha))
        fun state(files: List<OpenStableFileRecoveryPolicy.Observed>, pending: Boolean = false) =
            OpenStableFileRecoveryPolicy.reconcile(id, baseline, files, pending).state
        assertEquals(OpenStableFileRecoveryPolicy.State.FILE_MISSING, state(emptyList()))
        assertEquals(OpenStableFileRecoveryPolicy.State.FILE_REPLACED,
            state(one("anotherDoc", filename, a)))
        assertEquals(OpenStableFileRecoveryPolicy.State.FILE_RENAMED,
            state(one("originalDoc", "renamed-by-obsidian.md", a)))
        assertEquals(OpenStableFileRecoveryPolicy.State.EXTERNAL_EDIT_CONFLICT,
            state(one("originalDoc", filename, b)))
        assertEquals(OpenStableFileRecoveryPolicy.State.MATCHING_EXPORT,
            state(one("originalDoc", filename, a)))
        assertEquals(OpenStableFileRecoveryPolicy.State.PENDING_RECOVERY,
            state(one("originalDoc", filename, a), true))
        assertEquals(OpenStableFileRecoveryPolicy.State.UNVERIFIED,
            state(one("originalDoc", filename, null)))
    }

    @Test fun portableExternalSnapshotsUseFullHashAndNeverInventAuthority() {
        val id = "550e8400-e29b-41d4-a716-446655440000"
        val markdown = OpenStableFileRecoveryPolicy.snapshotName(id, "markdown", a)
        assertEquals("note-" + id + "-external-" + a + ".md", markdown)
        assertEquals(a, OpenStableFileRecoveryPolicy.snapshotHash(id, markdown))
        assertEquals(null, OpenStableFileRecoveryPolicy.snapshotHash(id,
            "note-" + id + "-external-" + a.take(12) + ".md"))
        assertEquals(null, OpenStableFileRecoveryPolicy.snapshotHash(id,
            "note-" + id + "-external-" + a + ".json"))
        assertThrows(IllegalArgumentException::class.java) {
            OpenStableFileRecoveryPolicy.snapshotName("../invalid", "markdown", a)
        }
        assertThrows(IllegalArgumentException::class.java) {
            OpenStableFileRecoveryPolicy.snapshotName(id, "markdown", "short")
        }
    }

    @Test fun projectionCorruptionIsNotSilentlyImported() {
        val id = "550e8400-e29b-41d4-a716-446655440000"
        val invalid = OpenStableFileRecoveryPolicy.Projection(
            "doc", "note-" + id + ".md", "markdown", 0L, a
        )
        assertThrows(IllegalArgumentException::class.java) {
            OpenStableFileRecoveryPolicy.reconcile(id, invalid, emptyList(), false)
        }
    }


    @Test fun workspacePathsAreModuleScopedAndTraversalProof() {
        val source = "a".repeat(64)
        val id = "550e8400-e29b-41d4-a716-446655440000"
        fun target(path: String) = WorkspaceFileLedger.Target(
            "b05", id, path, 7L, source, "note.v2"
        )
        val good = target("Notes/note-$id.md")
        assertEquals(good, good.validate())
        assertEquals(64, good.idHash.length)
        assertThrows(IllegalArgumentException::class.java) {
            target("Notes/../escape.md").validate()
        }
        assertThrows(IllegalArgumentException::class.java) {
            target("Config/router.json").validate()
        }
        assertThrows(IllegalArgumentException::class.java) {
            target("Notes/note.txt").validate()
        }
        assertThrows(IllegalArgumentException::class.java) {
            target("Notes/.internal.md").validate()
        }
    }

    @Test fun workspaceObservedHeadIsCanonicalAndPortable() {
        val id = "550e8400-e29b-41d4-a716-446655440000"
        val target = WorkspaceFileLedger.Target(
            "b05", id, "Notes/note-$id.md", 7L, a, "note.v2"
        )
        val first = WorkspaceFileLedger.next(target, null, a)
        val raw = WorkspaceFileLedger.encode(first)
        val file = WorkspaceFileLedger.FileRecord(
            WorkspaceFileLedger.headName(first), raw
        )
        val head = WorkspaceFileLedger.decode(file)
        assertEquals(first, head.entry)
        assertEquals(head, WorkspaceFileLedger.resolve(target, listOf(file)))
        assertEquals("staged", WorkspaceFileLedger.receipt(target, "staged",
            a, head)["authorityState"])
        assertEquals(false, WorkspaceFileLedger.receipt(target, "staged",
            a, head)["authorityActivated"])
        val updated = target.copy(sourceRevision = 8L, sourceHash = b)
        val second = WorkspaceFileLedger.next(updated, head, b)
        assertEquals(2L, second.generation)
        assertEquals(head.sha256, second.parentCommitSha256)
        assertEquals(2L, WorkspaceFileLedger.resolve(target, listOf(
            file, WorkspaceFileLedger.FileRecord(
                WorkspaceFileLedger.headName(second),
                WorkspaceFileLedger.encode(second))))!!.entry.generation)
    }

    @Test fun workspaceRejectsMalformedHeadsForksAndStaleRevisions() {
        val id = "550e8400-e29b-41d4-a716-446655440000"
        val target = WorkspaceFileLedger.Target(
            "b05", id, "Notes/note-$id.md", 3L, a, "note.v2"
        )
        val first = WorkspaceFileLedger.next(target, null, a)
        val file = WorkspaceFileLedger.FileRecord(
            WorkspaceFileLedger.headName(first), WorkspaceFileLedger.encode(first)
        )
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceFileLedger.resolve(target, listOf(file, file))
        }
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceFileLedger.decode(file.copy(name = "head-g1-forged.json"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceFileLedger.decode(file.copy(body = file.body + " "))
        }
        val head = WorkspaceFileLedger.decode(file)
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceFileLedger.next(target, head, b)
        }
        val nextTarget = target.copy(sourceRevision = 4L, sourceHash = b)
        val second = WorkspaceFileLedger.next(nextTarget, head, b)
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceFileLedger.resolve(target, listOf(
                WorkspaceFileLedger.FileRecord(
                    WorkspaceFileLedger.headName(second),
                    WorkspaceFileLedger.encode(second)
                )
            ))
        }
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceFileLedger.resolve(target, listOf(
                file, file.copy(name = "head-g9-" + "a".repeat(20) + ".json")
            ))
        }
    }

    private data class EpochFixture(
        val heads: List<WorkspaceFileLedger.FileRecord>,
        val stages: List<String>,
        val last: WorkspaceFileLedger.Head
    )
    private fun generateEpoch(
        firstRevision: Int, anchor: WorkspaceFileLedger.Head? = null
    ): EpochFixture {
        val id = "550e8400-e29b-41d4-a716-446655440000"
        val records = mutableListOf<WorkspaceFileLedger.FileRecord>()
        val stages = mutableListOf<String>()
        var previous = anchor
        for (revision in firstRevision until firstRevision + 256) {
            val target = WorkspaceFileLedger.Target("b05", id,
                "Notes/note-$id.md", revision.toLong(),
                ContentContract.sha256("source-$revision"), "note.v2")
            val digest = ContentContract.sha256("payload-$revision")
            val entry = WorkspaceFileLedger.next(target, previous, digest)
            val item = WorkspaceFileLedger.FileRecord(
                WorkspaceFileLedger.headName(entry), WorkspaceFileLedger.encode(entry))
            previous = WorkspaceFileLedger.decode(item)
            records.add(item)
            stages.add(entry.stageName)
        }
        return EpochFixture(records, stages, requireNotNull(previous))
    }

    @Test fun rolloverAt256RetainsAllOriginalHeadAndStageIdentity() {
        val id = "550e8400-e29b-41d4-a716-446655440000"
        val target = WorkspaceFileLedger.Target("b05", id,
            "Notes/note-$id.md", 257L, a, "note.v2")
        val first = generateEpoch(1)
        assertEquals(256, first.heads.size)
        assertEquals(256, first.stages.size)
        assertEquals(256L, first.last.entry.generation)
        val seal = WorkspaceHistoryEpoch.makeSeal(
            target, 1, first.heads, first.stages, null)
        val sealEncoded = WorkspaceHistoryEpoch.encode(seal)
        assertEquals(seal, WorkspaceHistoryEpoch.decodeSeal(sealEncoded))
        assertEquals(true, WorkspaceHistoryEpoch.verifySeal(
            target, seal, first.heads, first.stages, null))
        val anchor = WorkspaceHistoryEpoch.anchor(target, seal)
        assertEquals(2, anchor.epoch)
        assertEquals(anchor, WorkspaceHistoryEpoch.decodeAnchor(
            WorkspaceHistoryEpoch.encode(anchor)))
        assertEquals("epoch-000002", WorkspaceHistoryEpoch.folderName(2))
        val second = generateEpoch(257, first.last)
        val firstHead = WorkspaceFileLedger.decode(second.heads.first())
        assertEquals(257L, firstHead.entry.generation)
        assertEquals(first.last.sha256, firstHead.entry.parentCommitSha256)
        assertEquals(512L, WorkspaceFileLedger.resolve(
            target, second.heads, first.last)!!.entry.generation)
        assertEquals(1, WorkspaceHistoryEpoch.epochFor(256L))
        assertEquals(2, WorkspaceHistoryEpoch.epochFor(257L))
        assertEquals(3, WorkspaceHistoryEpoch.epochFor(513L))
    }

    @Test fun fullSecondEpochCanSealWithoutDeletingFirstEpoch() {
        val id = "550e8400-e29b-41d4-a716-446655440000"
        val target = WorkspaceFileLedger.Target("b05", id,
            "Notes/note-$id.md", 513L, a, "note.v2")
        val first = generateEpoch(1)
        val seal1 = WorkspaceHistoryEpoch.makeSeal(
            target, 1, first.heads, first.stages, null)
        val second = generateEpoch(257, first.last)
        val seal2 = WorkspaceHistoryEpoch.makeSeal(target, 2,
            second.heads, second.stages, WorkspaceHistoryEpoch.sealHash(seal1))
        assertEquals(512L, seal2.endGeneration)
        assertEquals(3, WorkspaceHistoryEpoch.anchor(target, seal2).epoch)
        val nextTarget = target.copy(sourceRevision = 513L,
            sourceHash = ContentContract.sha256("source-513"))
        val next = WorkspaceFileLedger.next(nextTarget, second.last,
            ContentContract.sha256("payload-513"))
        assertEquals(513L, next.generation)
        assertEquals(second.last.sha256, next.parentCommitSha256)
        assertEquals(256, first.heads.size)
        assertEquals(256, second.heads.size)
        assertEquals(256, first.stages.size)
        assertEquals(256, second.stages.size)
    }

    @Test fun archivedEpochFailsOnOrphanMissingStageOrReorderedFork() {
        val id = "550e8400-e29b-41d4-a716-446655440000"
        val target = WorkspaceFileLedger.Target("b05", id,
            "Notes/note-$id.md", 260L, a, "note.v2")
        val first = generateEpoch(1)
        val original = WorkspaceHistoryEpoch.makeSeal(
            target, 1, first.heads, first.stages, null)
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceHistoryEpoch.makeSeal(target, 1, first.heads,
                first.stages.dropLast(1), null)
        }
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceHistoryEpoch.makeSeal(target, 1, first.heads,
                first.stages.dropLast(1) + "data-r999-aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa.blob", null)
        }
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceHistoryEpoch.verifySeal(target, original,
                first.heads, first.stages.reversed().dropLast(1) +
                    "data-r999-aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa.blob", null)
        }
        val fakeFork = first.heads.toMutableList().apply {
            this[1] = this[0]
        }
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceHistoryEpoch.makeSeal(target, 1, fakeFork, first.stages, null)
        }
    }

    @Test fun corruptSealsAnchorsAndEpochGapsNeverAutoRepair() {
        val id = "550e8400-e29b-41d4-a716-446655440000"
        val target = WorkspaceFileLedger.Target("b05", id,
            "Notes/note-$id.md", 257L, a, "note.v2")
        val first = generateEpoch(1)
        val seal = WorkspaceHistoryEpoch.makeSeal(target, 1,
            first.heads, first.stages, null)
        val encoded = WorkspaceHistoryEpoch.encode(seal)
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceHistoryEpoch.decodeSeal(encoded + " ")
        }
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceHistoryEpoch.decodeSeal(encoded.replace(
                "\"epoch\":1", "\"epoch\":3"))
        }
        val anchor = WorkspaceHistoryEpoch.anchor(target, seal)
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceHistoryEpoch.decodeAnchor(
                WorkspaceHistoryEpoch.encode(anchor) + "\n")
        }
        assertEquals(null, WorkspaceHistoryEpoch.parseFolder("epoch-000001"))
        assertEquals(null, WorkspaceHistoryEpoch.parseFolder("epoch-000003/../x"))
        assertEquals(null, WorkspaceHistoryEpoch.parseFolder("epoch-000513"))
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceHistoryEpoch.epochFor(0)
        }
    }

    @Test fun explicitRecoveryEvidenceNamesAreSafeAndDoNotDeleteInputs() {
        val source = ContentContract.sha256("raw external byte evidence")
        val policy = WorkspaceRecoveryContractV1
        assertEquals(true, policy.validExpectedSha(source))
        assertEquals(true, policy.allowedSource(
            WorkspaceRecoveryContractV1.SourceKind.STAGE_BLOB,
            "data-r41-$source.blob"))
        assertEquals(false, policy.allowedSource(
            WorkspaceRecoveryContractV1.SourceKind.STAGE_BLOB,
            "../data-r41-$source.blob"))
        val stage = policy.evidenceName(
            WorkspaceRecoveryContractV1.SourceKind.STAGE_BLOB,
            "data-r41-$source.blob", source)
        val changedSource = policy.evidenceName(
            WorkspaceRecoveryContractV1.SourceKind.STAGE_BLOB,
            "data-r42-$source.blob", source)
        assertEquals(false, stage == changedSource)
        assertEquals(true, stage.endsWith(".blob"))
        assertThrows(IllegalArgumentException::class.java) {
            policy.evidenceName(
                WorkspaceRecoveryContractV1.SourceKind.HEAD_MARKER,
                "../head-g1-bad.json", source)
        }
        assertEquals(false, policy.AUTHORITY_ACTIVATION_SUPPORTED)
        assertEquals(false, policy.PROVIDER_CAS_GUARANTEED)
    }

    @Test fun pendingAcknowledgementNeedsStableMatchingHeadAndNoOrphan() {
        val sha = ContentContract.sha256("observed head")
        val good = mapOf<String, Any?>(
            "pendingRecovery" to true, "lastErrorCode" to null,
            "headSha256" to sha, "headCurrentSourceRevision" to 12L,
            "fileObservationMatchesHead" to true,
            "orphanStageCount" to 0)
        val policy = WorkspaceRecoveryContractV1
        assertEquals(true, policy.mayAcknowledgePending(good, sha, 12L))
        assertEquals(false, policy.mayAcknowledgePending(good, sha, 13L))
        assertEquals(false, policy.mayAcknowledgePending(
            good + ("orphanStageCount" to 1), sha, 12L))
        assertEquals(false, policy.mayAcknowledgePending(
            good + ("fileObservationMatchesHead" to false), sha, 12L))
        assertEquals(false, policy.mayAcknowledgePending(
            good + ("lastErrorCode" to "HEAD_CHAIN_CONFLICT"), sha, 12L))
        assertEquals(false, policy.mayAcknowledgePending(
            good + ("pendingRecovery" to false), sha, 12L))
    }

    @Test fun workspaceDirectoryAndIdentityContractCoversBatchB() {
        assertEquals(true, WorkspaceFileLedger.logicalRoots.containsAll(
            listOf("Notes", "Articles", "Excerpts", "Tasks", "Calendar",
                "RSS", "Browser", "Config", "AI", "Media", "Backups")))
        assertEquals(true, WorkspaceFileLedger.moduleIds.contains("b05"))
        assertEquals(true, WorkspaceFileLedger.moduleIds.contains("todo"))
        assertEquals(true, WorkspaceFileLedger.moduleIds.contains("browser"))
        assertEquals(true, WorkspaceFileLedger.moduleIds.contains("ai"))
        val id = WorkspaceFileLedger.Target("browser", "site:example.com",
            "Browser/userscripts/example.user.js", 1L, a, "userjs.v1")
        assertEquals(id, id.validate())
    }

}