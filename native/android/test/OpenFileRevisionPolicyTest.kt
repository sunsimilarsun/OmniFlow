package dev.omniflow.omniflow.content

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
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

    @Test fun workspaceArchiveAcross257And513GenerationsWithoutHistoryDeletion() {
        val id = "550e8400-e29b-41d4-a716-446655440000"
        fun target(n: Int) = WorkspaceFileLedger.Target(
            "b05", id, "Notes/note-$id.md", n.toLong(),
            ContentContract.sha256("source:$n"), "note.v2"
        )
        fun buildEpoch(from: Int, to: Int): WorkspaceFileLedger.Head {
            var previous: WorkspaceFileLedger.Head? = null
            for (index in from..to) {
                val t = target(index)
                val entry = WorkspaceFileLedger.next(
                    t, previous, ContentContract.sha256("bytes:$index"))
                previous = WorkspaceFileLedger.decode(
                    WorkspaceFileLedger.FileRecord(
                        WorkspaceFileLedger.headName(entry),
                        WorkspaceFileLedger.encode(entry)))
            }
            return previous!!
        }
        val e1 = buildEpoch(1, 256)
        assertEquals(256L, e1.entry.generation)
        val a2 = WorkspaceFileEpochs.fromPrevious(target(256), 2, e1)
        val f2 = WorkspaceFileEpochs.AnchorFile(
            WorkspaceFileEpochs.anchorName(a2),
            WorkspaceFileEpochs.encode(a2))
        assertEquals(a2, WorkspaceFileEpochs.decode(f2))
        assertEquals(a2, WorkspaceFileEpochs.verify(target(256), 2, e1, listOf(f2)))
        val firstOfSecond = WorkspaceFileLedger.next(
            target(257), null, ContentContract.sha256("bytes:257"))
        assertEquals(1L, firstOfSecond.generation)
        assertEquals(257L, WorkspaceFileEpochs.globalGeneration(2, 1))
        val e2 = buildEpoch(257, 512)
        assertEquals(256L, e2.entry.generation)
        val a3 = WorkspaceFileEpochs.fromPrevious(target(512), 3, e2)
        assertEquals(a3, WorkspaceFileEpochs.verify(target(512), 3, e2,
            listOf(WorkspaceFileEpochs.AnchorFile(
                WorkspaceFileEpochs.anchorName(a3),
                WorkspaceFileEpochs.encode(a3)))))
        assertEquals(513L, WorkspaceFileEpochs.globalGeneration(3, 1))
        assertEquals(131072L, WorkspaceFileEpochs.globalGeneration(512, 256))
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceFileEpochs.epochDir(513)
        }
    }

    @Test fun workspaceArchiveRejectsForgedAnchorForksAndIncompletePredecessors() {
        val id = "550e8400-e29b-41d4-a716-446655440000"
        val t = WorkspaceFileLedger.Target(
            "b05", id, "Notes/note-$id.md", 256L, a, "note.v2")
        val fullEntry = WorkspaceFileLedger.Entry(
            "b05", id, "Notes/note-$id.md", "note.v2", 256L,
            256L, a, WorkspaceFileLedger.stageName(t, b), b, a)
        val full = WorkspaceFileLedger.Head(
            fullEntry, "c".repeat(64), "head-g256-fake.json")
        val expected = WorkspaceFileEpochs.fromPrevious(t, 2, full)
        val file = WorkspaceFileEpochs.AnchorFile(
            WorkspaceFileEpochs.anchorName(expected),
            WorkspaceFileEpochs.encode(expected))
        assertEquals(expected, WorkspaceFileEpochs.verify(t, 2, full, listOf(file)))
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceFileEpochs.verify(t, 2, full, listOf(file, file))
        }
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceFileEpochs.verify(t, 2, full, emptyList())
        }
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceFileEpochs.decode(file.copy(body = file.body + " "))
        }
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceFileEpochs.verify(t, 3, full, listOf(file))
        }
        val partial = full.copy(entry = full.entry.copy(generation = 255L))
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceFileEpochs.fromPrevious(t, 2, partial)
        }
        assertEquals(null, WorkspaceFileEpochs.parseEpochDir("e000001"))
        assertEquals(null, WorkspaceFileEpochs.parseEpochDir("e000002-extra"))
        assertEquals(null, WorkspaceFileEpochs.parseEpochDir("e000513"))
    }

    @Test fun workspaceArchivePagingDetectsConcurrentNewEpochs() {
        val first = WorkspaceFileEpochs.Summary(1, 256, a, true, 256, 0)
        val second = WorkspaceFileEpochs.Summary(2, 7, b, false, 8, 1)
        val source = listOf(first, second)
        val firstPage = WorkspaceFileEpochs.page(source, null, 1)
        assertEquals(2, firstPage.totalSegments)
        assertEquals(263, firstPage.totalCommittedVersions)
        assertEquals(listOf(first), firstPage.items)
        val next = WorkspaceFileEpochs.page(source, firstPage.nextCursor, 1)
        assertEquals(listOf(second), next.items)
        assertEquals(null, next.nextCursor)
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceFileEpochs.page(source + WorkspaceFileEpochs.Summary(
                3, 0, null, false, 0, 0), firstPage.nextCursor, 1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceFileEpochs.page(source, null, 21)
        }
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceFileEpochs.page(listOf(first.copy(committedVersions = 255)),
                null, 10)
            // A sealed segment must contain precisely 256 linked markers.
        }
    }

    @Test fun workspaceRecoveryRejectsPathTraversalAndFalsePromotion() {
        val hash = "c".repeat(64)
        val good = WorkspaceFileRecoveryPolicy.preservationName(hash)
        assertEquals("preserved-$hash.blob", good)
        assertEquals(WorkspaceFileRecoveryPolicy.Kind.STABLE,
            WorkspaceFileRecoveryPolicy.kind("stable"))
        assertEquals(null, WorkspaceFileRecoveryPolicy.requireSourceName(
            WorkspaceFileRecoveryPolicy.Kind.STABLE, null))
        assertEquals("data-r1-$hash.blob",
            WorkspaceFileRecoveryPolicy.requireSourceName(
                WorkspaceFileRecoveryPolicy.Kind.ENTITY_ARTIFACT,
                "data-r1-$hash.blob"))
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceFileRecoveryPolicy.requireSourceName(
                WorkspaceFileRecoveryPolicy.Kind.ENTITY_ARTIFACT,
                "../escape")
        }
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceFileRecoveryPolicy.requireSourceName(
                WorkspaceFileRecoveryPolicy.Kind.STABLE, "anything.md")
        }
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceFileRecoveryPolicy.preservationName("short")
        }
        assertEquals(null, WorkspaceFileEpochs.parseStageName(
            "data-r1-" + "b".repeat(12) + ".blob"))
        assertEquals(false, WorkspaceFileRecoveryPolicy.canOfferRestore(
            true, hash, true, false))
        assertEquals(false, WorkspaceFileRecoveryPolicy.canOfferRestore(
            false, hash, true, true))
        assertEquals(true, WorkspaceFileRecoveryPolicy.canOfferRestore(
            false, hash, true, false))
    }

    @Test fun workspacePortV1EnvelopeCannotAdvertiseUnverifiedAuthority() {
        val draft = WorkspaceStorageContractV1.envelope(
            mapOf("authorityState" to "staged", "state" to "observed_head"))
        assertEquals(1, draft["protocolVersion"])
        assertEquals(false, draft["authorityActivated"])
        assertEquals(false, draft["providerCasGuaranteed"])
        assertEquals("omniflow.workspace-port.v1", draft["protocolFormat"])
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceStorageContractV1.envelope(
                mapOf("authorityState" to "file_primary"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceStorageContractV1.envelope(
                mapOf("authorityActivated" to true))
        }
        assertEquals(13, WorkspaceStorageContractV1.methods.size)
        assertEquals(true, WorkspaceStorageContractV1.methods.contains(
            "workspaceReadHistoricalVersion"))
        assertEquals(true, WorkspaceStorageContractV1.targetKeys.containsAll(
            listOf("module", "nativeId", "sourceRevision", "sourceHash",
                "logicalPath", "formatVersion")))
        assertEquals("permission",
            WorkspaceStorageContractV1.errorDetail("PERMISSION_REVOKED")["errorGroup"])
        assertEquals(false,
            WorkspaceStorageContractV1.errorDetail("WRITE_UNCERTAIN")["retryAutomatically"])
        assertEquals(true,
            WorkspaceStorageContractV1.errorDetail("WRITE_UNCERTAIN")["preserveOriginalFiles"])
        assertEquals("stage",
            WorkspaceFileRecoveryPolicy.dismissiblePendingKind("stage"))
        assertEquals("evidence",
            WorkspaceFileRecoveryPolicy.dismissiblePendingKind("evidence"))
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceFileRecoveryPolicy.dismissiblePendingKind("archive")
        }
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceFileRecoveryPolicy.dismissiblePendingKind("commit")
        }
    }


    @Test fun externalReviewClassifiesHashBasedChangesWithoutClaimingThreeWayMerge() {
        val id = "550e8400-e29b-41d4-a716-446655440000"
        val base = "旧文件".toByteArray(Charsets.UTF_8)
        val external = "外部编辑\n未知字段: keep\n".toByteArray(Charsets.UTF_8)
        val original = WorkspaceGroupProtocol.bytesSha256(base)
        val observed = WorkspaceGroupProtocol.bytesSha256(external)
        fun inspect(room: String, revision: Long) = ExternalNoteImportPolicy.inspect(
            id, original, observed, external, observed, room, revision, 1L)
        val changed = inspect("旧文件", 1L)
        assertEquals(ExternalNoteImportPolicy.State.EXTERNAL_ONLY_CHANGED, changed.state)
        assertTrue(changed.canImportNewCopy)
        assertFalse(changed.canOverwriteOriginal)
        assertFalse(changed.hasThreeWayMergeProof)
        assertEquals("外部编辑\n未知字段: keep\n", changed.body)
        val both = inspect("数据库的新内容", 2L)
        assertEquals(ExternalNoteImportPolicy.State.BOTH_CHANGED, both.state)
        assertTrue(both.needsReview)
        assertFalse(both.providerCasGuaranteed)
        assertEquals(ExternalNoteImportPolicy.State.SAME_CONTENT_AS_ROOM,
            inspect("外部编辑\n未知字段: keep\n", 2L).state)
    }

    @Test fun externalReviewRejectsStaleSnapshotAndUntrustedIdentity() {
        val id = "550e8400-e29b-41d4-a716-446655440000"
        val current = "正文".toByteArray(Charsets.UTF_8)
        val hash = WorkspaceGroupProtocol.bytesSha256(current)
        val base = "a".repeat(64)
        assertEquals("EXTERNAL_SNAPSHOT_CHANGED",
            assertThrows(IllegalArgumentException::class.java) {
                ExternalNoteImportPolicy.inspect(id, base, hash, "变更".toByteArray(),
                    hash, "正文", 1L, 1L)
            }.message)
        assertEquals("EXTERNAL_SOURCE_DRIFT",
            assertThrows(IllegalArgumentException::class.java) {
                ExternalNoteImportPolicy.inspect(id, base, hash, current,
                    "b".repeat(64), "正文", 1L, 1L)
            }.message)
        assertThrows(Exception::class.java) {
            ExternalNoteImportPolicy.inspect("../other", base, hash, current,
                hash, "正文", 1L, 1L)
        }
    }

    @Test fun invalidUtf8AndControlCharactersRemainRawOnlyAndUnimportable() {
        val id = "550e8400-e29b-41d4-a716-446655440000"
        for (payload in listOf(byteArrayOf(0xc3.toByte(), 0x28), "ok\u0000bad".toByteArray())) {
            val hash = WorkspaceGroupProtocol.bytesSha256(payload)
            val review = ExternalNoteImportPolicy.inspect(id, "a".repeat(64), hash,
                payload, hash, "原文", 1L, 1L)
            assertEquals(ExternalNoteImportPolicy.State.RAW_ONLY, review.state)
            assertFalse(review.canImportNewCopy)
        }
    }


    @Test fun baselineProofIsCanonicalAndBindsExactBytesAndOriginalRevision() {
        val id = "550e8400-e29b-41d4-a716-446655440000"
        val raw = "基准第一行\r\nsecond\n".toByteArray(Charsets.UTF_8)
        val hash = WorkspaceGroupProtocol.bytesSha256(raw)
        val proof = ExternalNoteBaselinePolicy.Proof(id, 2L, hash, raw.size, "c".repeat(64))
        val encoded = ExternalNoteBaselinePolicy.encode(proof)
        assertEquals(proof, ExternalNoteBaselinePolicy.decode(encoded))
        assertEquals(proof, ExternalNoteBaselinePolicy.verify(id, 2, hash, raw, encoded))
        assertEquals("note-$id-base-$hash.md", ExternalNoteBaselinePolicy.baseName(id, hash))
        assertEquals("note-$id-base-$hash.json", ExternalNoteBaselinePolicy.proofName(id, hash))
        assertThrows(IllegalArgumentException::class.java) {
            ExternalNoteBaselinePolicy.verify(id, 3, hash, raw, encoded)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ExternalNoteBaselinePolicy.verify(id, 2, hash, raw + byteArrayOf(0), encoded)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ExternalNoteBaselinePolicy.decode(encoded.replace("\"exportedRevision\":2,", "\"exportedRevision\":02,"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            ExternalNoteBaselinePolicy.decode(encoded.replace("\"byteLength\":", "\"extra\":0,\"byteLength\":"))
        }
    }

    @Test fun humanDiffCanShowInsertionsAndDeletionsWithoutFalseMergeApproval() {
        val base = "A\nB\nC"
        val room = "A\nRoom\nB\nC"
        val external = "A\nC"
        val roomChanges = ExternalNoteThreeWayDiff.between(base, room)
        val externalChanges = ExternalNoteThreeWayDiff.between(base, external)
        assertEquals(true, roomChanges.complete)
        assertEquals(true, externalChanges.complete)
        assertEquals(listOf("Room"), roomChanges.hunks.single().added)
        assertEquals(listOf("B"), externalChanges.hunks.single().removed)
        assertEquals(false, ExternalNoteThreeWayDiff.between("x\n".repeat(120),
            "y\n".repeat(120)).complete)
    }


    @Test fun safeYamlFrontmatterOnlyAcceptsExplicitFieldsAndPreservesProtectedMetadata() {
        val id = "550e8400-e29b-41d4-a716-446655440000"
        val raw = "---\ntitle: \"新标题\"\ntags: [\"数学\", \"重点\"]\n" +
            "body_format: \"markdown\"\nsource_links: [{\"owner\":\"untrusted\"}]\n" +
            "unknown_field: \"keep exactly\"\n---\n正文\n"
        val parsed = ExternalNoteSafeFrontmatter.inspect(id, raw)
        assertEquals(ExternalNoteSafeFrontmatter.State.PARTIAL, parsed.state)
        assertEquals("新标题", parsed.title)
        assertEquals(listOf("数学", "重点"), parsed.tags)
        assertEquals(listOf("source_links"), parsed.protectedKeys)
        assertEquals(listOf("unknown_field"), parsed.unknownKeys)
        assertEquals(true, parsed.canUseSafeFields)
        assertEquals(false, parsed.sourceOrRelationTrusted)
        assertEquals(true, parsed.rawTextPreserved)
        val other = ExternalNoteSafeFrontmatter.inspect(id,
            "---\nid: \"550e8400-e29b-41d4-a716-446655440001\"\ntitle: \"恶意标题\"\n---\n正文")
        assertEquals(true, other.identityConflict)
        assertEquals(false, other.canUseSafeFields)
        assertEquals(listOf("id"), other.protectedKeys)
    }

    @Test fun yamlDuplicatesMalformedListsAndComplexYamlDoNotBecomeTrustedFields() {
        val id = "550e8400-e29b-41d4-a716-446655440000"
        val invalid = listOf(
            "---\ntitle: \"甲\"\ntitle: \"乙\"\n---\n正文",
            "---\ntags: [\"正确\", {\"evil\":true}]\n---\n正文",
            "---\ntitle: | \n  unexpected\n---\n正文",
            "---\ntitle: \"\\uD800\"\n---\n正文",
            "---\nbody_format: \"plain\"\n---\n正文",
            "---\ntags: [\"ok\",]\n---\n正文",
            "---\ntags: [\"Math\", \"math\"]\n---\n正文",
            "---\ntags: [\"Ａ\", \"A\"]\n---\n正文"
        )
        invalid.forEach { text ->
            val review = ExternalNoteSafeFrontmatter.inspect(id, text)
            assertEquals(ExternalNoteSafeFrontmatter.State.UNSUPPORTED, review.state)
            assertEquals(false, review.canUseSafeFields)
        }
        assertEquals(ExternalNoteSafeFrontmatter.State.NONE,
            ExternalNoteSafeFrontmatter.inspect(id, "# plain markdown").state)
    }

    @Test fun manualLineChoicesAreExactAndNeverAuthorizeAutomaticMerge() {
        val base = "标题\n一行\n二行\n结尾"
        val room = "标题\nRoom改动\n二行\n结尾"
        val external = "标题\n一行\n外部改动\n结尾"
        val plan = ExternalNoteManualMerge.plan(base, room, external)
        assertEquals(true, plan.eligible)
        assertEquals(listOf(1, 2), plan.lines.map { it.index })
        assertEquals(false, ExternalNoteManualMerge.wire(plan)["canAutoMerge"])
        assertEquals("标题\nRoom改动\n外部改动\n结尾",
            ExternalNoteManualMerge.apply(base, room, external,
                listOf("ROOM", "EXTERNAL")))
        assertEquals("标题\n一行\n二行\n结尾",
            ExternalNoteManualMerge.apply(base, room, external,
                listOf("BASE", "BASE")))
        assertEquals("EXTERNAL_MERGE_CHOICE_COUNT",
            assertThrows(IllegalArgumentException::class.java) {
                ExternalNoteManualMerge.apply(base, room, external, listOf("ROOM"))
            }.message)
        assertEquals("EXTERNAL_MERGE_CHOICE_INVALID",
            assertThrows(IllegalArgumentException::class.java) {
                ExternalNoteManualMerge.apply(base, room, external,
                    listOf("ROOM", "AUTO"))
            }.message)
    }

    @Test fun structuralOrTooLargeChangesFailClosedWithoutDroppingLines() {
        val base = "A\nB\nC"
        val room = "A\nB\nC"
        val external = "A\ninserted\nB\nC"
        assertEquals("LINE_INSERT_OR_DELETE",
            ExternalNoteManualMerge.plan(base, room, external).reason)
        assertEquals(false, ExternalNoteManualMerge.plan(base, room, external).eligible)
        assertThrows(IllegalArgumentException::class.java) {
            ExternalNoteManualMerge.apply(base, room, external, listOf("EXTERNAL"))
        }
        assertEquals("TOO_MANY_LINES",
            ExternalNoteManualMerge.plan("a\n".repeat(81),
                "b\n".repeat(81), "c\n".repeat(81)).reason)
        assertEquals("NO_TRUSTED_BASE",
            ExternalNoteManualMerge.plan(null, "room", "external").reason)
    }


    @Test fun boundedManualHunksHandleInsertionsAndDeletionsWithExplicitWholeRegionChoices() {
        val base = "HEAD\nA\nMIDDLE\nC\nTAIL"
        val room = "HEAD\nroom-extra\nA\nMIDDLE\nC\nTAIL"
        val external = "HEAD\nA\nMIDDLE\nTAIL"
        val plan = ExternalNoteManualHunkMerge.plan(base, room, external)
        assertEquals(true, plan.eligible)
        assertEquals(2, plan.hunks.size)
        assertEquals(4, plan.commonAnchors)
        assertEquals(listOf("room-extra"), plan.hunks[0].room)
        assertEquals(emptyList<String>(), plan.hunks[0].base)
        assertEquals(listOf("C"), plan.hunks[1].base)
        assertEquals(emptyList<String>(), plan.hunks[1].external)
        assertEquals("HEAD\nroom-extra\nA\nMIDDLE\nTAIL",
            ExternalNoteManualHunkMerge.apply(base, room, external,
                listOf("ROOM", "EXTERNAL")))
        assertEquals(base, ExternalNoteManualHunkMerge.apply(base, room, external,
            listOf("BASE", "BASE")))
        val wire = ExternalNoteManualHunkMerge.wire(plan)
        assertEquals(false, wire["canAutoMerge"])
        assertEquals(false, wire["canOverwriteOriginal"])
        assertEquals(true, wire["requiresEverySelection"])
        assertEquals("omniflow.external-manual-hunk-merge.v1", wire["format"])
    }

    @Test fun hunkMergeNeverDropsDuplicateOrMovedLinesThroughGuessedAnchors() {
        val base = "repeat\nSTART\nrepeat\nEND"
        val room = "repeat\nSTART\ninsert\nrepeat\nEND"
        val external = "repeat\nSTART\nEND"
        val plan = ExternalNoteManualHunkMerge.plan(base, room, external)
        assertEquals(true, plan.eligible)
        assertEquals(2, plan.commonAnchors)
        assertEquals("repeat\nSTART\ninsert\nrepeat\nEND",
            ExternalNoteManualHunkMerge.apply(base, room, external,
                List(plan.hunks.size) { "ROOM" }))
        assertEquals("repeat\nSTART\nEND",
            ExternalNoteManualHunkMerge.apply(base, room, external,
                List(plan.hunks.size) { "EXTERNAL" }))
    }

    @Test fun hunkChoicesAreCompleteAndRejectUnsafeOverlongOrAmbiguousEdits() {
        val base = "A\nB\nC"
        val room = "A\nextra\nB\nC"
        val external = "A\nC"
        assertEquals("EXTERNAL_HUNK_CHOICE_COUNT",
            assertThrows(IllegalArgumentException::class.java) {
                ExternalNoteManualHunkMerge.apply(base, room, external, emptyList())
            }.message)
        assertEquals("EXTERNAL_HUNK_CHOICE_INVALID",
            assertThrows(IllegalArgumentException::class.java) {
                ExternalNoteManualHunkMerge.apply(base, room, external, listOf("AUTO", "BASE"))
            }.message)
        assertEquals("NO_TRUSTED_BASE",
            ExternalNoteManualHunkMerge.plan(null, room, external).reason)
        assertEquals("HUNK_TOO_LARGE",
            ExternalNoteManualHunkMerge.plan("original\n".repeat(46),
                "room\n".repeat(46), "external\n".repeat(46)).reason)
        assertEquals("TOO_MANY_LINES",
            ExternalNoteManualHunkMerge.plan("original\n".repeat(165),
                "room\n".repeat(165), "external\n".repeat(165)).reason)
        assertEquals("UNCHANGED",
            ExternalNoteManualHunkMerge.plan(base, base, base).reason)
    }

    @Test fun hunkComposerPreservesTrailingNewlinesAndCrLfWithoutNormalizing() {
        val base = "H\r\nA\r\nT\r\n"
        val room = "H\r\nA\r\ninsert\r\nT\r\n"
        val external = "H\r\nT\r\n"
        val plan = ExternalNoteManualHunkMerge.plan(base, room, external)
        assertEquals(true, plan.eligible)
        assertEquals(room, ExternalNoteManualHunkMerge.apply(base, room, external,
            List(plan.hunks.size) { "ROOM" }))
        assertEquals(external, ExternalNoteManualHunkMerge.apply(base, room, external,
            List(plan.hunks.size) { "EXTERNAL" }))
    }


    @Test fun deterministicHunkPropertyCasesPreserveWholeChosenSourcesWithoutLoss() {
        val random = java.util.Random(20261028L)
        fun change(original: List<String>): String {
            val out = original.toMutableList()
            repeat(random.nextInt(4)) {
                when (random.nextInt(3)) {
                    0 -> out.add(random.nextInt(out.size + 1), "insert-${random.nextInt(20)}")
                    1 -> if (out.size > 1) out.removeAt(random.nextInt(out.size))
                    else -> out[random.nextInt(out.size)] = "replace-${random.nextInt(20)}"
                }
            }
            return out.joinToString("\n")
        }
        var eligible = 0
        repeat(150) { case ->
            val rows = List(3 + random.nextInt(12)) {
                if (random.nextInt(6) == 0) "repeated"
                else "line-${random.nextInt(20)}"
            }
            val original = rows.joinToString("\n")
            val room = change(rows)
            val external = change(rows)
            val plan = ExternalNoteManualHunkMerge.plan(original, room, external)
            if (plan.eligible) {
                eligible++
                fun all(choice: String) = List(plan.hunks.size) { choice }
                assertEquals("original case $case", original,
                    ExternalNoteManualHunkMerge.apply(original, room, external, all("BASE")))
                assertEquals("room case $case", room,
                    ExternalNoteManualHunkMerge.apply(original, room, external, all("ROOM")))
                assertEquals("external case $case", external,
                    ExternalNoteManualHunkMerge.apply(original, room, external, all("EXTERNAL")))
                assertEquals(false, ExternalNoteManualHunkMerge.wire(plan)["canAutoMerge"])
            }
        }
        assertEquals(true, eligible > 100)
    }


    @Test fun externalSnapshotHistoryPagesAll41WithoutRemovingOldNames() {
        val id = "550e8400-e29b-41d4-a716-446655440000"
        val names = (0 until 41).map { index ->
            OpenStableFileRecoveryPolicy.snapshotName(id, "markdown",
                index.toString(16).padStart(64, '0'))
        }
        val first = ExternalSnapshotHistoryPolicy.page(id, names, null, 16)
        assertEquals(16, first.names.size)
        assertEquals(41, first.total)
        assertEquals(true, first.hasMore)
        val second = ExternalSnapshotHistoryPolicy.page(id, names, first.nextCursor, 16)
        assertEquals(16, second.names.size)
        assertEquals(true, second.hasMore)
        val final = ExternalSnapshotHistoryPolicy.page(id, names, second.nextCursor, 16)
        assertEquals(9, final.names.size)
        assertEquals(false, final.hasMore)
        assertEquals(null, final.nextCursor)
        assertEquals(names.toSet(), (first.names + second.names + final.names).toSet())
        assertEquals(names.size, (first.names + second.names + final.names).distinct().size)
    }

    @Test fun snapshotHistoryCursorInvalidatesOnRenameInsertAndMalformedDuplicates() {
        val id = "550e8400-e29b-41d4-a716-446655440000"
        val names = (0 until 18).map { index ->
            OpenStableFileRecoveryPolicy.snapshotName(id, "markdown",
                index.toString(16).padStart(64, '0'))
        }
        val first = ExternalSnapshotHistoryPolicy.page(id, names, null, 16)
        assertEquals("SNAPSHOT_HISTORY_CHANGED",
            assertThrows(IllegalArgumentException::class.java) {
                ExternalSnapshotHistoryPolicy.page(id, names.drop(1), first.nextCursor, 16)
            }.message)
        assertEquals("SNAPSHOT_HISTORY_CHANGED",
            assertThrows(IllegalArgumentException::class.java) {
                ExternalSnapshotHistoryPolicy.page(id,
                    names + OpenStableFileRecoveryPolicy.snapshotName(id, "markdown",
                        "f".repeat(64)), first.nextCursor, 16)
            }.message)
        assertEquals("SNAPSHOT_CURSOR_INVALID",
            assertThrows(IllegalArgumentException::class.java) {
                ExternalSnapshotHistoryPolicy.page(id, names, "not-a-cursor", 16)
            }.message)
        assertEquals("SNAPSHOT_HISTORY_DUPLICATE",
            assertThrows(IllegalArgumentException::class.java) {
                ExternalSnapshotHistoryPolicy.page(id, names + names.first(), null, 16)
            }.message)
        assertEquals("SNAPSHOT_HISTORY_LIMIT",
            assertThrows(IllegalArgumentException::class.java) {
                ExternalSnapshotHistoryPolicy.page(id, names, null, 17)
            }.message)
        assertEquals(ExternalSnapshotHistoryPolicy.FORMAT,
            "omniflow.external-snapshot-history.v1")
    }

    @Test fun isolatedCorruptEvidenceHasFullHashesAndSupportsZeroBytes() {
        val id = "550e8400-e29b-41d4-a716-446655440000"
        val expected = "a".repeat(64)
        val empty = ContentContract.sha256("")
        val where = ExternalSnapshotHistoryPolicy.folderParts(id, expected)
        assertEquals(listOf("ExternalRecovery", id, expected), where)
        val damaged = ExternalSnapshotHistoryPolicy.Evidence(
            ExternalSnapshotHistoryPolicy.Kind.DAMAGED, id, expected, empty, 0)
        val proof = ExternalSnapshotHistoryPolicy.proof(damaged)
        assertEquals(true, proof.contains("\"byteLength\":0"))
        assertEquals(true, proof.contains(empty))
        assertEquals("damaged-$empty.bin",
            ExternalSnapshotHistoryPolicy.contentName(
                ExternalSnapshotHistoryPolicy.Kind.DAMAGED, empty))
        assertEquals("damaged-$empty.json",
            ExternalSnapshotHistoryPolicy.receiptName(
                ExternalSnapshotHistoryPolicy.Kind.DAMAGED, empty))
        val repaired = ExternalSnapshotHistoryPolicy.Evidence(
            ExternalSnapshotHistoryPolicy.Kind.RECONSTRUCTED, id, expected, expected, 40)
        assertEquals(true, ExternalSnapshotHistoryPolicy.proof(repaired)
            .contains("\"kind\":\"reconstructed\""))
        assertEquals("reconstructed-$expected.md",
            ExternalSnapshotHistoryPolicy.contentName(
                ExternalSnapshotHistoryPolicy.Kind.RECONSTRUCTED, expected))
        assertEquals("SNAPSHOT_EVIDENCE_NOT_DAMAGED",
            assertThrows(IllegalArgumentException::class.java) {
                ExternalSnapshotHistoryPolicy.proof(damaged.copy(observedSha256 = expected))
            }.message)
        assertEquals("SNAPSHOT_EVIDENCE_RECOVERY_MISMATCH",
            assertThrows(IllegalArgumentException::class.java) {
                ExternalSnapshotHistoryPolicy.proof(repaired.copy(observedSha256 = empty))
            }.message)
    }


    @Test fun exactShaReplicaProofIsDistinctFromOldBaselineAndDamagedEvidence() {
        val id = "550e8400-e29b-41d4-a716-446655440000"
        val expected = "a".repeat(64)
        val mismatched = "b".repeat(64)
        val replica = ExternalSnapshotHistoryPolicy.Evidence(
            ExternalSnapshotHistoryPolicy.Kind.REPLICA, id, expected, expected, 15)
        assertEquals("replica-$expected.md",
            ExternalSnapshotHistoryPolicy.contentName(
                ExternalSnapshotHistoryPolicy.Kind.REPLICA, expected))
        assertEquals("replica-$expected.json",
            ExternalSnapshotHistoryPolicy.receiptName(
                ExternalSnapshotHistoryPolicy.Kind.REPLICA, expected))
        assertEquals(true, ExternalSnapshotHistoryPolicy.proof(replica)
            .contains("\"kind\":\"replica\""))
        assertEquals("SNAPSHOT_EVIDENCE_RECOVERY_MISMATCH",
            assertThrows(IllegalArgumentException::class.java) {
                ExternalSnapshotHistoryPolicy.proof(
                    replica.copy(observedSha256 = mismatched))
            }.message)
        assertEquals("SNAPSHOT_EVIDENCE_NOT_DAMAGED",
            assertThrows(IllegalArgumentException::class.java) {
                ExternalSnapshotHistoryPolicy.proof(
                    replica.copy(kind = ExternalSnapshotHistoryPolicy.Kind.DAMAGED))
            }.message)
        val originalExportHash = "c".repeat(64)
        assertEquals(false, originalExportHash == replica.expectedSha256)
        assertEquals("omniflow.external-snapshot-evidence.v1",
            ExternalSnapshotHistoryPolicy.EVIDENCE_FORMAT)
    }

}
