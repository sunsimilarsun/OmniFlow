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

    private fun historyTarget(revision: Long) = WorkspaceFileLedger.Target(
        "notes", "550e8400-e29b-41d4-a716-446655440000",
        "Notes/note-550e8400-e29b-41d4-a716-446655440000.md",
        revision, a, "note.v2"
    )

    private fun appendHistory(
        revision: Long, previous: WorkspaceFileLedger.Head?
    ): WorkspaceFileLedger.Head {
        val entry = WorkspaceFileLedger.next(historyTarget(revision),
            previous, if (revision % 2L == 0L) a else b)
        return WorkspaceFileLedger.decode(WorkspaceFileLedger.FileRecord(
            WorkspaceFileLedger.headName(entry), WorkspaceFileLedger.encode(entry)))
    }

    @Test fun historyGeneration257ArchivesWithoutDeletingFirst256() {
        var previous: WorkspaceFileLedger.Head? = null
        val original = mutableListOf<WorkspaceFileLedger.FileRecord>()
        for (i in 1L..256L) {
            previous = appendHistory(i, previous)
            original.add(WorkspaceFileLedger.FileRecord(
                previous.fileName, WorkspaceFileLedger.encode(previous.entry)))
        }
        val base = WorkspaceFileLedger.resolve(historyTarget(256), original)
        assertEquals(256L, base!!.entry.generation)
        assertEquals(0, WorkspaceHistorySegments.segment(256L))
        assertEquals(1, WorkspaceHistorySegments.segment(257L))
        assertEquals("page-00000", WorkspaceHistorySegments.pageName(1))
        assertEquals("segment-00000001", WorkspaceHistorySegments.segmentName(1))
        val anchored = WorkspaceHistorySegments.fromParent(
            historyTarget(257), base)
        val anchorFile = WorkspaceHistorySegments.AnchorFile(
            WorkspaceHistorySegments.anchorName(anchored),
            WorkspaceHistorySegments.encode(anchored))
        WorkspaceHistorySegments.verifyAnchor(historyTarget(257),
            base, 1, listOf(anchorFile))
        val next = appendHistory(257L, base)
        val newFile = WorkspaceFileLedger.FileRecord(
            next.fileName, WorkspaceFileLedger.encode(next.entry))
        val resolved = WorkspaceHistorySegments.resolveOverflow(
            historyTarget(257), 1, base, listOf(newFile))
        assertEquals(257L, resolved!!.entry.generation)
        assertEquals(base.sha256, next.entry.parentCommitSha256)
        assertEquals(256, original.size)
        assertEquals(1, listOf(newFile).size)
        assertEquals(original.last().name, base.fileName)
    }

    @Test fun archiveAnchorAndOverflowRejectBrokenParentsAndForks() {
        var previous: WorkspaceFileLedger.Head? = null
        for (i in 1L..256L) previous = appendHistory(i, previous)
        val parent = previous!!
        val target = historyTarget(257)
        val valid = WorkspaceHistorySegments.fromParent(target, parent)
        val record = WorkspaceHistorySegments.AnchorFile(
            WorkspaceHistorySegments.anchorName(valid),
            WorkspaceHistorySegments.encode(valid))
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceHistorySegments.verifyAnchor(target, parent, 1, emptyList())
        }
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceHistorySegments.verifyAnchor(target, parent, 1,
                listOf(record, record))
        }
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceHistorySegments.verifyAnchor(target, parent, 1,
                listOf(record.copy(content = record.content + " ")))
        }
        val head = appendHistory(257L, parent)
        val file = WorkspaceFileLedger.FileRecord(
            head.fileName, WorkspaceFileLedger.encode(head.entry))
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceHistorySegments.resolveOverflow(target, 1, parent,
                listOf(file, file))
        }
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceHistorySegments.resolveOverflow(target, 2, parent,
                listOf(file))
        }
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceHistorySegments.resolveOverflow(target, 1, parent,
                listOf(file.copy(body = file.body + " ")))
        }
    }

    @Test fun archivePagesRemainBoundedAfter256Segments() {
        assertEquals(1L, WorkspaceHistorySegments.firstGeneration(0))
        assertEquals(257L, WorkspaceHistorySegments.firstGeneration(1))
        assertEquals(513L, WorkspaceHistorySegments.firstGeneration(2))
        assertEquals("page-00000", WorkspaceHistorySegments.pageName(256))
        assertEquals("page-00001", WorkspaceHistorySegments.pageName(257))
        assertEquals(257, WorkspaceHistorySegments.parseSegment(
            "segment-00000257", 1))
        assertEquals(null, WorkspaceHistorySegments.parseSegment(
            "segment-00000257", 0))
        assertEquals(null, WorkspaceHistorySegments.parsePage("page-abcde"))
        assertEquals(WorkspaceHistorySegments.MAX_GENERATION,
            WorkspaceHistorySegments.firstGeneration(
                WorkspaceHistorySegments.MAX_SEGMENTS) + 255L)
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceHistorySegments.segment(
                WorkspaceHistorySegments.MAX_GENERATION + 1L)
        }
    }

    @Test fun orphanClassificationNeverAuthorizesDeletionOrImplicitAdoption() {
        val oldHead = appendHistory(1L, null)
        val original = WorkspaceOrphanRecovery.Stage(
            0, oldHead.entry.stageName, "document-A")
        val orphan = WorkspaceOrphanRecovery.Stage(
            0, WorkspaceFileLedger.stageName(historyTarget(3), a), "document-B")
        val bad = WorkspaceOrphanRecovery.Stage(
            0, "data-r4-invalid.blob", "document-C")
        val findings = WorkspaceOrphanRecovery.classify(
            historyTarget(4), listOf(original, orphan, bad),
            listOf(oldHead), pending = false)
        assertEquals(WorkspaceOrphanRecovery.Kind.REFERENCED, findings[0].kind)
        assertEquals(WorkspaceOrphanRecovery.Kind.UNVERIFIED, findings[1].kind)
        assertEquals(WorkspaceOrphanRecovery.Kind.INVALID_NAME, findings[2].kind)
        assertEquals(false, findings.any {
            "delete" in it.actions || "activate" in it.actions
        })
        assertEquals("preserve_copy", findings[1].actions[1])
    }

    @Test fun orphanForkAndExplicitPreservationRemainNonAuthoritative() {
        val one = WorkspaceOrphanRecovery.Stage(
            0, WorkspaceFileLedger.stageName(historyTarget(3), a), "doc-a")
        val two = WorkspaceOrphanRecovery.Stage(
            0, WorkspaceFileLedger.stageName(historyTarget(3), b), "doc-b")
        val findings = WorkspaceOrphanRecovery.classify(historyTarget(3),
            listOf(one, two), emptyList(), pending = true)
        assertEquals(2, findings.count {
            it.kind == WorkspaceOrphanRecovery.Kind.POSSIBLE_FORK })
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceOrphanRecovery.validateCopyRequest(one.name, a, false)
        }
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceOrphanRecovery.validateCopyRequest("../stage", a, true)
        }
        WorkspaceOrphanRecovery.validateCopyRequest(one.name, a, true)
        val copy = WorkspaceOrphanRecovery.preservationReceipt(
            historyTarget(3), a, one.name, unchanged = false)
        assertEquals(false, copy["conflictResolved"])
        assertEquals("legacy_authority", copy["authorityState"])
        assertEquals("preserved-" + a + ".blob",
            WorkspaceOrphanRecovery.preservedName(a))
    }

    @Test fun frozenV1WireContractProtectsDomainRootsAndCutoverGate() {
        assertEquals("omniflow.workspace-port.v1", WorkspacePortV1.VERSION)
        assertEquals(15, WorkspacePortV1.moduleRoots.size)
        assertEquals(WorkspaceFileLedger.moduleIds, WorkspacePortV1.moduleRoots.keys)
        assertEquals(true, WorkspacePortV1.methods.contains(
            "workspaceRepairArchiveAnchor"))
        assertEquals(true, WorkspacePortV1.failureCodes.contains(
            "ARCHIVE_PARENT_CONFLICT"))
        WorkspacePortV1.checkVersion(WorkspacePortV1.VERSION)
        WorkspacePortV1.checkVersion(null) // Existing compatibility-only clients.
        assertThrows(DocumentsFailure::class.java) {
            WorkspacePortV1.checkVersion("omniflow.workspace-port.v2")
        }
        val decorated = WorkspacePortV1.decorate(
            mapOf("state" to "observed_head", "authorityActivated" to true))
        assertEquals(false, decorated["authorityActivated"])
        assertEquals(false, decorated["providerCasGuaranteed"])
        assertEquals(WorkspacePortV1.VERSION, decorated["contractVersion"])
    }

}