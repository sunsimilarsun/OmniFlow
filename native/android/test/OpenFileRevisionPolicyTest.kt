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

    private fun historyTarget(revision: Long = 1L) = WorkspaceFileLedger.Target(
        "home", "home-layout", "Config/home-layout.json", revision,
        "a".repeat(64), "home.v1"
    )

    private fun historySegment(startSourceRevision: Long): List<WorkspaceFileLedger.FileRecord> {
        var head: WorkspaceFileLedger.Head? = null
        val rows = mutableListOf<WorkspaceFileLedger.FileRecord>()
        for (local in 1..WorkspaceFileLedger.MAX_VERSIONS) {
            val rev = startSourceRevision + local - 1
            val entry = WorkspaceFileLedger.next(
                historyTarget(rev), head, "b".repeat(64))
            val file = WorkspaceFileLedger.FileRecord(
                WorkspaceFileLedger.headName(entry), WorkspaceFileLedger.encode(entry))
            rows += file
            head = WorkspaceFileLedger.decode(file)
        }
        return rows
    }

    @Test fun orphanRecoveryClassifiesStrictStageBeforeAnyWrite() {
        val target = historyTarget(42)
        val name = WorkspaceFileLedger.stageName(target, "b".repeat(64))
        val candidate = WorkspaceRecoveryPolicy.classify(target, name,
            "b".repeat(64), emptySet(), false, false)
        assertEquals(WorkspaceRecoveryPolicy.Kind.ORPHAN_STAGE, candidate.kind)
        assertEquals(true, WorkspaceRecoveryPolicy.Action.RETRY_STAGE in candidate.actions)
        assertEquals(WorkspaceRecoveryPolicy.Kind.LINKED, WorkspaceRecoveryPolicy.classify(
            target, name, "b".repeat(64), setOf(name), false, false).kind)
        assertEquals(WorkspaceRecoveryPolicy.Kind.HEAD_CONFLICT,
            WorkspaceRecoveryPolicy.classify(target, name, "b".repeat(64),
                emptySet(), true, true).kind)
        assertEquals(WorkspaceRecoveryPolicy.Kind.CONTENT_CHANGED,
            WorkspaceRecoveryPolicy.classify(target, name, "c".repeat(64),
                emptySet(), false, false).kind)
    }

    @Test fun orphanReviewIsCanonicalAppendOnlyEvidenceNotPromotion() {
        val target = historyTarget(42)
        val name = WorkspaceFileLedger.stageName(target, "b".repeat(64))
        val candidate = WorkspaceRecoveryPolicy.classify(target, name,
            "b".repeat(64), emptySet(), false, false)
        val review = WorkspaceRecoveryPolicy.review(target, candidate,
            "c".repeat(64), null, true)
        val body = WorkspaceRecoveryPolicy.encode(review)
        val record = WorkspaceRecoveryPolicy.ReviewFile(
            WorkspaceRecoveryPolicy.name(review), body)
        assertEquals(review, WorkspaceRecoveryPolicy.decode(record))
        assertEquals(true, body.contains("preserve_for_review"))
        assertEquals(false, body.contains("file_primary"))
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceRecoveryPolicy.decode(record.copy(text = body + " "))
        }
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceRecoveryPolicy.decode(record.copy(name = "review-forged.json"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceRecoveryPolicy.review(target, candidate, null, null, false)
        }
    }

    @Test fun orphanPaginationDetectsDuplicatesAndSupportsNextCursor() {
        val names = (0..58).map { "data-r" + (it + 1) + "-" + "b".repeat(64) + ".blob" }
        val first = WorkspaceRecoveryPolicy.page(names, 0)
        assertEquals(WorkspaceRecoveryPolicy.PAGE_SIZE, first.first.size)
        assertEquals(24, first.second)
        val second = WorkspaceRecoveryPolicy.page(names, first.second!!)
        assertEquals(48, second.second)
        val final = WorkspaceRecoveryPolicy.page(names, second.second!!)
        assertEquals(null, final.second)
        assertEquals(11, final.first.size)
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceRecoveryPolicy.page(names + names.first(), 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceRecoveryPolicy.page(names, -1)
        }
    }

    @Test fun historySealKeepsOldV1LimitAndAllowsNextLogicalSegment() {
        val first = historySegment(1)
        val root = WorkspaceHistoryArchive.seal(historyTarget(256), 1L, first, null)
        val rootFile = WorkspaceHistoryArchive.FileRecord(
            WorkspaceHistoryArchive.name(root), WorkspaceHistoryArchive.encode(root))
        val sealed1 = WorkspaceHistoryArchive.decode(rootFile)
        assertEquals(1L, sealed1.seal.segment)
        assertEquals(256L, WorkspaceHistoryArchive.lastGeneration(1))
        assertEquals("b00000000", WorkspaceHistoryArchive.bucket(1))
        assertEquals("p00000002", WorkspaceHistoryArchive.page(2))
        assertEquals(257L, WorkspaceHistoryArchive.firstGeneration(2))
        val nextFirst = WorkspaceFileLedger.next(
            historyTarget(257), null, "b".repeat(64))
        assertEquals(1L, nextFirst.generation) // segment-local, NOT global ID
        val rootLast = WorkspaceFileLedger.decode(first.last())
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceFileLedger.next(historyTarget(257), rootLast, "b".repeat(64))
        }
        val second = historySegment(257)
        val seal2 = WorkspaceHistoryArchive.seal(historyTarget(512), 2L, second, sealed1)
        val file2 = WorkspaceHistoryArchive.FileRecord(
            WorkspaceHistoryArchive.name(seal2), WorkspaceHistoryArchive.encode(seal2))
        val tail = WorkspaceHistoryArchive.resolve(historyTarget(512), listOf(rootFile, file2))
        assertEquals(2L, tail!!.seal.segment)
        assertEquals(512L, WorkspaceHistoryArchive.lastGeneration(2))
        assertEquals(sealed1.sha256, tail.seal.previousSealSha256)
        assertEquals(sealed1.lastHead.sha256, tail.seal.previousHeadSha256)
        assertEquals(256L, tail.lastHead.entry.generation)
    }

    @Test fun historySealRejectsGapsForksCorruptionAndStaleSources() {
        val first = historySegment(1)
        val seal1 = WorkspaceHistoryArchive.seal(historyTarget(256), 1, first, null)
        val root = WorkspaceHistoryArchive.FileRecord(
            WorkspaceHistoryArchive.name(seal1), WorkspaceHistoryArchive.encode(seal1))
        val previous = WorkspaceHistoryArchive.decode(root)
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceHistoryArchive.seal(historyTarget(256), 1, first.take(255), null)
        }
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceHistoryArchive.seal(historyTarget(256), 2, first, previous)
        }
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceHistoryArchive.decode(root.copy(body = root.body + "\n"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceHistoryArchive.resolve(historyTarget(256), listOf(root, root))
        }
        val second = historySegment(257)
        val seal2 = WorkspaceHistoryArchive.seal(historyTarget(512), 2, second, previous)
        val f2 = WorkspaceHistoryArchive.FileRecord(
            WorkspaceHistoryArchive.name(seal2), WorkspaceHistoryArchive.encode(seal2))
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceHistoryArchive.resolve(historyTarget(512), listOf(f2))
        }
        val forged = f2.copy(name = "seal-s00000002-" + "f".repeat(20) + ".json")
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceHistoryArchive.decode(forged)
        }
    }

    @Test fun historySealsCannotCrossOwnerOrLogicalPath() {
        val first = historySegment(1)
        val seal = WorkspaceHistoryArchive.seal(historyTarget(256), 1, first, null)
        val record = WorkspaceHistoryArchive.FileRecord(
            WorkspaceHistoryArchive.name(seal), WorkspaceHistoryArchive.encode(seal))
        val other = WorkspaceFileLedger.Target(
            "home", "another-layout", "Config/home-layout.json", 256,
            "a".repeat(64), "home.v1")
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceHistoryArchive.resolve(other, listOf(record))
        }
    }

}