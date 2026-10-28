package dev.omniflow.omniflow.content

import android.content.Context
import android.content.Intent
import android.content.pm.ProviderInfo
import android.provider.DocumentsContract
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import java.util.UUID

internal object WorkspaceGroupNoteFixture {
    val id = "550e8400-e29b-41d4-a716-446655440000"
    fun note() = S01LegacyNoteAudit.Note(id, 7, "完整笔记 🧮", "正文\r\n保留换行 🌐", "markdown",
        "user_authored", "full", "https://example.org/note", "明确来源", "",
        1, 8, 4, true, false, 6, null,
        listOf(S01LegacyNoteAudit.Tag("tag-original-id", "数学", "数学", 0)),
        listOf(S01LegacyNoteAudit.Source("browser", "original-owner-key", 3, "remote-v2", "https://example.org/note")),
        emptyList(), emptyList()).let { it.copy(storedBodyHash = ContentContract.sha256(it.body)) }
    fun payload(note: S01LegacyNoteAudit.Note = note()): WorkspaceGroupCandidate.Payload {
        val bundle = S01LegacyNoteContinuityCodec.encode(note)
        return WorkspaceGroupCandidate.prepare(bundle.markdown.toByteArray(Charsets.UTF_8), bundle.supplement.toByteArray(Charsets.UTF_8))
    }
}

/** Actual S00 ContentResolver/DocumentProvider IO against the existing file-backed fault fixture. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE,
    shadows = [DocumentsWorkspaceRecoveryTest.FixtureContentResolver::class])
internal class WorkspaceGroupIoTest {
    @get:Rule val worker: TestRule = RoomWorkerRule()
    @get:Rule val temporary = TemporaryFolder()
    private lateinit var context: Context
    private lateinit var provider: DocumentsWorkspaceRecoveryTest.FixtureProvider
    private lateinit var workspace: DocumentsWorkspace
    private var database: ContentDatabase? = null
    // sqlite4java also creates -wal/-shm files inside Robolectric's long test sandbox path.
    // Keep the isolated filename short; Room/WAL behavior and assertions stay unchanged.
    private val sourceDatabaseName = "group.db"
    private val prefs get() = context.getSharedPreferences("omniflow_documents_workspace_v1", Context.MODE_PRIVATE)
    private val f = WorkspaceGroupNoteFixture
    private val authority = "dev.omniflow.test.group"

    @Before fun prepare() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(sourceDatabaseName)
        prefs.edit().clear().commit()
        provider = DocumentsWorkspaceRecoveryTest.FixtureProvider(temporary.root)
        provider.attachInfo(context, ProviderInfo().apply {
            authority = this@WorkspaceGroupIoTest.authority; exported = true; grantUriPermissions = true
            readPermission = "android.permission.MANAGE_DOCUMENTS"; writePermission = "android.permission.MANAGE_DOCUMENTS"
        })
        ShadowContentResolver.registerProviderInternal(authority, provider)
        workspace = DocumentsWorkspace(context)
        workspace.adoptTree(DocumentsContract.buildTreeDocumentUri(authority, "root"),
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        provider.resetCounters()
    }

    @After fun finish() {
        try { database?.close() }
        finally {
            database = null
            if (::context.isInitialized) context.deleteDatabase(sourceDatabaseName)
        }
    }
    private fun fail(code: String, work: () -> Unit) {
        assertEquals(code, assertThrows(DocumentsFailure::class.java) { work() }.code)
    }
    private fun write(payload: WorkspaceGroupCandidate.Payload = f.payload()) = workspace.groupWriteNoteCandidate(
        WorkspaceGroupProtocol.encode(payload.manifest), payload.markdown, payload.metadata, true)
    private fun candidateDirectory(payload: WorkspaceGroupCandidate.Payload = f.payload()): String {
        val hash = ContentContract.sha256("b05:" + payload.note.id)
        var current = "root"
        for (part in listOf(".omniflow", "Groups", "b05", hash.take(2), hash, payload.commitSha256))
            current = requireNotNull(provider.childId(current, part))
        return current
    }
    private fun decode(receipt: Map<String, Any?>) = WorkspaceGroupCandidate.validate(
        receipt["manifestJson"] as String, receipt["markdown"] as ByteArray, receipt["legacyMetadata"] as ByteArray)
    private fun noAuthority(receipt: Map<String, Any?>) {
        assertEquals(false, receipt["authorityActivated"])
        assertEquals(false, receipt["sourceFreshnessChecked"])
        assertEquals(false, receipt["providerCasGuaranteed"])
        assertEquals(false, receipt["wholeWorkspaceRestored"])
        assertEquals(false, receipt["d2RestoreProof"])
        assertEquals(0, receipt["stableFilesChanged"])
    }

    @Test fun actualMembersAreWrittenBeforeManifestAndRestartReadRetainsEveryMetadataField() {
        val original = f.payload()
        val notes = requireNotNull(provider.childId("root", "Notes"))
        val stable = provider.file(notes, "note-" + f.id + ".md", "external stable survives".toByteArray())
        val receipt = write(original)
        assertEquals(listOf("note.md", "legacy-metadata.json", "manifest.json"), provider.writeNames)
        assertEquals("candidate_published", receipt["state"])
        noAuthority(receipt)
        workspace = DocumentsWorkspace(context)
        provider.resetCounters()
        val reread = workspace.groupReadNoteCandidate(f.id, original.commitSha256)
        assertEquals(f.note(), decode(reread).note)
        assertArrayEquals(original.markdown, reread["markdown"] as ByteArray)
        assertArrayEquals(original.metadata, reread["legacyMetadata"] as ByteArray)
        assertArrayEquals("external stable survives".toByteArray(), provider.bytes(stable))
        assertEquals(0, provider.outputOpens)
        noAuthority(reread)
    }

    @Test fun identicalCopyRetryDoesNotCreateOrOpenAnyFileForWriting() {
        write()
        provider.resetCounters()
        workspace = DocumentsWorkspace(context)
        assertEquals(true, write()["unchanged"])
        assertEquals(0, provider.outputOpens)
        assertEquals(0, provider.creates)
        val directory = candidateDirectory()
        val name = provider.childNames(directory).single()
        // A nonconforming Provider can return duplicate display names with different IDs.
        provider.createDocument(directory, DocumentsContract.Document.MIME_TYPE_DIR, name)
        provider.resetCounters()
        fail("GROUP_ATTEMPT_CONFLICT") { workspace.groupReadNoteCandidate(f.id, f.payload().commitSha256) }
        assertEquals(0, provider.outputOpens)
    }

    @Test fun interruptedCompanionWriteIsPreservedAndExplicitRetryUsesANewAttempt() {
        provider.failWriteName = "legacy-metadata.json"
        fail("GROUP_WRITE_UNCERTAIN") { write() }
        val directory = candidateDirectory()
        val first = provider.childNames(directory).single()
        assertFalse(provider.childNames(requireNotNull(provider.childId(directory, first))).contains("manifest.json"))
        workspace = DocumentsWorkspace(context)
        val receipt = write()
        assertEquals(1, receipt["incompleteAttemptCount"])
        assertEquals(2, provider.childNames(directory).size)
        assertTrue(provider.childNames(directory).contains(first))
        assertEquals(f.note(), decode(receipt).note)
    }

    @Test fun interruptedFinalManifestIsNotVisibleAndCanRecoverWithoutOverwritingIt() {
        provider.failWriteName = "manifest.json"
        fail("GROUP_WRITE_UNCERTAIN") { write() }
        fail("GROUP_CANDIDATE_INCOMPLETE") { workspace.groupReadNoteCandidate(f.id, f.payload().commitSha256) }
        val directory = candidateDirectory()
        val firstAttempt = requireNotNull(provider.childId(directory, provider.childNames(directory).single()))
        val partialManifest = requireNotNull(provider.childId(firstAttempt, "manifest.json"))
        assertEquals(0, provider.bytes(partialManifest).size)
        workspace = DocumentsWorkspace(context)
        assertEquals(1, write()["incompleteAttemptCount"])
        assertEquals(0, provider.bytes(partialManifest).size)
    }

    @Test fun corruptedReadbackCannotPublishManifestAndMissingPublishedMemberBlocksBackup() {
        provider.truncateNextReadName = "note.md"
        fail("GROUP_READBACK_CHANGED") { write() }
        assertFalse(provider.writeNames.contains("manifest.json"))
        val completed = write()
        val directory = candidateDirectory()
        val active = requireNotNull(provider.childId(directory, completed["attempt"] as String))
        provider.removeChild(active, "legacy-metadata.json")
        provider.resetCounters()
        fail("GROUP_CANDIDATE_INCOMPLETE") { workspace.groupExportNoteBackup(f.id, f.payload().commitSha256, true) }
        assertEquals(0, provider.outputOpens)
    }

    @Test fun wrongSourceBindingOrUnconfirmedCopyFailsBeforeAnyDestinationWrite() {
        val payload = f.payload()
        val wrong = payload.manifest.copy(source = payload.manifest.source.copy(fingerprintSha256 = "a".repeat(64)))
        fail("GROUP_SOURCE_BINDING_MISMATCH") { workspace.groupWriteNoteCandidate(
            WorkspaceGroupProtocol.encode(wrong), payload.markdown, payload.metadata, true) }
        fail("CONFIRMATION_REQUIRED") { workspace.groupWriteNoteCandidate(
            WorkspaceGroupProtocol.encode(payload.manifest), payload.markdown, payload.metadata, false) }
        assertEquals(0, provider.outputOpens)
        assertEquals(0, provider.creates)
    }

    @Test fun realZipExportAndIsolatedEmptyScopeRestoreSurviveRestartAndRepeatWithoutNewCopies() {
        val payload = f.payload()
        write(payload)
        val exported = workspace.groupExportNoteBackup(f.id, payload.commitSha256, true)
        noAuthority(exported)
        assertEquals(true, exported["backupReadbackVerified"])
        val archive = exported["archive"] as ByteArray
        val digest = exported["archiveSha256"] as String
        val backupFolder = requireNotNull(provider.childId("root", "Backups"))
        assertArrayEquals(archive, provider.bytes(requireNotNull(provider.childId(backupFolder, exported["backupName"] as String))))
        val restored = workspace.groupRestoreNoteBackup(archive, digest, null, true)
        val session = restored["restoreSessionId"] as String
        assertEquals("r-" + digest, session)
        assertEquals(true, restored["isolated_empty_restore_scope"])
        assertEquals(true, restored["emptyScopeVerifiedBeforeWrite"])
        noAuthority(restored)
        workspace = DocumentsWorkspace(context)
        provider.resetCounters()
        val reread = workspace.groupReadRestoredNoteCandidate(session, f.id, payload.commitSha256)
        assertEquals(f.note(), decode(reread).note)
        assertEquals(true, workspace.groupRestoreNoteBackup(archive, digest, session, true)["unchanged"])
        assertEquals(0, provider.outputOpens)
        assertEquals(0, provider.creates)
        noAuthority(reread)
    }

    @Test fun restoreInterruptionRetriesOnlyItsBoundedSessionAndKeepsOriginalCandidate() {
        val payload = f.payload()
        write(payload)
        val archive = WorkspaceGroupArchive.encode(payload)
        val digest = WorkspaceGroupProtocol.bytesSha256(archive)
        provider.failWriteName = "manifest.json"
        fail("GROUP_WRITE_UNCERTAIN") { workspace.groupRestoreNoteBackup(archive, digest, null, true) }
        workspace = DocumentsWorkspace(context)
        val restored = workspace.groupRestoreNoteBackup(archive, digest, "r-" + digest, true)
        assertEquals(1, restored["incompleteAttemptCount"])
        assertEquals(payload.note, decode(workspace.groupReadNoteCandidate(f.id, payload.commitSha256)).note)
        fail("GROUP_RESTORE_SESSION_MISMATCH") { workspace.groupRestoreNoteBackup(archive, digest, "r-" + "0".repeat(64), true) }
    }

    @Test fun interruptedBackupRetryRetainsPartialZipAndCreatesAVerifiedCopy() {
        val payload = f.payload()
        write(payload)
        val digest = WorkspaceGroupProtocol.bytesSha256(WorkspaceGroupArchive.encode(payload))
        val initialName = "group-" + digest + ".zip"
        provider.failWriteName = initialName
        fail("GROUP_WRITE_UNCERTAIN") { workspace.groupExportNoteBackup(f.id, payload.commitSha256, true) }
        val backups = requireNotNull(provider.childId("root", "Backups"))
        val partial = requireNotNull(provider.childId(backups, initialName))
        workspace = DocumentsWorkspace(context)
        val retried = workspace.groupExportNoteBackup(f.id, payload.commitSha256, true)
        assertNotEquals(initialName, retried["backupName"])
        assertEquals(0, provider.bytes(partial).size)
        assertEquals(true, retried["backupReadbackVerified"])
        provider.resetCounters()
        assertEquals(true, workspace.groupExportNoteBackup(f.id, payload.commitSha256, true)["unchanged"])
        assertEquals(0, provider.outputOpens)
    }

    @Test fun maliciousArchiveAndWrongArchiveDigestFailBeforeRestoreFolderCreation() {
        val archive = WorkspaceGroupArchiveTest.archiveWith("../escape.md", "unsafe".toByteArray())
        fail("GROUP_ARCHIVE_ENTRY_REJECTED") { workspace.groupRestoreNoteBackup(archive,
            WorkspaceGroupProtocol.bytesSha256(archive), null, true) }
        val good = WorkspaceGroupArchive.encode(f.payload())
        fail("GROUP_ARCHIVE_HASH_MISMATCH") { workspace.groupRestoreNoteBackup(good, "a".repeat(64), null, true) }
        assertEquals(0, provider.outputOpens)
        assertEquals(0, provider.creates)
    }

    @Test fun nonemptyForeignRestoreScopeIsNeverAdoptedOrOverwritten() {
        val payload = f.payload()
        val archive = WorkspaceGroupArchive.encode(payload)
        val digest = WorkspaceGroupProtocol.bytesSha256(archive)
        var directory = "root"
        for (name in listOf(".omniflow", "Restores", "r-" + digest)) directory = provider.directory(directory, name)
        val foreign = provider.file(directory, "foreign.txt", "retain me".toByteArray())
        provider.resetCounters()
        fail("GROUP_ATTEMPT_CONFLICT") { workspace.groupRestoreNoteBackup(archive, digest, null, true) }
        assertArrayEquals("retain me".toByteArray(), provider.bytes(foreign))
        assertEquals(0, provider.outputOpens)
    }

    @Test fun explicitRoomPreparationPreservesActualTagIdsAndRejectsHiddenIncomingRelations() {
        val db = ContentDatabase.open(context, sourceDatabaseName).also { database = it }
        val repo = ContentRepository(db)
        val created = repo.execute("create", mapOf("content" to mapOf("kind" to "note", "title" to "选中旧笔记",
            "body" to "真实Room正文", "bodyState" to "user_authored", "bodyCoverage" to "full", "tags" to listOf("原标签"))), UUID.randomUUID().toString())
        val id = created["itemId"] as String
        val prepared = workspace.groupPrepareFromNote(id, db)
        val snapshot = S01LegacyNoteRoomSnapshot(db).capture().notes.single { it.id == id }
        assertEquals(snapshot, decode(prepared).note)
        assertTrue(decode(prepared).note.tags.single().id.isNotEmpty())
        val another = repo.execute("create", mapOf("content" to mapOf("kind" to "note", "title" to "另一个笔记",
            "body" to "正文", "bodyState" to "user_authored", "bodyCoverage" to "full")), UUID.randomUUID().toString())["itemId"] as String
        repo.execute("relate", mapOf("itemId" to another, "expectedRevision" to 1L,
            "toItemId" to id, "relationType" to "references"), UUID.randomUUID().toString())
        fail("GROUP_RELATIONS_NOT_SUPPORTED") { workspace.groupPrepareFromNote(id, db) }
        assertEquals(0, provider.outputOpens)
    }

    private fun createOwnedRoomNote(repo: ContentRepository): String =
        repo.execute("create", mapOf("content" to mapOf(
            "kind" to "note", "title" to "版本一", "body" to "版本一正文",
            "bodyState" to "user_authored", "bodyCoverage" to "full")),
            UUID.randomUUID().toString())["itemId"] as String

    private fun editOwnedRoomNote(repo: ContentRepository, id: String,
            revision: Long, title: String) {
        repo.execute("update", mapOf("itemId" to id, "expectedRevision" to revision,
            "content" to mapOf("kind" to "note", "title" to title,
                "body" to "$title - 新正文", "bodyState" to "user_authored",
                "bodyCoverage" to "full")), UUID.randomUUID().toString())
    }

    private fun writePrepared(prepared: Map<String, Any?>, db: ContentDatabase): Map<String, Any?> =
        workspace.groupWriteNoteCandidate(prepared["manifestJson"] as String,
            prepared["markdown"] as ByteArray, prepared["legacyMetadata"] as ByteArray, true, db)

    @Test fun generationTwoAndThreeAreRealVerifiedChildrenAndRetryDoesNotOverwriteFiles() {
        val db = ContentDatabase.open(context, sourceDatabaseName).also { database = it }
        val repo = ContentRepository(db)
        val id = createOwnedRoomNote(repo)
        val first = workspace.groupPrepareFromNote(id, db)
        val firstPayload = decode(first)
        writePrepared(first, db)
        editOwnedRoomNote(repo, id, 1L, "版本二")
        val second = workspace.groupPrepareNoteUpdateFromNote(id, firstPayload.commitSha256, db)
        val secondPayload = decode(second)
        assertEquals(2L, secondPayload.manifest.generation)
        assertEquals(firstPayload.commitSha256, secondPayload.manifest.parentCommitSha256)
        val secondReceipt = writePrepared(second, db)
        assertEquals(true, secondReceipt["sourceObservationStable"])
        assertEquals(2L, secondReceipt["generation"])
        assertEquals(WorkspaceGroupCandidate.UPDATE_SCOPE, secondReceipt["scope"])
        assertEquals("版本二", decode(secondReceipt).note.title)
        noAuthority(secondReceipt)
        workspace = DocumentsWorkspace(context)
        provider.resetCounters()
        assertEquals(true, writePrepared(second, db)["unchanged"])
        assertEquals(0, provider.outputOpens)
        assertEquals(0, provider.creates)
        editOwnedRoomNote(repo, id, 2L, "版本三")
        val third = workspace.groupPrepareNoteUpdateFromNote(id, secondPayload.commitSha256, db)
        val thirdReceipt = writePrepared(third, db)
        assertEquals(3L, thirdReceipt["generation"])
        assertEquals(secondPayload.commitSha256, decode(thirdReceipt).manifest.parentCommitSha256)
        workspace = DocumentsWorkspace(context)
        assertEquals("版本三", decode(workspace.groupReadNoteCandidate(id,
            thirdReceipt["candidateCommitSha256"] as String)).note.title)
        assertEquals("版本一", decode(workspace.groupReadNoteCandidate(id,
            firstPayload.commitSha256)).note.title)
        noAuthority(thirdReceipt)
    }

    @Test fun oldParentSiblingAndChangedRoomSourceFailBeforeAnySafWrite() {
        val db = ContentDatabase.open(context, sourceDatabaseName).also { database = it }
        val repo = ContentRepository(db)
        val id = createOwnedRoomNote(repo)
        val first = workspace.groupPrepareFromNote(id, db)
        val parent = decode(first)
        writePrepared(first, db)
        editOwnedRoomNote(repo, id, 1L, "版本二")
        val prepared = workspace.groupPrepareNoteUpdateFromNote(id, parent.commitSha256, db)
        val second = decode(prepared)
        // A real source edit between the two explicit actions invalidates prepared bytes.
        editOwnedRoomNote(repo, id, 2L, "版本三")
        provider.resetCounters()
        fail("GROUP_SOURCE_CHANGED") { writePrepared(prepared, db) }
        assertEquals(0, provider.outputOpens)
        assertEquals(0, provider.creates)
        val fresh = workspace.groupPrepareNoteUpdateFromNote(id, parent.commitSha256, db)
        writePrepared(fresh, db)
        provider.resetCounters()
        fail("GROUP_PARENT_NOT_LATEST") {
            workspace.groupPrepareNoteUpdateFromNote(id, parent.commitSha256, db)
        }
        val competing = WorkspaceGroupCandidate.prepareUpdate(parent,
            prepared["markdown"] as ByteArray, prepared["legacyMetadata"] as ByteArray)
        assertEquals(second.manifest.generation, competing.manifest.generation)
        fail("GROUP_CHILD_FORK") {
            workspace.groupWriteNoteCandidate(WorkspaceGroupProtocol.encode(competing.manifest),
                competing.markdown, competing.metadata, true, db)
        }
        assertEquals(0, provider.outputOpens)
        assertEquals(0, provider.creates)
    }

    @Test fun interruptedGenerationTwoManifestRetainsEvidenceAndCanResumeAsStaleCopy() {
        val db = ContentDatabase.open(context, sourceDatabaseName).also { database = it }
        val repo = ContentRepository(db)
        val id = createOwnedRoomNote(repo)
        val first = workspace.groupPrepareFromNote(id, db)
        val parent = decode(first)
        writePrepared(first, db)
        editOwnedRoomNote(repo, id, 1L, "版本二")
        val prepared = workspace.groupPrepareNoteUpdateFromNote(id, parent.commitSha256, db)
        provider.failWriteName = "manifest.json"
        fail("GROUP_WRITE_UNCERTAIN") { writePrepared(prepared, db) }
        editOwnedRoomNote(repo, id, 2L, "版本三")
        workspace = DocumentsWorkspace(context)
        val recovery = writePrepared(prepared, db)
        assertEquals(1, recovery["incompleteAttemptCount"])
        assertEquals(false, recovery["sourceObservationStable"])
        assertEquals(false, recovery["sourceObservedSameAfterWrite"])
        assertEquals("版本二", decode(recovery).note.title)
        noAuthority(recovery)
        // This is still only a preserved copy, never a current-source / migration proof.
        fail("GROUP_NO_SOURCE_CHANGE") {
            WorkspaceGroupCandidate.prepareUpdate(decode(recovery),
                recovery["markdown"] as ByteArray, recovery["legacyMetadata"] as ByteArray)
        }
    }


    @Test fun externalMarkdownRawSnapshotReviewAndExplicitCopyOpenLeaveRoomAndStableUntouched() {
        val db = ContentDatabase.open(context, sourceDatabaseName).also { database = it }
        val repo = ContentRepository(db)
        val id = createOwnedRoomNote(repo)
        val current = S01LegacyNoteRoomSnapshot(db).capture().notes.single { it.id == id }
        workspace.publishNote(id, current.revision, "markdown", current.body)
        val notes = requireNotNull(provider.childId("root", "Notes"))
        val stableName = "note-" + id + ".md"
        val raw = "外部修改\r\n---\ncustom_field: 保留\n".toByteArray(Charsets.UTF_8)
        provider.replaceBytes(notes, stableName, raw)
        val hash = WorkspaceGroupProtocol.bytesSha256(raw)
        val found = workspace.inspectStableExportRecovery(id)
        assertEquals("external_edit_conflict", found["state"])
        assertEquals(hash, found["observedSha256"])
        val capture = workspace.captureExternalNoteSnapshot(id, hash, true)
        assertEquals("snapshot_only", capture["state"])
        val name = capture["snapshotName"] as String
        assertArrayEquals(raw, provider.bytes(requireNotNull(provider.childId(notes, name))))
        provider.resetCounters()
        val review = workspace.inspectExternalNoteImport(id, name, hash, db)
        assertEquals("external_only_changed", review["state"])
        assertEquals(true, review["canImportNewCopy"])
        assertEquals(false, review["canAutoMerge"])
        assertEquals(false, review["authorityActivated"])
        assertEquals(false, review["threeWayBaseContentAvailable"])
        val verified = workspace.openReviewedExternalNoteImport(
            id, name, hash, review["reviewToken"] as String, true, db)
        assertEquals(raw.toString(Charsets.UTF_8), verified["importBody"])
        assertEquals("external-import:" + id + ":" + hash, verified["idempotencyKey"])
        assertArrayEquals(raw, provider.bytes(requireNotNull(provider.childId(notes,
            stableName))))
        assertEquals(current.body, S01LegacyNoteRoomSnapshot(db).capture().notes.single {
            it.id == id
        }.body)
        assertEquals(0, provider.creates)
        assertEquals(0, provider.outputOpens)
    }

    @Test fun externalSnapshotReviewRejectsRoomChangeOrNewExternalWriteBeforeConfirmedOpen() {
        val db = ContentDatabase.open(context, sourceDatabaseName).also { database = it }
        val repo = ContentRepository(db)
        val id = createOwnedRoomNote(repo)
        workspace.publishNote(id, 1L, "markdown", "版本一正文")
        val notes = requireNotNull(provider.childId("root", "Notes"))
        val stable = "note-" + id + ".md"
        val raw = "新外部文本".toByteArray(Charsets.UTF_8)
        val hash = WorkspaceGroupProtocol.bytesSha256(raw)
        provider.replaceBytes(notes, stable, raw)
        val snapshot = workspace.captureExternalNoteSnapshot(id, hash, true)
        val name = snapshot["snapshotName"] as String
        val reviewed = workspace.inspectExternalNoteImport(id, name, hash, db)
        editOwnedRoomNote(repo, id, 1L, "数据库也已更新")
        val after = workspace.inspectExternalNoteImport(id, name, hash, db)
        assertEquals("both_changed", after["state"])
        assertEquals(true, after["roomChanged"])
        assertEquals(true, after["externalChanged"])
        fail("EXTERNAL_REVIEW_STALE") {
            workspace.openReviewedExternalNoteImport(id, name, hash,
                reviewed["reviewToken"] as String, true, db)
        }
        provider.replaceBytes(notes, stable, "第三次外部写入".toByteArray(Charsets.UTF_8))
        fail("EXTERNAL_SOURCE_DRIFT") {
            workspace.inspectExternalNoteImport(id, name, hash, db)
        }
        assertArrayEquals(raw, provider.bytes(requireNotNull(provider.childId(notes, name))))
    }

    @Test fun externalSnapshotsWithChangedHashOrMalformedUtf8CannotImportButRemainRetained() {
        val db = ContentDatabase.open(context, sourceDatabaseName).also { database = it }
        val repo = ContentRepository(db)
        val id = createOwnedRoomNote(repo)
        workspace.publishNote(id, 1L, "markdown", "版本一正文")
        val notes = requireNotNull(provider.childId("root", "Notes"))
        val stable = "note-" + id + ".md"
        val invalid = byteArrayOf(0xc3.toByte(), 0x28)
        val hash = WorkspaceGroupProtocol.bytesSha256(invalid)
        provider.replaceBytes(notes, stable, invalid)
        val snapshot = workspace.captureExternalNoteSnapshot(id, hash, true)
        val name = snapshot["snapshotName"] as String
        val review = workspace.inspectExternalNoteImport(id, name, hash, db)
        assertEquals("raw_only", review["state"])
        assertEquals(false, review["canImportNewCopy"])
        fail("EXTERNAL_COPY_NOT_ALLOWED") {
            workspace.openReviewedExternalNoteImport(id, name, hash,
                review["reviewToken"] as String, true, db)
        }
        val rawSnapshotId = requireNotNull(provider.childId(notes, name))
        assertArrayEquals(invalid, provider.bytes(rawSnapshotId))
        provider.replaceBytes(notes, name, "tampered".toByteArray(Charsets.UTF_8))
        fail("EXTERNAL_SNAPSHOT_CHANGED") {
            workspace.inspectExternalNoteImport(id, name, hash, db)
        }
        assertEquals(1, S01LegacyNoteRoomSnapshot(db).capture().notes.size)
    }


    @Test fun externalReviewFailsClosedOnCorruptExportMappingAfterSnapshotPreservation() {
        val db = ContentDatabase.open(context, sourceDatabaseName).also { database = it }
        val repo = ContentRepository(db)
        val id = createOwnedRoomNote(repo)
        workspace.publishNote(id, 1L, "markdown", "版本一正文")
        val notes = requireNotNull(provider.childId("root", "Notes"))
        val raw = "新的外部内容".toByteArray(Charsets.UTF_8)
        val hash = WorkspaceGroupProtocol.bytesSha256(raw)
        provider.replaceBytes(notes, "note-" + id + ".md", raw)
        val saved = workspace.captureExternalNoteSnapshot(id, hash, true)
        val name = saved["snapshotName"] as String
        val original = prefs.getString("note:" + id, null)!!
        assertTrue(original.contains("note-" + id + ".md"))
        assertTrue(prefs.edit().putString("note:" + id,
            original.replace("note-" + id + ".md", "other.md")).commit())
        provider.resetCounters()
        fail("INVALID_PROJECTION") {
            workspace.inspectExternalNoteImport(id, name, hash, db)
        }
        assertEquals(0, provider.creates)
        assertEquals(0, provider.outputOpens)
        assertArrayEquals(raw, provider.bytes(requireNotNull(provider.childId(notes, name))))
    }


    @Test fun baselineProofLastWriteSurvivesRestartAndShowsIndependentThreeWayDiff() {
        val db = ContentDatabase.open(context, sourceDatabaseName).also { database = it }
        val repo = ContentRepository(db)
        val id = createOwnedRoomNote(repo)
        val original = "版本一正文"
        val bodyHash = ContentContract.sha256(original)
        workspace.publishNote(id, 1L, "markdown", original)
        provider.resetCounters()
        val saved = workspace.captureExternalNoteBaseline(id, bodyHash, true, db)
        assertEquals("baseline_saved", saved["state"])
        assertEquals(true, saved["baselineEvidenceVerified"])
        assertEquals(false, saved["authorityActivated"])
        val baseName = ExternalNoteBaselinePolicy.baseName(id, bodyHash)
        val proofName = ExternalNoteBaselinePolicy.proofName(id, bodyHash)
        assertEquals(listOf(baseName, proofName), provider.writeNames)
        val notes = requireNotNull(provider.childId("root", "Notes"))
        val originalBase = provider.bytes(requireNotNull(provider.childId(notes, baseName)))
        assertArrayEquals(original.toByteArray(Charsets.UTF_8), originalBase)
        val proofBytes = provider.bytes(requireNotNull(provider.childId(notes, proofName)))
        ExternalNoteBaselinePolicy.verify(id, 1L, bodyHash, originalBase,
            proofBytes.toString(Charsets.UTF_8))
        workspace = DocumentsWorkspace(context)
        provider.resetCounters()
        assertEquals(true, workspace.captureExternalNoteBaseline(id, bodyHash, true, db)["unchanged"])
        assertEquals(0, provider.creates)
        assertEquals(0, provider.outputOpens)

        editOwnedRoomNote(repo, id, 1L, "数据库后续版本")
        val external = "外部版本二\r\n不改原文身份"
        provider.replaceBytes(notes, "note-" + id + ".md", external.toByteArray(Charsets.UTF_8))
        val externalHash = ContentContract.sha256(external)
        val copy = workspace.captureExternalNoteSnapshot(id, externalHash, true)
        provider.resetCounters()
        val review = workspace.inspectExternalNoteImport(
            id, copy["snapshotName"] as String, externalHash, db)
        assertEquals(true, review["threeWayBaseContentAvailable"])
        assertEquals(true, review["baselineEvidenceVerified"])
        assertEquals(original, review["basePreview"])
        assertEquals(true, (review["roomDiffFromBase"] as Map<*, *>)["complete"])
        assertEquals(true, (review["externalDiffFromBase"] as Map<*, *>)["complete"])
        assertEquals("both_changed", review["state"])
        assertEquals(false, review["canAutoMerge"])
        assertEquals(false, review["authorityActivated"])
        assertEquals(0, provider.creates)
        assertEquals(0, provider.outputOpens)
        assertArrayEquals(originalBase, provider.bytes(requireNotNull(provider.childId(notes, baseName))))
    }

    @Test fun baselineCannotBeForgedAfterExternalOrRoomChange() {
        val db = ContentDatabase.open(context, sourceDatabaseName).also { database = it }
        val repo = ContentRepository(db)
        val id = createOwnedRoomNote(repo)
        val original = "版本一正文"
        val hash = ContentContract.sha256(original)
        workspace.publishNote(id, 1L, "markdown", original)
        editOwnedRoomNote(repo, id, 1L, "原数据库已改")
        provider.resetCounters()
        fail("EXTERNAL_BASE_ROOM_CHANGED") {
            workspace.captureExternalNoteBaseline(id, hash, true, db)
        }
        assertEquals(0, provider.outputOpens)
        assertEquals(0, provider.creates)

        val notes = requireNotNull(provider.childId("root", "Notes"))
        provider.replaceBytes(notes, "note-" + id + ".md", "外部改动".toByteArray())
        fail("EXTERNAL_BASE_REQUIRES_UNCHANGED_EXPORT") {
            workspace.captureExternalNoteBaseline(id, hash, true, db)
        }
        assertEquals(0, provider.outputOpens)
        assertEquals(0, provider.creates)
    }

    @Test fun incompleteBaselineProofIsRetainedAndNeverTrustedOrOverwritten() {
        val db = ContentDatabase.open(context, sourceDatabaseName).also { database = it }
        val id = createOwnedRoomNote(ContentRepository(db))
        val original = "版本一正文"
        val hash = ContentContract.sha256(original)
        workspace.publishNote(id, 1L, "markdown", original)
        val baseName = ExternalNoteBaselinePolicy.baseName(id, hash)
        val proofName = ExternalNoteBaselinePolicy.proofName(id, hash)
        provider.resetCounters()
        provider.failWriteName = proofName
        fail("GROUP_WRITE_UNCERTAIN") {
            workspace.captureExternalNoteBaseline(id, hash, true, db)
        }
        val notes = requireNotNull(provider.childId("root", "Notes"))
        assertArrayEquals(original.toByteArray(),
            provider.bytes(requireNotNull(provider.childId(notes, baseName))))
        val partial = provider.bytes(requireNotNull(provider.childId(notes, proofName)))
        assertTrue(partial.isEmpty())
        workspace = DocumentsWorkspace(context)
        provider.resetCounters()
        fail("EXTERNAL_BASE_EVIDENCE_MISMATCH") {
            workspace.captureExternalNoteBaseline(id, hash, true, db)
        }
        assertArrayEquals(partial,
            provider.bytes(requireNotNull(provider.childId(notes, proofName))))
        assertEquals(0, provider.outputOpens)
        assertEquals(0, provider.creates)
    }


    @Test fun corruptedOriginalBaselineCannotBePresentedAsTrustedThreeWayDiff() {
        val db = ContentDatabase.open(context, sourceDatabaseName).also { database = it }
        val id = createOwnedRoomNote(ContentRepository(db))
        val original = "版本一正文"
        val hash = ContentContract.sha256(original)
        workspace.publishNote(id, 1L, "markdown", original)
        workspace.captureExternalNoteBaseline(id, hash, true, db)
        val notes = requireNotNull(provider.childId("root", "Notes"))
        provider.replaceBytes(notes, ExternalNoteBaselinePolicy.proofName(id, hash),
            "untrusted receipt".toByteArray(Charsets.UTF_8))
        val external = "外部已修改"
        val extHash = ContentContract.sha256(external)
        provider.replaceBytes(notes, "note-" + id + ".md", external.toByteArray(Charsets.UTF_8))
        val snapshot = workspace.captureExternalNoteSnapshot(id, extHash, true)
        provider.resetCounters()
        fail("EXTERNAL_BASE_EVIDENCE_MISMATCH") {
            workspace.inspectExternalNoteImport(id,
                snapshot["snapshotName"] as String, extHash, db)
        }
        assertEquals(0, provider.outputOpens)
        assertEquals(0, provider.creates)
        assertArrayEquals(original.toByteArray(Charsets.UTF_8),
            provider.bytes(requireNotNull(provider.childId(notes,
                ExternalNoteBaselinePolicy.baseName(id, hash)))))
    }


    @Test fun manualMergeRecomputesExactSelectedLineFromRealRoomAndVerifiedSafFiles() {
        val db = ContentDatabase.open(context, sourceDatabaseName).also { database = it }
        val repo = ContentRepository(db)
        val id = createOwnedRoomNote(repo)
        val original = "版本一正文"
        val baseHash = ContentContract.sha256(original)
        workspace.publishNote(id, 1L, "markdown", original)
        workspace.captureExternalNoteBaseline(id, baseHash, true, db)
        editOwnedRoomNote(repo, id, 1L, "数据库改动")
        val notes = requireNotNull(provider.childId("root", "Notes"))
        val external = "外部编辑正文"
        provider.replaceBytes(notes, "note-" + id + ".md", external.toByteArray(Charsets.UTF_8))
        val hash = ContentContract.sha256(external)
        val saved = workspace.captureExternalNoteSnapshot(id, hash, true)
        val name = saved["snapshotName"] as String
        val review = workspace.inspectExternalNoteImport(id, name, hash, db)
        assertEquals("both_changed", review["state"])
        val plan = review["manualMergePlan"] as Map<*, *>
        assertEquals(true, plan["eligible"])
        val rows = plan["lines"] as List<*>
        assertEquals(1, rows.size)
        val line = rows.single() as Map<*, *>
        assertEquals(1, line["lineNumber"])
        assertEquals(original, line["baseline"])
        assertEquals(external, line["external"])
        provider.resetCounters()
        val unconfirmed = workspace.composeReviewedExternalManualMerge(
            id, name, hash, review["reviewToken"] as String, listOf("EXTERNAL"), false, db)
        assertEquals(false, unconfirmed["mergeConfirmed"])
        assertEquals(external, unconfirmed["mergeBody"])
        val approved = workspace.composeReviewedExternalManualMerge(
            id, name, hash, review["reviewToken"] as String, listOf("ROOM"), true, db)
        assertEquals(true, approved["mergeConfirmed"])
        assertEquals("数据库改动 - 新正文", approved["mergeBody"])
        assertEquals(ContentContract.sha256("数据库改动 - 新正文"), approved["mergeBodySha256"])
        assertEquals(false, approved["authorityActivated"])
        assertEquals(false, approved["canOverwriteOriginal"])
        assertEquals(0, provider.outputOpens)
        assertEquals(0, provider.creates)
        fail("EXTERNAL_MERGE_CHOICE_COUNT") {
            workspace.composeReviewedExternalManualMerge(
                id, name, hash, review["reviewToken"] as String, emptyList(), true, db)
        }
        editOwnedRoomNote(repo, id, 2L, "数据库再次变化")
        fail("EXTERNAL_REVIEW_STALE") {
            workspace.composeReviewedExternalManualMerge(
                id, name, hash, review["reviewToken"] as String, listOf("ROOM"), true, db)
        }
        assertArrayEquals(external.toByteArray(Charsets.UTF_8),
            provider.bytes(requireNotNull(provider.childId(notes, "note-" + id + ".md"))))
    }

    @Test fun externalYamlPreviewNeverTrustsForeignIdOrSourceLinksAsBusinessMetadata() {
        val db = ContentDatabase.open(context, sourceDatabaseName).also { database = it }
        val id = createOwnedRoomNote(ContentRepository(db))
        workspace.publishNote(id, 1L, "markdown", "版本一正文")
        val notes = requireNotNull(provider.childId("root", "Notes"))
        val external = "---\ntitle: \"外部标题\"\ntags: [\"数学\", \"新标签\"]\n" +
            "id: \"550e8400-e29b-41d4-a716-446655440001\"\n" +
            "source_links: [{\"owner\":\"untrusted\"}]\n---\n正文"
        provider.replaceBytes(notes, "note-" + id + ".md", external.toByteArray())
        val hash = ContentContract.sha256(external)
        val snapshot = workspace.captureExternalNoteSnapshot(id, hash, true)
        val observed = workspace.inspectExternalNoteImport(
            id, snapshot["snapshotName"] as String, hash, db)
        val yaml = observed["yamlReview"] as Map<*, *>
        assertEquals("partial", yaml["state"])
        assertEquals("外部标题", yaml["safeTitle"])
        assertEquals(listOf("数学", "新标签"), yaml["safeTags"])
        assertEquals(true, yaml["identityConflict"])
        assertEquals(false, yaml["canUseSafeFields"])
        assertEquals(false, yaml["protectedFieldsApplied"])
        assertEquals(false, observed["canAutoMerge"])
        val opened = workspace.openReviewedExternalNoteImport(
            id, snapshot["snapshotName"] as String, hash,
            observed["reviewToken"] as String, true, db)
        assertEquals(external, opened["importBody"])
        assertEquals(true, (opened["yamlReview"] as Map<*, *>)["rawTextPreserved"])
    }


    @Test fun realRoomAndSafInsertDeleteHunksRequireChoicesWithoutChangingOriginalFiles() {
        val db = ContentDatabase.open(context, sourceDatabaseName).also { database = it }
        val repo = ContentRepository(db)
        val id = createOwnedRoomNote(repo)
        val base = "HEAD\nA\nMIDDLE\nC\nTAIL"
        val room = "HEAD\nroom-extra\nA\nMIDDLE\nC\nTAIL"
        val external = "HEAD\nA\nMIDDLE\nTAIL"
        fun update(revision: Long, title: String, body: String) =
            repo.execute("update", mapOf("itemId" to id,
                "expectedRevision" to revision, "content" to mapOf(
                    "kind" to "note", "title" to title, "body" to body,
                    "bodyFormat" to "markdown", "bodyState" to "user_authored",
                    "bodyCoverage" to "full")), UUID.randomUUID().toString())
        update(1L, "有基准正文", base)
        workspace.publishNote(id, 2L, "markdown", base)
        workspace.captureExternalNoteBaseline(id, ContentContract.sha256(base), true, db)
        update(2L, "数据库新增", room)
        val notes = requireNotNull(provider.childId("root", "Notes"))
        val stableName = "note-" + id + ".md"
        provider.replaceBytes(notes, stableName, external.toByteArray(Charsets.UTF_8))
        val hash = ContentContract.sha256(external)
        val snapshot = workspace.captureExternalNoteSnapshot(id, hash, true)
        val fileName = snapshot["snapshotName"] as String
        val reviewed = workspace.inspectExternalNoteImport(id, fileName, hash, db)
        val hunkPlan = reviewed["manualHunkPlan"] as Map<*, *>
        assertEquals(true, hunkPlan["eligible"])
        assertEquals(2, (hunkPlan["hunks"] as List<*>).size)
        assertEquals(false, hunkPlan["canAutoMerge"])
        provider.resetCounters()
        val preview = workspace.composeReviewedExternalHunkMerge(
            id, fileName, hash, reviewed["reviewToken"] as String,
            listOf("ROOM", "EXTERNAL"), false, db)
        assertEquals("HEAD\nroom-extra\nA\nMIDDLE\nTAIL", preview["mergeBody"])
        assertEquals(false, preview["mergeConfirmed"])
        val committed = workspace.composeReviewedExternalHunkMerge(
            id, fileName, hash, reviewed["reviewToken"] as String,
            listOf("ROOM", "EXTERNAL"), true, db)
        assertEquals(true, committed["mergeConfirmed"])
        assertEquals(preview["mergeBodySha256"], committed["mergeBodySha256"])
        assertEquals(false, committed["authorityActivated"])
        assertEquals(false, committed["providerCasGuaranteed"])
        assertEquals(0, provider.creates)
        assertEquals(0, provider.outputOpens)
        assertArrayEquals(external.toByteArray(Charsets.UTF_8),
            provider.bytes(requireNotNull(provider.childId(notes, stableName))))
        assertEquals(room, S01LegacyNoteRoomSnapshot(db).capture().notes.single { it.id == id }.body)
        val inventory = workspace.inspectExternalNoteSnapshots(id)
        assertEquals("snapshots_only", inventory["state"])
        assertEquals(1, inventory["snapshotCount"])
        assertEquals(false, inventory["pendingRecovery"])
    }

    @Test fun interruptedRawSnapshotAppearsAsEvidenceNotAutoRecoveredAuthority() {
        val db = ContentDatabase.open(context, sourceDatabaseName).also { database = it }
        val repo = ContentRepository(db)
        val id = createOwnedRoomNote(repo)
        val initial = "版本一正文"
        workspace.publishNote(id, 1L, "markdown", initial)
        val notes = requireNotNull(provider.childId("root", "Notes"))
        val edited = "外部原文\n未完成副本"
        provider.replaceBytes(notes, "note-" + id + ".md", edited.toByteArray(Charsets.UTF_8))
        val hash = ContentContract.sha256(edited)
        val name = OpenStableFileRecoveryPolicy.snapshotName(id, "markdown", hash)
        provider.failWriteName = name
        fail("WRITE_UNCERTAIN") {
            workspace.captureExternalNoteSnapshot(id, hash, true)
        }
        val before = workspace.inspectExternalNoteSnapshots(id)
        assertEquals(true, before["pendingRecovery"])
        assertEquals("conflict", before["state"])
        assertEquals(1, before["snapshotCount"])
        val entry = (before["snapshots"] as List<*>).single() as Map<*, *>
        assertEquals("conflict", entry["state"])
        val broken = provider.bytes(requireNotNull(provider.childId(notes, name)))
        workspace = DocumentsWorkspace(context)
        provider.resetCounters()
        val after = workspace.inspectExternalNoteSnapshots(id)
        assertEquals("conflict", after["state"])
        assertArrayEquals(broken, provider.bytes(requireNotNull(provider.childId(notes, name))))
        assertEquals(0, provider.outputOpens)
        assertEquals(0, provider.creates)
        assertEquals(initial, S01LegacyNoteRoomSnapshot(db).capture().notes.single { it.id == id }.body)
    }


    @Test fun externalSnapshotsCanAppendAndPageAcrossMoreThan16ImmutableVersions() {
        val db = ContentDatabase.open(context, sourceDatabaseName).also { database = it }
        val repo = ContentRepository(db)
        val id = createOwnedRoomNote(repo)
        workspace.publishNote(id, 1L, "markdown", "版本一正文")
        val notes = requireNotNull(provider.childId("root", "Notes"))
        val stable = "note-" + id + ".md"
        val hashes = mutableListOf<String>()
        repeat(21) { n ->
            val changed = "外部版本$n".toByteArray(Charsets.UTF_8)
            provider.replaceBytes(notes, stable, changed)
            val hash = WorkspaceGroupProtocol.bytesSha256(changed)
            hashes += hash
            val receipt = workspace.captureExternalNoteSnapshot(id, hash, true)
            assertEquals("snapshot_only", receipt["state"])
        }
        provider.resetCounters()
        val first = workspace.inspectExternalNoteSnapshots(id)
        assertEquals(21, first["snapshotCount"])
        assertEquals("paged_evidence", first["state"])
        assertEquals("selected_page_only", first["verificationScope"])
        assertEquals(false, first["allHistoryVerified"])
        assertEquals(16, (first["snapshots"] as List<*>).size)
        assertEquals(true, first["hasMore"])
        val next = first["nextCursor"] as String
        val second = workspace.inspectExternalNoteSnapshots(id, next)
        assertEquals(21, second["snapshotCount"])
        assertEquals(false, second["hasMore"])
        assertEquals(null, second["nextCursor"])
        assertEquals(5, (second["snapshots"] as List<*>).size)
        val rows = (first["snapshots"] as List<*>) + (second["snapshots"] as List<*>)
        assertEquals(hashes.toSet(), rows.map {
            (it as Map<*, *>)["expectedSha256"] as String
        }.toSet())
        assertEquals(true, rows.all { (it as Map<*, *>)["state"] == "verified_snapshot" })
        assertEquals(0, provider.creates)
        assertEquals(0, provider.outputOpens)
        // The initial stable file and all 21 source bytes still exist.
        assertEquals(21, hashes.count {
            provider.childId(notes, OpenStableFileRecoveryPolicy.snapshotName(id, "markdown", it)) != null
        })
        val changed = "第22份".toByteArray(Charsets.UTF_8)
        provider.replaceBytes(notes, stable, changed)
        val added = WorkspaceGroupProtocol.bytesSha256(changed)
        workspace.captureExternalNoteSnapshot(id, added, true)
        fail("SNAPSHOT_HISTORY_CHANGED") {
            workspace.inspectExternalNoteSnapshots(id, next)
        }
    }

    @Test fun zeroByteCorruptSnapshotQuarantinesAndReconstructsOnlyIntoSeparateDirectory() {
        val db = ContentDatabase.open(context, sourceDatabaseName).also { database = it }
        val repo = ContentRepository(db)
        val id = createOwnedRoomNote(repo)
        val original = "数据库正文"
        workspace.publishNote(id, 1L, "markdown", original)
        val notes = requireNotNull(provider.childId("root", "Notes"))
        val stable = "note-" + id + ".md"
        val changed = "外部 Markdown 完整版本".toByteArray(Charsets.UTF_8)
        provider.replaceBytes(notes, stable, changed)
        val hash = WorkspaceGroupProtocol.bytesSha256(changed)
        val snapshot = workspace.captureExternalNoteSnapshot(id, hash, true)
        val snapshotName = snapshot["snapshotName"] as String
        val damaged = byteArrayOf()
        provider.replaceBytes(notes, snapshotName, damaged)
        val observed = WorkspaceGroupProtocol.bytesSha256(damaged)
        val initial = workspace.inspectExternalSnapshotRecovery(id, snapshotName)
        assertEquals("needs_quarantine", initial["state"])
        assertEquals(false, initial["quarantineVerified"])
        assertEquals(false, initial["canReconstructFromStable"])
        provider.resetCounters()
        val preserved = workspace.preserveDamagedExternalSnapshot(id, snapshotName, observed, true)
        assertEquals("isolated_verified", preserved["state"])
        assertEquals("damaged", preserved["kind"])
        assertEquals(false, preserved["authorityActivated"])
        assertEquals(false, preserved["originalsModified"])
        val after = workspace.inspectExternalSnapshotRecovery(id, snapshotName)
        assertEquals("isolated_evidence", after["state"])
        assertEquals(true, after["quarantineVerified"])
        assertEquals(true, after["canReconstructFromStable"])
        assertEquals(false, after["reconstructedVerified"])
        val root = requireNotNull(provider.childId(notes, "ExternalRecovery"))
        val byId = requireNotNull(provider.childId(root, id))
        val byHash = requireNotNull(provider.childId(byId, hash))
        assertEquals(1, provider.childNames(byHash).size)
        val firstAttempt = provider.childNames(byHash).single()
        val attemptId = requireNotNull(provider.childId(byHash, firstAttempt))
        assertArrayEquals(damaged, provider.bytes(requireNotNull(provider.childId(attemptId,
            ExternalSnapshotHistoryPolicy.contentName(
                ExternalSnapshotHistoryPolicy.Kind.DAMAGED, observed)))))
        val recovered = workspace.reconstructExternalSnapshotCopy(
            id, snapshotName, observed, true)
        assertEquals("reconstructed", recovered["kind"])
        assertEquals("isolated_verified", recovered["state"])
        val verified = workspace.inspectExternalSnapshotRecovery(id, snapshotName)
        assertEquals(true, verified["reconstructedVerified"])
        assertEquals(2, verified["attemptCount"])
        assertArrayEquals(damaged,
            provider.bytes(requireNotNull(provider.childId(notes, snapshotName))))
        assertArrayEquals(changed,
            provider.bytes(requireNotNull(provider.childId(notes, stable))))
        assertEquals(original, S01LegacyNoteRoomSnapshot(db).capture().notes.single {
            it.id == id
        }.body)
        provider.resetCounters()
        assertEquals(true, workspace.preserveDamagedExternalSnapshot(
            id, snapshotName, observed, true)["unchanged"])
        assertEquals(true, workspace.reconstructExternalSnapshotCopy(
            id, snapshotName, observed, true)["unchanged"])
        assertEquals(0, provider.creates)
        assertEquals(0, provider.outputOpens)
    }

    @Test fun interruptedQuarantineKeepsOriginalAndUsesNewAttemptWithoutTruncation() {
        val db = ContentDatabase.open(context, sourceDatabaseName).also { database = it }
        val id = createOwnedRoomNote(ContentRepository(db))
        workspace.publishNote(id, 1L, "markdown", "版本一正文")
        val notes = requireNotNull(provider.childId("root", "Notes"))
        val stable = "note-" + id + ".md"
        val sourceBytes = "外部原文".toByteArray(Charsets.UTF_8)
        provider.replaceBytes(notes, stable, sourceBytes)
        val expected = WorkspaceGroupProtocol.bytesSha256(sourceBytes)
        val name = workspace.captureExternalNoteSnapshot(id, expected, true)["snapshotName"] as String
        val corrupted = "bad".toByteArray(Charsets.UTF_8)
        provider.replaceBytes(notes, name, corrupted)
        val actual = WorkspaceGroupProtocol.bytesSha256(corrupted)
        provider.failWriteName = ExternalSnapshotHistoryPolicy.receiptName(
            ExternalSnapshotHistoryPolicy.Kind.DAMAGED, actual)
        fail("GROUP_WRITE_UNCERTAIN") {
            workspace.preserveDamagedExternalSnapshot(id, name, actual, true)
        }
        workspace = DocumentsWorkspace(context)
        val inspection = workspace.inspectExternalSnapshotRecovery(id, name)
        assertEquals(false, inspection["quarantineVerified"])
        assertEquals(1, inspection["attemptCount"])
        provider.resetCounters()
        val retried = workspace.preserveDamagedExternalSnapshot(id, name, actual, true)
        assertEquals("isolated_verified", retried["state"])
        val confirmed = workspace.inspectExternalSnapshotRecovery(id, name)
        assertEquals(true, confirmed["quarantineVerified"])
        assertEquals(2, confirmed["attemptCount"])
        assertEquals(true, (confirmed["attempts"] as List<*>).any {
            (it as Map<*, *>)["state"] in setOf("incomplete", "conflict")
        })
        assertArrayEquals(corrupted, provider.bytes(requireNotNull(provider.childId(notes, name))))
        val changedStable = "又一次外部编辑".toByteArray(Charsets.UTF_8)
        provider.replaceBytes(notes, stable, changedStable)
        fail("SNAPSHOT_RECONSTRUCTION_SOURCE_UNAVAILABLE") {
            workspace.reconstructExternalSnapshotCopy(id, name, actual, true)
        }
        assertEquals(false, workspace.inspectExternalSnapshotRecovery(id, name)
            ["canReconstructFromStable"])
        assertArrayEquals(corrupted,
            provider.bytes(requireNotNull(provider.childId(notes, name))))
    }


    @Test fun quarantiningDamagedRawBytesWorksEvenWhenPrivateExportMappingIsCorrupt() {
        val db = ContentDatabase.open(context, sourceDatabaseName).also { database = it }
        val id = createOwnedRoomNote(ContentRepository(db))
        workspace.publishNote(id, 1L, "markdown", "版本一正文")
        val notes = requireNotNull(provider.childId("root", "Notes"))
        val stable = "note-" + id + ".md"
        val full = "历史外部Markdown".toByteArray(Charsets.UTF_8)
        provider.replaceBytes(notes, stable, full)
        val expected = WorkspaceGroupProtocol.bytesSha256(full)
        val name = workspace.captureExternalNoteSnapshot(id, expected, true)
            ["snapshotName"] as String
        val corrupt = byteArrayOf()
        provider.replaceBytes(notes, name, corrupt)
        val actual = WorkspaceGroupProtocol.bytesSha256(corrupt)
        assertEquals(true, prefs.edit().putString("note:" + id, "{broken-json").commit())
        val state = workspace.inspectExternalSnapshotRecovery(id, name)
        assertEquals(false, state["canReconstructFromStable"])
        assertEquals(false, state["quarantineVerified"])
        val proof = workspace.preserveDamagedExternalSnapshot(id, name, actual, true)
        assertEquals("isolated_verified", proof["state"])
        val saved = workspace.inspectExternalSnapshotRecovery(id, name)
        assertEquals(true, saved["quarantineVerified"])
        assertEquals(false, saved["canReconstructFromStable"])
        fail("INVALID_PROJECTION") {
            workspace.reconstructExternalSnapshotCopy(id, name, actual, true)
        }
        assertArrayEquals(corrupt,
            provider.bytes(requireNotNull(provider.childId(notes, name))))
        assertArrayEquals(full,
            provider.bytes(requireNotNull(provider.childId(notes, stable))))
    }


    @Test fun intactExternalSnapshotReplicaCanRecoverAfterLiveStableFileChanges() {
        val db = ContentDatabase.open(context, sourceDatabaseName).also { database = it }
        val id = createOwnedRoomNote(ContentRepository(db))
        val original = "原始数据库正文"
        workspace.publishNote(id, 1L, "markdown", original)
        val notes = requireNotNull(provider.childId("root", "Notes"))
        val stableName = "note-" + id + ".md"
        val external = "外部版本一\n含额外变化".toByteArray(Charsets.UTF_8)
        provider.replaceBytes(notes, stableName, external)
        val expected = WorkspaceGroupProtocol.bytesSha256(external)
        assertEquals(false, expected == ContentContract.sha256(original))
        val snapshotName = workspace.captureExternalNoteSnapshot(
            id, expected, true)["snapshotName"] as String
        provider.resetCounters()
        val replica = workspace.preserveVerifiedExternalSnapshotReplica(
            id, snapshotName, expected, true)
        assertEquals("replica", replica["kind"])
        assertEquals("isolated_verified", replica["state"])
        assertEquals(true, replica["sourceReadbackVerified"])
        assertEquals(false, replica["authorityActivated"])
        assertEquals(false, replica["originalsModified"])
        assertEquals(true, replica["replicaVerified"])
        assertEquals(2, provider.writeNames.size)
        val folder = requireNotNull(provider.childId(notes, "ExternalRecovery"))
        val entity = requireNotNull(provider.childId(folder, id))
        val version = requireNotNull(provider.childId(entity, expected))
        val attemptName = provider.childNames(version).single()
        val attempt = requireNotNull(provider.childId(version, attemptName))
        val replicaName = ExternalSnapshotHistoryPolicy.contentName(
            ExternalSnapshotHistoryPolicy.Kind.REPLICA, expected)
        assertArrayEquals(external,
            provider.bytes(requireNotNull(provider.childId(attempt, replicaName))))
        provider.resetCounters()
        assertEquals(true, workspace.preserveVerifiedExternalSnapshotReplica(
            id, snapshotName, expected, true)["unchanged"])
        assertEquals(0, provider.outputOpens)
        assertEquals(0, provider.creates)

        val damaged = byteArrayOf()
        provider.replaceBytes(notes, snapshotName, damaged)
        val observed = WorkspaceGroupProtocol.bytesSha256(damaged)
        provider.replaceBytes(notes, stableName, "外部版本二，已不同".toByteArray(Charsets.UTF_8))
        val before = workspace.inspectExternalSnapshotRecovery(id, snapshotName)
        assertEquals(true, before["replicaVerified"])
        assertEquals(false, before["canReconstructFromStable"])
        assertEquals(false, before["canReconstructFromReplica"])
        workspace.preserveDamagedExternalSnapshot(id, snapshotName, observed, true)
        workspace = DocumentsWorkspace(context)
        val ready = workspace.inspectExternalSnapshotRecovery(id, snapshotName)
        assertEquals(true, ready["quarantineVerified"])
        assertEquals(true, ready["replicaVerified"])
        assertEquals(true, ready["canReconstructFromReplica"])
        assertEquals(false, ready["canReconstructFromStable"])
        provider.resetCounters()
        val recovered = workspace.reconstructExternalSnapshotCopy(
            id, snapshotName, observed, true, "replica")
        assertEquals("reconstructed", recovered["kind"])
        assertEquals("replica", recovered["sourceKind"])
        assertEquals(true, recovered["sourceReadbackVerified"])
        assertEquals(false, recovered["originalsModified"])
        val done = workspace.inspectExternalSnapshotRecovery(id, snapshotName)
        assertEquals(true, done["reconstructedVerified"])
        assertArrayEquals(damaged,
            provider.bytes(requireNotNull(provider.childId(notes, snapshotName))))
        assertArrayEquals("外部版本二，已不同".toByteArray(Charsets.UTF_8),
            provider.bytes(requireNotNull(provider.childId(notes, stableName))))
        assertEquals(original,
            S01LegacyNoteRoomSnapshot(db).capture().notes.single { it.id == id }.body)
        provider.resetCounters()
        assertEquals(true, workspace.reconstructExternalSnapshotCopy(
            id, snapshotName, observed, true, "replica")["unchanged"])
        assertEquals(0, provider.creates)
        assertEquals(0, provider.outputOpens)
    }

    @Test fun replicaMissingOrIncorrectNeverPermitsReconstructionFromOldExportBaseline() {
        val db = ContentDatabase.open(context, sourceDatabaseName).also { database = it }
        val id = createOwnedRoomNote(ContentRepository(db))
        val original = "版本一正文"
        workspace.publishNote(id, 1L, "markdown", original)
        workspace.captureExternalNoteBaseline(id, ContentContract.sha256(original), true, db)
        val notes = requireNotNull(provider.childId("root", "Notes"))
        val stableName = "note-" + id + ".md"
        val external = "外部新版本".toByteArray(Charsets.UTF_8)
        provider.replaceBytes(notes, stableName, external)
        val hash = WorkspaceGroupProtocol.bytesSha256(external)
        val snapshotName = workspace.captureExternalNoteSnapshot(
            id, hash, true)["snapshotName"] as String
        assertEquals(false, hash == ContentContract.sha256(original))
        provider.replaceBytes(notes, snapshotName, "bad".toByteArray(Charsets.UTF_8))
        val observed = WorkspaceGroupProtocol.bytesSha256("bad".toByteArray(Charsets.UTF_8))
        workspace.preserveDamagedExternalSnapshot(id, snapshotName, observed, true)
        provider.replaceBytes(notes, stableName, "后续编辑".toByteArray(Charsets.UTF_8))
        val inspected = workspace.inspectExternalSnapshotRecovery(id, snapshotName)
        assertEquals(false, inspected["canReconstructFromStable"])
        assertEquals(false, inspected["canReconstructFromReplica"])
        fail("SNAPSHOT_REPLICA_UNAVAILABLE") {
            workspace.reconstructExternalSnapshotCopy(id, snapshotName, observed, true, "replica")
        }
        fail("SNAPSHOT_RECONSTRUCTION_SOURCE_INVALID") {
            workspace.reconstructExternalSnapshotCopy(id, snapshotName, observed, true, "baseline")
        }
        assertEquals(false, workspace.inspectExternalSnapshotRecovery(id, snapshotName)
            ["reconstructedVerified"])
    }

    @Test fun interruptedReplicaProofIsRetainedAndRetryCreatesFreshIsolatedAttempt() {
        val db = ContentDatabase.open(context, sourceDatabaseName).also { database = it }
        val id = createOwnedRoomNote(ContentRepository(db))
        workspace.publishNote(id, 1L, "markdown", "版本一正文")
        val notes = requireNotNull(provider.childId("root", "Notes"))
        val source = "外部正文完整版本".toByteArray(Charsets.UTF_8)
        provider.replaceBytes(notes, "note-" + id + ".md", source)
        val hash = WorkspaceGroupProtocol.bytesSha256(source)
        val snapshot = workspace.captureExternalNoteSnapshot(id, hash, true)
            ["snapshotName"] as String
        provider.failWriteName = ExternalSnapshotHistoryPolicy.receiptName(
            ExternalSnapshotHistoryPolicy.Kind.REPLICA, hash)
        fail("GROUP_WRITE_UNCERTAIN") {
            workspace.preserveVerifiedExternalSnapshotReplica(id, snapshot, hash, true)
        }
        val root = requireNotNull(provider.childId(notes, "ExternalRecovery"))
        val entity = requireNotNull(provider.childId(root, id))
        val version = requireNotNull(provider.childId(entity, hash))
        assertEquals(1, provider.childNames(version).size)
        val failedName = provider.childNames(version).single()
        val failedId = requireNotNull(provider.childId(version, failedName))
        val partialProof = provider.bytes(requireNotNull(provider.childId(failedId,
            ExternalSnapshotHistoryPolicy.receiptName(
                ExternalSnapshotHistoryPolicy.Kind.REPLICA, hash))))
        workspace = DocumentsWorkspace(context)
        provider.resetCounters()
        val next = workspace.preserveVerifiedExternalSnapshotReplica(id, snapshot, hash, true)
        assertEquals("isolated_verified", next["state"])
        assertEquals(false, next["unchanged"])
        assertEquals(2, provider.childNames(version).size)
        assertArrayEquals(partialProof, provider.bytes(requireNotNull(provider.childId(failedId,
            ExternalSnapshotHistoryPolicy.receiptName(
                ExternalSnapshotHistoryPolicy.Kind.REPLICA, hash)))))
        provider.resetCounters()
        assertEquals(true, workspace.preserveVerifiedExternalSnapshotReplica(
            id, snapshot, hash, true)["unchanged"])
        assertEquals(0, provider.outputOpens)
        assertEquals(0, provider.creates)
    }

}
