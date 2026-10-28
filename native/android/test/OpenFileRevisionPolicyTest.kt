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


    @Test fun historySegment257Preserves256ParentsAndSeals() {
        val id = "550e8400-e29b-41d4-a716-446655440000"
        val base = WorkspaceFileLedger.Target("b05", id,
            "Notes/note-" + id + ".md", 1L, a, "note.v2")
        var parent: WorkspaceFileLedger.Head? = null
        val heads = mutableListOf<WorkspaceFileLedger.Head>()
        for (revision in 1L..256L) {
            val target = base.copy(sourceRevision = revision)
            val next = WorkspaceFileLedger.next(target, parent, a)
            val file = WorkspaceFileLedger.FileRecord(
                WorkspaceFileLedger.headName(next),
                WorkspaceFileLedger.encode(next))
            parent = WorkspaceFileLedger.decode(file)
            heads.add(parent)
        }
        val last = parent ?: throw AssertionError("missing predecessor")
        assertEquals(256L, last.entry.generation)
        val seal = WorkspaceHistoryArchive.make(base, 1L, heads, null)
        val record = WorkspaceHistoryArchive.FileRecord(
            WorkspaceHistoryArchive.sealName(seal),
            WorkspaceHistoryArchive.encode(seal))
        val checked = WorkspaceHistoryArchive.verify(base, 1L,
            heads, null, record)
        assertEquals(last.sha256, checked.data.lastCommitSha256)
        assertEquals(1L, WorkspaceHistoryArchive.segmentFor(256))
        assertEquals(2L, WorkspaceHistoryArchive.segmentFor(257))
        assertEquals("g-00000001", WorkspaceHistoryArchive.groupName(2))
        assertEquals("s-0000000002", WorkspaceHistoryArchive.segmentName(2))
        val version257 = base.copy(sourceRevision = 257L, sourceHash = b)
        val successor = WorkspaceFileLedger.next(version257, last, b)
        val segment2 = WorkspaceFileLedger.FileRecord(
            WorkspaceFileLedger.headName(successor),
            WorkspaceFileLedger.encode(successor))
        assertEquals(last.sha256, successor.parentCommitSha256)
        assertEquals(257L, WorkspaceFileLedger.resolve(base,
            listOf(segment2), last)!!.entry.generation)
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceFileLedger.resolve(base, listOf(segment2))
        }
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceFileLedger.resolve(base, listOf(segment2, segment2), last)
        }
    }

    @Test fun sealedHistoryRejectsTamperingAndUnsealedSegments() {
        val id = "550e8400-e29b-41d4-a716-446655440000"
        val base = WorkspaceFileLedger.Target("b05", id,
            "Notes/note-" + id + ".md", 1L, a, "note.v2")
        val heads = mutableListOf<WorkspaceFileLedger.Head>()
        var parent: WorkspaceFileLedger.Head? = null
        for (revision in 1L..256L) {
            val next = WorkspaceFileLedger.next(base.copy(
                sourceRevision = revision), parent, b)
            val file = WorkspaceFileLedger.FileRecord(
                WorkspaceFileLedger.headName(next), WorkspaceFileLedger.encode(next))
            parent = WorkspaceFileLedger.decode(file)
            heads.add(parent)
        }
        val seal = WorkspaceHistoryArchive.make(base, 1L, heads, null)
        val valid = WorkspaceHistoryArchive.FileRecord(
            WorkspaceHistoryArchive.sealName(seal),
            WorkspaceHistoryArchive.encode(seal))
        val modified = valid.copy(body = valid.body.replaceFirst(
            seal.firstCommitSha256, a))
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceHistoryArchive.decode(modified)
        }
        val wrongName = valid.copy(name = "seal-s1-g256-" + "0".repeat(20) + ".json")
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceHistoryArchive.decode(wrongName)
        }
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceHistoryArchive.make(base, 1, heads.dropLast(1), null)
        }
    }

    @Test fun recoveryEvidenceIsCanonicalAndBoundToOriginalHash() {
        val id = "550e8400-e29b-41d4-a716-446655440000"
        val target = WorkspaceFileLedger.Target("b05", id,
            "Notes/note-" + id + ".md", 1L, a, "note.v2")
        val entry = WorkspaceRecoveryEvidence.Entry(
            target.idHash, "orphan_stage", "data-r1-" + b + ".blob",
            b, null)
        val text = WorkspaceRecoveryEvidence.encode(entry)
        val fileName = WorkspaceRecoveryEvidence.name(entry)
        assertEquals(entry, WorkspaceRecoveryEvidence.decode(fileName, text))
        assertEquals(64, entry.observedSha256.length)
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceRecoveryEvidence.decode(fileName, text + " ")
        }
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceRecoveryEvidence.decode("evidence-fake.json", text)
        }
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceRecoveryEvidence.encode(entry.copy(
                originalFileName = "../secrets.txt"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceRecoveryEvidence.encode(entry.copy(
                sourceKind = "auto_delete"))
        }
    }

}