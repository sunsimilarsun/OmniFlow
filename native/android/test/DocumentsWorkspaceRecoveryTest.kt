package dev.omniflow.omniflow.content

import android.content.Context
import android.content.ContentResolver
import android.content.Intent
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsProvider
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowContentResolver
import java.io.File

/** Runs the production workspace APIs against an isolated file-backed test
 * DocumentsProvider. This verifies retry/control-flow integrity, not real
 * Android provider durability, process death or cross-process CAS. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE,
    shadows = [DocumentsWorkspaceRecoveryTest.FixtureContentResolver::class])
internal class DocumentsWorkspaceRecoveryTest {
    @get:Rule val temporary = TemporaryFolder()
    private lateinit var context: Context
    private lateinit var provider: FixtureProvider
    private lateinit var workspace: DocumentsWorkspace
    private val body = "retained markdown bytes\n"
    private val digest = ContentContract.sha256(body)
    private val target = WorkspaceFileLedger.Target(
        "notes", "550e8400-e29b-41d4-a716-446655440000",
        "Notes/note-550e8400-e29b-41d4-a716-446655440000.md",
        1L, "a".repeat(64), "note.v2")
    private val restoreKey get() =
        "workspace_restore_pending:${target.module}:${target.idHash}"
    private val prefs get() = context.getSharedPreferences(
        "omniflow_documents_workspace_v1", Context.MODE_PRIVATE)

    @Before fun prepare() {
        context = ApplicationProvider.getApplicationContext()
        prefs.edit().clear().commit()
        provider = FixtureProvider(temporary.root)
        provider.attachInfo(context, ProviderInfo().apply {
            authority = AUTHORITY
            exported = true
            grantUriPermissions = true
            readPermission = "android.permission.MANAGE_DOCUMENTS"
            writePermission = "android.permission.MANAGE_DOCUMENTS"
        })
        ShadowContentResolver.registerProviderInternal(AUTHORITY, provider)
        workspace = DocumentsWorkspace(context)
        workspace.adoptTree(
            DocumentsContract.buildTreeDocumentUri(AUTHORITY, "root"),
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        provider.resetCounters()
    }

    private fun ledger(): String {
        var parent = "root"
        for (name in listOf(".omniflow", "Records", target.module,
                target.idHash.take(2), target.idHash)) {
            parent = provider.directory(parent, name)
        }
        return parent
    }

    private fun append(directory: String, source: WorkspaceFileLedger.Target,
                       parent: WorkspaceFileLedger.Head?): WorkspaceFileLedger.Head {
        val entry = WorkspaceFileLedger.next(source, parent, digest)
        provider.file(directory, entry.stageName, body.toByteArray())
        provider.file(directory, WorkspaceFileLedger.headName(entry),
            WorkspaceFileLedger.encode(entry).toByteArray())
        return WorkspaceFileLedger.Head(entry, WorkspaceFileLedger.headSha256(entry),
            WorkspaceFileLedger.headName(entry))
    }

    private fun stable(content: String = body): String = provider.file(
        provider.directory("root", "Notes"), target.logicalPath.substringAfterLast("/"),
        content.toByteArray())

    private fun fail(code: String, block: () -> Unit) {
        val failure = try { block(); null } catch (e: DocumentsFailure) { e }
        assertEquals(code, failure?.code)
    }

    @Test fun completedRestorePendingCanFinishReadOnlyAfterWorkspaceRecreation() {
        val head = append(ledger(), target, null)
        val originalId = stable()
        // Exact durable state after stable readback, before clearing the intent.
        assertTrue(prefs.edit().putString(restoreKey, head.sha256 + "|" + digest).commit())
        workspace = DocumentsWorkspace(context)
        provider.resetCounters()

        val receipt = workspace.workspaceRestoreStable(target, head.sha256, true)

        assertEquals("stable_restored_observation", receipt["state"])
        assertEquals(true, receipt["unchanged"])
        assertFalse(prefs.contains(restoreKey))
        assertEquals(0, provider.outputOpens)
        assertEquals(0, provider.creates)
        assertArrayEquals(body.toByteArray(), provider.bytes(originalId))
        assertArrayEquals(body.toByteArray(), workspace.workspaceReadVerified(target)["content"] as ByteArray)
    }

    @Test fun pendingRestoreNeverOverwritesExternalDifferentBytes() {
        val head = append(ledger(), target, null)
        val originalId = stable("external editor wins\n")
        assertTrue(prefs.edit().putString(restoreKey, head.sha256 + "|" + digest).commit())
        provider.resetCounters()

        fail("RESTORE_UNCERTAIN") { workspace.workspaceRestoreStable(target, head.sha256, true) }

        assertTrue(prefs.contains(restoreKey))
        assertEquals(0, provider.outputOpens)
        assertEquals(0, provider.creates)
        assertArrayEquals("external editor wins\n".toByteArray(), provider.bytes(originalId))
    }

    @Test fun matchingExistingFileWithoutRestoreIntentIsNotAdopted() {
        val head = append(ledger(), target, null)
        val originalId = stable()
        provider.resetCounters()

        fail("STABLE_EXISTS_NO_OVERWRITE") {
            workspace.workspaceRestoreStable(target, head.sha256, true)
        }

        assertFalse(prefs.contains(restoreKey))
        assertEquals(0, provider.outputOpens)
        assertArrayEquals(body.toByteArray(), provider.bytes(originalId))
    }

    @Test fun missingStableStillUsesCreateOnlyRestore() {
        val head = append(ledger(), target, null)
        provider.resetCounters()

        val receipt = workspace.workspaceRestoreStable(target, head.sha256, true)

        assertEquals(false, receipt["unchanged"])
        assertEquals(1, provider.creates)
        assertEquals(1, provider.outputOpens)
        assertFalse(prefs.contains(restoreKey))
        assertArrayEquals(body.toByteArray(), workspace.workspaceReadVerified(target)["content"] as ByteArray)
    }

    @Test fun corruptedReferencedStageRemainsAvailableForEvidencePreservation() {
        val directory = ledger()
        val head = append(directory, target, null)
        stable()
        provider.replaceBytes(directory, head.entry.stageName, "damaged bytes".toByteArray())
        provider.resetCounters()

        val inspection = workspace.workspaceInspectRecovery(target)

        assertEquals("STAGE_CHANGED", inspection["lastErrorCode"])
        val candidates = inspection["candidates"] as List<*>
        val damaged = candidates.filterIsInstance<Map<*, *>>().single {
            it["name"] == head.entry.stageName
        }
        assertEquals("damaged_or_partial", damaged["state"])
        assertEquals(true, damaged["preservationAllowed"])
        assertEquals(ContentContract.sha256("damaged bytes"), damaged["observedSha256"])
        assertEquals(0, provider.outputOpens)
    }

    private fun secondEpoch(firstSourceRevision: Long): WorkspaceFileLedger.Target {
        val directory = ledger()
        var head: WorkspaceFileLedger.Head? = null
        for (revision in 1L..256L) head = append(directory, target.copy(sourceRevision = revision), head)
        val epochs = provider.directory(directory, "epochs")
        val second = provider.directory(epochs, WorkspaceFileEpochs.epochDir(2))
        val anchor = WorkspaceFileEpochs.fromPrevious(target.copy(sourceRevision = 256L), 2, head!!)
        provider.file(second, WorkspaceFileEpochs.anchorName(anchor),
            WorkspaceFileEpochs.encode(anchor).toByteArray())
        val first = append(second, target.copy(sourceRevision = firstSourceRevision), null)
        append(second, target.copy(sourceRevision = 258L), first)
        stable()
        provider.resetCounters()
        return target.copy(sourceRevision = 258L)
    }

    @Test fun laterHighRevisionDoesNotHideFirstRevisionRollbackAcrossEpochs() {
        val latest = secondEpoch(1L)

        fail("HEAD_CHAIN_CONFLICT") { workspace.workspaceListSnapshot(latest) }
        assertEquals("conflict", workspace.workspaceReconcile(latest)["authorityState"])
        assertEquals(0, provider.outputOpens)
    }

    @Test fun nextEpochCanStartStrictlyAfterArchivedRevision() {
        val latest = secondEpoch(257L)

        val snapshot = workspace.workspaceListSnapshot(latest)

        assertEquals("staged", snapshot["authorityState"])
        assertEquals(258L, snapshot["globalGeneration"])
        assertEquals(0, provider.outputOpens)
        assertArrayEquals(body.toByteArray(), workspace.workspaceReadVerified(latest)["content"] as ByteArray)
    }

    @Test fun brandNewFileNotesSearchUtf8BodyAndTagsWithoutRoom() {
        val id = "550e8400-e29b-41d4-a716-446655440011"
        val another = "550e8400-e29b-41d4-a716-446655440012"
        val saved = workspace.createPrimaryNote(
            id, 100L, "数学备忘录", "函数的单调性与导数", listOf("复习", "重点"))
        assertEquals("file_primary", saved["state"])
        workspace.createPrimaryNote(
            another, 101L, "购物清单", "Milk and Bread", listOf("生活"))
        provider.resetCounters()

        val result = workspace.searchPrimaryNotes("单调性", null, 10)
        assertEquals("file_primary_search_page", result["state"])
        assertEquals("file", result["authority"])
        assertEquals("literal_unicode", result["matchMode"])
        assertEquals(true, result["complete"])
        assertEquals(2, result["scannedThisPage"])
        assertEquals(2, result["totalCandidates"])
        assertEquals(false, result["hasMore"])
        val items = result["items"] as List<*>
        assertEquals(1, items.size)
        val found = items.single() as Map<*, *>
        assertEquals(id, found["itemId"])
        assertEquals("数学备忘录", found["title"])
        assertTrue((found["snippet"] as String).contains("单调性"))
        assertEquals(true, result["sourceFreshnessChecked"])

        val tags = workspace.searchPrimaryNotes("重点", null, 10)
        assertEquals(listOf(id), (tags["items"] as List<*>)
            .map { (it as Map<*, *>)["itemId"] })
        val latin = workspace.searchPrimaryNotes("MILK", null, 10)
        assertEquals(listOf(another), (latin["items"] as List<*>)
            .map { (it as Map<*, *>)["itemId"] })
        val mixed = workspace.searchPrimaryNotes("数学 单调性", null, 10)
        assertEquals(listOf(id), (mixed["items"] as List<*>)
            .map { (it as Map<*, *>)["itemId"] })
        assertEquals(0, provider.creates)
        assertEquals(0, provider.outputOpens)
    }

    @Test fun fileNoteSearchCanPageAcrossEmptyMatchesWithoutFalseCompletion() {
        val last = "550e8400-e29b-41d4-a716-00000000000b"
        for (i in 1..11) {
            val id = "550e8400-e29b-41d4-a716-" +
                i.toString(16).padStart(12, '0')
            val body = if (i == 11) "唯一 needle 正文" else "无匹配正文"
            workspace.createPrimaryNote(id, i.toLong(), "新笔记 $i", body, emptyList())
        }
        provider.resetCounters()
        val first = workspace.searchPrimaryNotes("needle", null, 10)
        assertEquals(emptyList<Any>(), first["items"])
        assertEquals(10, first["scannedThisPage"])
        assertEquals(true, first["hasMore"])
        assertEquals(false, first["complete"])
        val next = first["nextCursor"] as String
        val second = workspace.searchPrimaryNotes("needle", next, 10)
        assertEquals(1, second["scannedThisPage"])
        assertEquals(false, second["hasMore"])
        assertEquals(true, second["complete"])
        assertEquals(last, ((second["items"] as List<*>).single() as Map<*, *>)["itemId"])
        assertEquals(0, provider.outputOpens)
        assertEquals(0, provider.creates)
        fail("PRIMARY_SEARCH_QUERY_INVALID") { workspace.searchPrimaryNotes("", null, 10) }
        fail("PRIMARY_SEARCH_QUERY_INVALID") { workspace.searchPrimaryNotes("a\nb", null, 10) }
        fail("CATALOG_INVALID") { workspace.searchPrimaryNotes("needle", null, 11) }
        val fresh = workspace.createPrimaryNote(
            "550e8400-e29b-41d4-a716-00000000000c", 12L,
            "新插入的笔记", "正文", emptyList())
        assertEquals("file", fresh["authority"])
        fail("CATALOG_CHANGED") { workspace.searchPrimaryNotes("needle", next, 10) }
    }

    @Test fun externallyModifiedPrimaryMarkdownFailsFileSearchClosedWithoutRoomFallback() {
        val id = "550e8400-e29b-41d4-a716-446655440011"
        workspace.createPrimaryNote(id, 100L, "文件来源", "原始正文", emptyList())
        val originalNotes = requireNotNull(provider.childId("root", "Notes"))
        val dir = requireNotNull(provider.childId(originalNotes, "Fresh"))
        val raw = provider.childNames(dir).single {
            it.startsWith("note-$id-v1-") && it.endsWith(".md")
        }
        provider.replaceBytes(dir, raw, "被外部直接覆盖".toByteArray(Charsets.UTF_8))
        provider.resetCounters()
        fail("PRIMARY_FILE_CONFLICT") { workspace.searchPrimaryNotes("来源", null, 10) }
        assertEquals(0, provider.outputOpens)
        assertEquals(0, provider.creates)
        assertArrayEquals("被外部直接覆盖".toByteArray(Charsets.UTF_8),
            provider.bytes(requireNotNull(provider.childId(dir, raw))))
    }

    @Test fun freshNoteCatalogDoesNotReadOrAdoptPreexistingFilesInLegacyNotesRoot() {
        val legacyId = "550e8400-e29b-41d4-a716-446655440088"
        val rootNotes = requireNotNull(provider.childId("root", "Notes"))
        val oldFile = "note-$legacyId-primary-g1-0000000000000000.json"
        provider.file(rootNotes, oldFile, "untrusted old marker".toByteArray())
        provider.resetCounters()
        val first = workspace.listPrimaryNotes(null, 10)
        assertEquals("file_primary_catalog", first["state"])
        assertEquals(0, first["total"])
        assertEquals(emptyList<Any>(), first["items"])
        val search = workspace.searchPrimaryNotes("old", null, 10)
        assertEquals(emptyList<Any>(), search["items"])
        assertEquals(0, search["totalCandidates"])
        assertEquals(0, provider.creates)
        assertEquals(0, provider.outputOpens)

        // The new namespace lazily creates only Notes/Fresh; even if a
        // previously used UUID appears in old files, no original is adopted.
        val created = workspace.createPrimaryNote(
            legacyId, 10L, "全新文件笔记", "全新正文", emptyList())
        assertEquals("file_primary", created["state"])
        val fresh = requireNotNull(provider.childId(rootNotes, "Fresh"))
        assertEquals(true, provider.childNames(fresh).any {
            it.startsWith("note-$legacyId-primary-")
        })
        assertArrayEquals("untrusted old marker".toByteArray(),
            provider.bytes(requireNotNull(provider.childId(rootNotes, oldFile))))
        assertEquals(1, workspace.listPrimaryNotes(null, 10)["total"])
    }


    @Test fun freshNotesBackupRestoresRealReadableMarkdownAfterEmptyScope() {
        val id = "550e8400-e29b-41d4-a716-446655440201"
        val first = workspace.createPrimaryNote(id, 100L, "函数", "导数与单调性", listOf("复习"))
        workspace.updatePrimaryNote(id, 1L, first["commitSha256"] as String,
            101L, "函数", "导数与单调性，第二次编辑", listOf("复习"), null)
        val exported = workspace.exportFreshNotesBackup(true)
        assertEquals("fresh_backup_exported", exported["state"])
        assertEquals(true, exported["readBackVerified"])
        assertEquals(1, exported["noteCount"])
        assertEquals(4, exported["fileCount"])
        val backups = workspace.listFreshNotesBackups()["items"] as List<*>
        assertEquals("verified", (backups.single() as Map<*, *>)["state"])

        val notes = requireNotNull(provider.childId("root", "Notes"))
        val fresh = requireNotNull(provider.childId(notes, "Fresh"))
        provider.childNames(fresh).toList().forEach { provider.removeChild(fresh, it) }
        provider.resetCounters()
        assertEquals(0, workspace.listPrimaryNotes(null, 10)["total"])
        val restored = workspace.restoreFreshNotesBackup(
            exported["backupName"] as String, exported["archiveSha256"] as String, true)
        assertEquals("fresh_backup_restored_verified", restored["state"])
        assertEquals(true, restored["readBackVerified"])
        assertEquals(true, restored["emptyTargetProven"])
        assertEquals("file", restored["authority"])
        assertEquals(1, workspace.listPrimaryNotes(null, 10)["total"])
        assertEquals("导数与单调性，第二次编辑", workspace.readPrimaryNote(id)["body"])
        assertEquals(1, (workspace.searchPrimaryNotes("单调性", null, 10)["items"] as List<*>).size)

        provider.resetCounters()
        val retry = workspace.restoreFreshNotesBackup(
            exported["backupName"] as String, exported["archiveSha256"] as String, true)
        assertEquals(true, retry["unchanged"])
        assertEquals(false, retry["emptyTargetProven"])
        assertEquals(0, provider.outputOpens)
        assertEquals(0, provider.creates)
    }

    @Test fun freshBackupRefusesExternalChangesAndDoesNotCreateZip() {
        val id = "550e8400-e29b-41d4-a716-446655440202"
        workspace.createPrimaryNote(id, 100L, "外部编辑", "原始内容", emptyList())
        val notes = requireNotNull(provider.childId("root", "Notes"))
        val fresh = requireNotNull(provider.childId(notes, "Fresh"))
        val payload = provider.childNames(fresh).single { it.endsWith(".md") }
        provider.replaceBytes(fresh, payload, "被外部编辑过".toByteArray())
        provider.resetCounters()
        fail("FRESH_BACKUP_MARKDOWN_CHANGED") { workspace.exportFreshNotesBackup(true) }
        assertEquals(0, provider.creates)
        assertEquals(0, provider.outputOpens)
    }

    @Test fun freshRestoreNeverOverwritesNonemptyTargetOrOtherDocuments() {
        val id = "550e8400-e29b-41d4-a716-446655440203"
        workspace.createPrimaryNote(id, 100L, "第一份", "原始正文", emptyList())
        val exported = workspace.exportFreshNotesBackup(true)
        val notes = requireNotNull(provider.childId("root", "Notes"))
        val fresh = requireNotNull(provider.childId(notes, "Fresh"))
        provider.file(fresh, "notes-private-extra.md", "用户独立资料".toByteArray())
        provider.resetCounters()
        fail("FRESH_BACKUP_TARGET_NOT_EMPTY") {
            workspace.restoreFreshNotesBackup(
                exported["backupName"] as String,
                exported["archiveSha256"] as String, true)
        }
        assertEquals(0, provider.creates)
        assertEquals(0, provider.outputOpens)
        assertArrayEquals("用户独立资料".toByteArray(),
            provider.bytes(requireNotNull(provider.childId(fresh, "notes-private-extra.md"))))
    }

    @Test fun freshRestoreInterruptionKeepsIntentAndCompletesExactRetry() {
        val id = "550e8400-e29b-41d4-a716-446655440204"
        workspace.createPrimaryNote(id, 100L, "重试", "原始正文", emptyList())
        val exported = workspace.exportFreshNotesBackup(true)
        val notes = requireNotNull(provider.childId("root", "Notes"))
        val fresh = requireNotNull(provider.childId(notes, "Fresh"))
        val names = provider.childNames(fresh).toList()
        names.forEach { provider.removeChild(fresh, it) }
        val marker = names.single { it.endsWith(".json") }
        provider.failWriteName = marker
        fail("GROUP_WRITE_UNCERTAIN") {
            workspace.restoreFreshNotesBackup(
                exported["backupName"] as String, exported["archiveSha256"] as String, true)
        }
        assertTrue(prefs.contains("fresh_notes_restore_pending"))
        // Uncertain/partial marker is retained rather than truncated by retry.
        provider.resetCounters()
        fail("FRESH_BACKUP_TARGET_NOT_EMPTY") {
            workspace.restoreFreshNotesBackup(
                exported["backupName"] as String, exported["archiveSha256"] as String, true)
        }
        assertEquals(0, provider.outputOpens)
    }


    @Test fun externalMarkdownWorkingFileRoundtripOnlyImportsAfterConfirmedReview() {
        val id = "550e8400-e29b-41d4-a716-446655440205"
        val original = workspace.createPrimaryNote(id, 100L, "可外部编辑", "原正文", listOf("中文"))
        val opened = workspace.openExternalPrimaryNote(id)
        assertEquals("external_in_sync", opened["state"])
        assertTrue((opened["contentUri"] as String).startsWith("content://"))
        val notes = requireNotNull(provider.childId("root", "Notes"))
        val fresh = requireNotNull(provider.childId(notes, "Fresh"))
        val stable = "note-$id-external.md"
        val before = String(provider.bytes(requireNotNull(provider.childId(fresh, stable))))
        assertTrue(before.endsWith("原正文"))
        // External editor touches only the stable working copy, not immutable history.
        provider.replaceBytes(fresh, stable,
            before.removeSuffix("原正文").plus("外部编辑后的中文正文").toByteArray())
        val review = workspace.inspectExternalPrimaryNote(id)
        assertEquals("external_body_changed", review["state"])
        assertEquals("原正文", workspace.readPrimaryNote(id)["body"])
        assertEquals("外部编辑后的中文正文", review["externalBody"])
        provider.resetCounters()
        fail("CONFIRMATION_REQUIRED") {
            workspace.importExternalPrimaryNote(id, 1L, original["commitSha256"] as String,
                review["externalSha256"] as String, 101L, false)
        }
        assertEquals(0, provider.creates)
        val imported = workspace.importExternalPrimaryNote(id,
            review["revision"] as Long, review["commitSha256"] as String,
            review["externalSha256"] as String, 101L, true)
        assertEquals(true, imported["externalImported"])
        assertEquals("外部编辑后的中文正文", workspace.readPrimaryNote(id)["body"])
        assertEquals("external_in_sync", workspace.inspectExternalPrimaryNote(id)["state"])
        val exported = workspace.exportFreshNotesBackup(true)
        assertEquals(true, exported["readBackVerified"])
    }

    @Test fun foreignExternalMetadataAndRacingHashFailClosedWithoutTruncation() {
        val id = "550e8400-e29b-41d4-a716-446655440206"
        workspace.createPrimaryNote(id, 100L, "标题", "初始正文", emptyList())
        workspace.openExternalPrimaryNote(id)
        val notes = requireNotNull(provider.childId("root", "Notes"))
        val fresh = requireNotNull(provider.childId(notes, "Fresh"))
        val stable = "note-$id-external.md"
        val original = String(provider.bytes(requireNotNull(provider.childId(fresh, stable))))
        provider.replaceBytes(fresh, stable,
            original.replace("title: \"标题\"", "title: \"恶意修改\"").toByteArray())
        provider.resetCounters()
        fail("PRIMARY_EXTERNAL_METADATA_CONFLICT") { workspace.inspectExternalPrimaryNote(id) }
        assertEquals(0, provider.outputOpens)
        assertEquals(0, provider.creates)
        provider.replaceBytes(fresh, stable,
            original.removeSuffix("初始正文").plus("外部修改").toByteArray())
        val reviewed = workspace.inspectExternalPrimaryNote(id)
        provider.replaceBytes(fresh, stable,
            original.removeSuffix("初始正文").plus("再次外部修改").toByteArray())
        provider.resetCounters()
        fail("PRIMARY_EXTERNAL_CHANGED") {
            workspace.importExternalPrimaryNote(id,
                reviewed["revision"] as Long, reviewed["commitSha256"] as String,
                reviewed["externalSha256"] as String, 101L, true)
        }
        assertEquals(0, provider.outputOpens)
        assertEquals(0, provider.creates)
        assertEquals("初始正文", workspace.readPrimaryNote(id)["body"])
    }


    @Test fun freshBackupCanRestoreIntoSeparatelyGrantedEmptyWorkspace() {
        val id = "550e8400-e29b-41d4-a716-446655440207"
        workspace.createPrimaryNote(id, 100L, "跨工作区", "原始文件保持不变", listOf("开放"))
        val exported = workspace.exportFreshNotesBackup(true)
        val backupName = exported["backupName"] as String
        val oldBackups = requireNotNull(provider.childId("root", "Backups"))
        val zipCopy = provider.bytes(requireNotNull(provider.childId(oldBackups, backupName)))
        val oldNotes = requireNotNull(provider.childId("root", "Notes"))
        val oldFresh = requireNotNull(provider.childId(oldNotes, "Fresh"))
        val originalNames = provider.childNames(oldFresh).sorted()
        val originalBytes = originalNames.associateWith {
            provider.bytes(requireNotNull(provider.childId(oldFresh, it)))
        }

        val newSelected = provider.directory("root", "NewDocuments")
        workspace.adoptTree(
            DocumentsContract.buildTreeDocumentUri(AUTHORITY, newSelected),
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            allowFreshWorkspaceSwitch = true)
        val newRoot = requireNotNull(provider.childId(newSelected, "OmniFlow"))
        val newBackups = requireNotNull(provider.childId(newRoot, "Backups"))
        provider.file(newBackups, backupName, zipCopy)
        workspace = DocumentsWorkspace(context)
        provider.resetCounters()
        assertEquals(0, workspace.listPrimaryNotes(null, 10)["total"])
        val restored = workspace.restoreFreshNotesBackup(
            backupName, exported["archiveSha256"] as String, true)
        assertEquals("fresh_backup_restored_verified", restored["state"])
        assertEquals(true, restored["emptyTargetProven"])
        assertEquals("原始文件保持不变", workspace.readPrimaryNote(id)["body"])
        assertEquals(originalNames, provider.childNames(oldFresh).sorted())
        for ((name, value) in originalBytes) {
            assertArrayEquals(value, provider.bytes(
                requireNotNull(provider.childId(oldFresh, name))))
        }
    }

    class FixtureProvider(private val storage: File) : DocumentsProvider() {
        private data class Record(val id: String, val parent: String?, val name: String,
                                  val mime: String, val file: File?)
        private val records = linkedMapOf("root" to Record(
            "root", null, "OmniFlow", DocumentsContract.Document.MIME_TYPE_DIR, null))
        private var nextDocumentId = 1L
        var outputOpens = 0
            private set
        var creates = 0
            private set
        val writeNames = mutableListOf<String>()
        var failWriteName: String? = null
        var truncateNextReadName: String? = null
        fun resetCounters() { outputOpens = 0; creates = 0; writeNames.clear() }
        fun bytes(id: String): ByteArray = records.getValue(id).file!!.readBytes()
        fun childId(parent: String, name: String): String? =
            records.values.singleOrNull { it.parent == parent && it.name == name }?.id
        fun childNames(parent: String): List<String> = records.values.filter { it.parent == parent }.map { it.name }
        fun removeChild(parent: String, name: String) {
            records.values.singleOrNull { it.parent == parent && it.name == name }?.let { records.remove(it.id) }
        }
        fun replaceBytes(parent: String, name: String, content: ByteArray) {
            records.values.single { it.parent == parent && it.name == name }.file!!.writeBytes(content)
        }
        fun directory(parent: String, name: String): String =
            records.values.singleOrNull { it.parent == parent && it.name == name }?.id
                ?: add(parent, name, DocumentsContract.Document.MIME_TYPE_DIR, null)
        fun file(parent: String, name: String, content: ByteArray): String =
            add(parent, name, "text/plain", content)
        private fun add(parent: String, name: String, mime: String, bytes: ByteArray?): String {
            // Document IDs are provider identities, not positions in a live
            // directory. Deleting notes must never reuse/overwrite a ZIP ID.
            val id = "document-${nextDocumentId++}"
            val file = if (mime == DocumentsContract.Document.MIME_TYPE_DIR) null
                else File(storage, id).also { it.writeBytes(bytes ?: byteArrayOf()) }
            records[id] = Record(id, parent, name, mime, file)
            return id
        }
        override fun onCreate() = true
        override fun createDocument(parentDocumentId: String, mimeType: String,
                                    displayName: String): String {
            creates++
            return add(parentDocumentId, displayName, mimeType, null)
        }
        override fun queryRoots(projection: Array<out String>?): Cursor =
            MatrixCursor(projection ?: arrayOf(DocumentsContract.Root.COLUMN_ROOT_ID))
        override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor =
            cursor(projection, listOfNotNull(records[documentId]))
        override fun queryChildDocuments(parentDocumentId: String,
            projection: Array<out String>?, sortOrder: String?): Cursor =
            cursor(projection, records.values.filter { it.parent == parentDocumentId })
        override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean = true
        private fun cursor(projection: Array<out String>?, rows: List<Record>): Cursor {
            val columns = projection ?: arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_FLAGS)
            return MatrixCursor(columns).apply {
                for (record in rows) addRow(columns.map { column -> when (column) {
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID -> record.id
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME -> record.name
                    DocumentsContract.Document.COLUMN_MIME_TYPE -> record.mime
                    DocumentsContract.Document.COLUMN_FLAGS ->
                        DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE or
                            DocumentsContract.Document.FLAG_SUPPORTS_WRITE
                    else -> null
                } }.toTypedArray())
            }
        }
        override fun openDocument(documentId: String, mode: String,
                                  signal: CancellationSignal?): ParcelFileDescriptor {
            val record = records.getValue(documentId)
            val targetFile = requireNotNull(record.file)
            if (mode.contains('w')) {
                outputOpens++
                writeNames += record.name
                if (failWriteName == record.name) {
                    failWriteName = null
                    throw java.io.FileNotFoundException("injected write interruption")
                }
            } else if (truncateNextReadName == record.name && targetFile.length() > 0L) {
                truncateNextReadName = null
                targetFile.writeBytes(targetFile.readBytes().dropLast(1).toByteArray())
            }
            return ParcelFileDescriptor.open(targetFile,
                ParcelFileDescriptor.parseMode(mode))
        }
    }

    // Android transports legacy query arguments through the Bundle overload.
    // Robolectric 4.14 calls the final, unsupported legacy DocumentsProvider
    // overload directly. Restore only that transport adaptation in this test;
    // the real DocumentsProvider still validates URIs and tree relationships.
    @Implements(ContentResolver::class)
    class FixtureContentResolver : ShadowContentResolver() {
        @Implementation
        override fun query(uri: Uri, projection: Array<out String>?,
            selection: String?, selectionArgs: Array<out String>?,
            sortOrder: String?): Cursor? {
            val arguments = Bundle().apply {
                putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
                putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS,
                    selectionArgs?.map { it }?.toTypedArray())
                putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, sortOrder)
            }
            return super.query(uri, projection, arguments, null)
        }
    }

    companion object { private const val AUTHORITY = "dev.omniflow.test.recovery" }
}
