package dev.omniflow.omniflow.content

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import org.json.JSONObject

internal class DocumentsFailure(val code: String) : RuntimeException(code)

/**
 * SAF files are an opt-in projection of B05 Room notes, never another note DB.
 * No absolute paths, broad storage permissions, network or Router initialization.
 */
internal class DocumentsWorkspace(private val context: Context) : WorkspaceFilePort {
    private val maxPortableBytes = 6 * 1024 * 1024
    // Existing S01 note-primary writer is serialized independently from legacy B05.
    private val primaryNoteLock = Any()
    private val resolver get() = context.contentResolver
    private val prefs by lazy {
        context.getSharedPreferences("omniflow_documents_workspace_v1", Context.MODE_PRIVATE)
    }
    private data class Node(val id: String, val name: String, val mime: String, val flags: Int)
    private data class Scope(val tree: Uri, val root: Node, val notes: Node)
    private val columns = arrayOf(
        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        DocumentsContract.Document.COLUMN_MIME_TYPE,
        DocumentsContract.Document.COLUMN_FLAGS
    )
    private val folders = listOf("Notes", "Tasks", "Exports", "Attachments", "Backups")

    @Synchronized fun status(): Map<String, Any?> {
        val count = prefs.all.keys.count { it.startsWith("note:") }
        val pending = prefs.all.keys.count { it.startsWith("pending:") }
        val migration = prefs.all.keys.count { it.startsWith("migration:") }
        val migrationPending = prefs.all.keys.count { it.startsWith("migration_pending:") }
        val commitPending = prefs.all.keys.count { it.startsWith("candidate_commit_pending:") }
        val primaryCount = prefs.all.keys.count { it.startsWith("primary_note:") }
        val primaryPending = prefs.all.keys.count { it.startsWith("primary_note_pending:") }
        val orphanPreservePending = prefs.all.keys.count {
            it.startsWith("note_orphan_preserve_pending:")
        }
        if (prefs.getString("treeUri", null) == null) {
            return mapOf("state" to "unconfigured", "exportedCount" to count, "pendingCount" to pending, "migrationCandidates" to migration,
                "migrationPending" to migrationPending,
                "candidateCommitPending" to commitPending,
                "primaryNotes" to primaryCount, "primaryPending" to primaryPending,
                "noteOrphanPreservePending" to orphanPreservePending)
        }
        return try {
            val scope = access(false)
            val writable = resolver.persistedUriPermissions.any {
                it.uri == scope.tree && it.isWritePermission
            } && scope.notes.flags and DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE != 0
            mapOf("state" to if (writable) "available" else "read_only",
                "location" to (scope.root.name + "/Notes"),
                "exportedCount" to count, "pendingCount" to pending, "migrationCandidates" to migration,
                "migrationPending" to migrationPending,
                "candidateCommitPending" to commitPending,
                "primaryNotes" to primaryCount, "primaryPending" to primaryPending,
                "noteOrphanPreservePending" to orphanPreservePending)
        } catch (e: DocumentsFailure) {
            mapOf("state" to e.code.lowercase(Locale.ROOT),
                "exportedCount" to count, "pendingCount" to pending, "migrationCandidates" to migration,
                "migrationPending" to migrationPending,
                "candidateCommitPending" to commitPending,
                "primaryNotes" to primaryCount, "primaryPending" to primaryPending,
                "noteOrphanPreservePending" to orphanPreservePending)
        } catch (_: Exception) {
            mapOf("state" to "provider_unavailable",
                "exportedCount" to count, "pendingCount" to pending, "migrationCandidates" to migration,
                "migrationPending" to migrationPending,
                "candidateCommitPending" to commitPending,
                "primaryNotes" to primaryCount, "primaryPending" to primaryPending,
                "noteOrphanPreservePending" to orphanPreservePending)
        }
    }

    /** Only a URI from ACTION_OPEN_DOCUMENT_TREE may be passed here. */
    @Synchronized fun adoptTree(tree: Uri, flags: Int) {
        if (tree.scheme != "content" ||
            flags and Intent.FLAG_GRANT_READ_URI_PERMISSION == 0 ||
            flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION == 0) {
            throw DocumentsFailure("READ_ONLY")
        }
        val previous = prefs.getString("treeUri", null)
        if (previous != null && previous != tree.toString() &&
            prefs.all.keys.any { it.startsWith("note:") ||
                it.startsWith("migration:") || it.startsWith("migration_pending:") ||
                it.startsWith("candidate_commit_pending:") ||
                it.startsWith("primary_note:") ||
                it.startsWith("primary_note_pending:") ||
                it.startsWith("external_snapshot_pending:") ||
                it.startsWith("external_base_pending:") ||
                it.startsWith("workspace_pending:") ||
                it.startsWith("workspace_publish_pending:") ||
                it.startsWith("note_orphan_preserve_pending:") ||
                it.startsWith("workspace_seen:") ||
                it.startsWith("workspace_archive_pending:") ||
                it.startsWith("workspace_evidence_pending:") ||
                it.startsWith("workspace_restore_pending:") ||
                it.startsWith("group_pending:") || it.startsWith("group_seen:") ||
                it.startsWith("group_restore_scope:") }) {
            throw DocumentsFailure("MIGRATION_REQUIRED")
        }
        try {
            resolver.takePersistableUriPermission(tree,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            val selected = node(tree, DocumentsContract.getTreeDocumentId(tree))
                ?: throw DocumentsFailure("TREE_MISSING")
            if (selected.mime != DocumentsContract.Document.MIME_TYPE_DIR) {
                throw DocumentsFailure("INVALID_TREE")
            }
            val root = if (selected.name == "OmniFlow") selected
                else folder(tree, selected, "OmniFlow", true)
            val oldWorkspaceId = prefs.getString("workspaceId", null)
            if (previous == tree.toString() && oldWorkspaceId != null &&
                oldWorkspaceId != root.id) {
                throw DocumentsFailure("WORKSPACE_REPLACED")
            }
            for (name in folders) folder(tree, root, name, true)
            if (!prefs.edit().putString("treeUri", tree.toString())
                    .putString("workspaceId", root.id).commit()) {
                throw DocumentsFailure("STATE_NOT_SAVED")
            }
        } catch (e: DocumentsFailure) {
            throw e
        } catch (_: SecurityException) {
            throw DocumentsFailure("PERMISSION_REVOKED")
        } catch (_: Exception) {
            throw DocumentsFailure("PROVIDER_UNAVAILABLE")
        }
    }

    /**
     * Explicit legacy Room-to-SAF export. New files are created only when
     * absent; same-byte retries are read-only. Updating an existing file via
     * openOutputStream("wt") is intentionally refused: SAF lacks portable CAS.
     * Users can still use publishCopy for a distinct, non-destructive export.
     */
    @Synchronized fun publishNote(
        itemId: String, revision: Long, format: String, body: String
    ): Map<String, Any?> {
        val id = ContentContract.uuid(itemId)
        extension(format) // validate without trusting caller-provided suffixes
        val content = bytes(body)
        if (revision < 1) throw DocumentsFailure("INVALID_REVISION")
        val scope = access(true)
        val old = projection(id)
        val name = OpenFileRevisionPolicy.noteFilename(id, format)
        val digest = sha(content)
        if (old != null) {
            if (old.optString("tree") != scope.tree.toString() ||
                old.optString("workspaceId") != scope.root.id) {
                throw DocumentsFailure("MIGRATION_REQUIRED")
            }
            val file = children(scope.tree, scope.notes.id)
                .singleOrNull { it.id == old.optString("documentId") }
                ?: throw DocumentsFailure("FILE_MISSING")
            if (file.name != name || file.name != old.optString("name")) {
                throw DocumentsFailure("EXTERNAL_RENAME_CONFLICT")
            }
            val verdict = try {
                OpenFileRevisionPolicy.decide(
                    existing = true,
                    destinationOccupied = true,
                    originalHash = old.optString("hash"),
                    onDiskHash = sha(read(scope.tree, file.id)),
                    proposedHash = digest,
                    previousRevision = old.optLong("revision"),
                    proposedRevision = revision,
                    formatChanged = old.optString("format") != format
                )
            } catch (_: IllegalArgumentException) {
                throw DocumentsFailure("FILE_PROJECTION_INVALID")
            }
            when (verdict) {
                OpenFileRevisionPolicy.Verdict.UNCHANGED -> {
                    if (!prefs.edit().remove("pending:$id").commit()) {
                        throw DocumentsFailure("STATE_NOT_SAVED")
                    }
                    return receipt(name, digest, revision, true)
                }
                OpenFileRevisionPolicy.Verdict.WRITE_NEW_VERSION -> {
                    // Not even FLAG_SUPPORTS_RENAME promises atomic replacement.
                    // Reject before opening the existing document for writing.
                    val policy = OpenSafProviderPolicy.Inspection(
                        persistedRead = true,
                        persistedWrite = true,
                        directoryCanCreate = scope.notes.flags and
                            DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE != 0,
                        targetWritable = file.flags and
                            DocumentsContract.Document.FLAG_SUPPORTS_WRITE != 0,
                        targetRenameable = file.flags and
                            DocumentsContract.Document.FLAG_SUPPORTS_RENAME != 0,
                        targetDeletable = file.flags and
                            DocumentsContract.Document.FLAG_SUPPORTS_DELETE != 0
                    )
                    throw DocumentsFailure(policy.stableReplacementError())
                }
                else -> throw DocumentsFailure(verdict.name)
            }
        }

        // Create-only branch: no previously mapped file and no same-name file.
        // Persist intent after validation, before the first irreversible SAF IO.
        if (child(scope.tree, scope.notes.id, name) != null) {
            throw DocumentsFailure("FILE_CONFLICT")
        }
        if (!prefs.edit().putLong("pending:$id", revision).commit()) {
            throw DocumentsFailure("STATE_NOT_SAVED")
        }
        val file = createFile(scope.tree, scope.notes, name)
        try {
            resolver.openOutputStream(documentUri(scope.tree, file.id), "wt")?.use {
                it.write(content)
                it.flush()
            } ?: throw DocumentsFailure("PROVIDER_UNAVAILABLE")
            if (sha(read(scope.tree, file.id)) != digest) {
                throw DocumentsFailure("WRITE_UNCERTAIN")
            }
        } catch (e: DocumentsFailure) {
            throw e
        } catch (_: SecurityException) {
            throw DocumentsFailure("PERMISSION_REVOKED")
        } catch (_: Exception) {
            throw DocumentsFailure("WRITE_UNCERTAIN")
        }
        val record = JSONObject().put("tree", scope.tree.toString())
            .put("workspaceId", scope.root.id).put("documentId", file.id)
            .put("name", name).put("format", format).put("hash", digest)
            .put("revision", revision)
        if (!prefs.edit().putString("note:$id", record.toString())
                .remove("pending:$id").commit()) {
            throw DocumentsFailure("STATE_NOT_SAVED")
        }
        return receipt(name, digest, revision, false)
    }

    /**
     * On-demand, read-only Provider/grant receipt. No directory is created and
     * no document is modified. A target itemId inspects only its mapped export.
     * FLAGS never imply atomic publication or file-primary activation.
     */
    @Synchronized fun inspectProviderCapabilities(itemId: String? = null): Map<String, Any?> {
        val scope = access(false)
        val grants = resolver.persistedUriPermissions.filter { it.uri == scope.tree }
        val target = itemId?.let {
            val id = ContentContract.uuid(it)
            val mapping = projection(id) ?: throw DocumentsFailure("NOT_EXPORTED")
            if (mapping.optString("tree") != scope.tree.toString() ||
                mapping.optString("workspaceId") != scope.root.id) {
                throw DocumentsFailure("MIGRATION_REQUIRED")
            }
            children(scope.tree, scope.notes.id).singleOrNull {
                it.id == mapping.optString("documentId") &&
                    it.name == mapping.optString("name")
            } ?: throw DocumentsFailure("FILE_MISSING")
        }
        val policy = OpenSafProviderPolicy.Inspection(
            persistedRead = grants.any { it.isReadPermission },
            persistedWrite = grants.any { it.isWritePermission },
            directoryCanCreate = scope.notes.flags and
                DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE != 0,
            targetWritable = target?.let {
                it.flags and DocumentsContract.Document.FLAG_SUPPORTS_WRITE != 0
            },
            targetRenameable = target?.let {
                it.flags and DocumentsContract.Document.FLAG_SUPPORTS_RENAME != 0
            },
            targetDeletable = target?.let {
                it.flags and DocumentsContract.Document.FLAG_SUPPORTS_DELETE != 0
            }
        )
        return policy.receipt() + mapOf(
            "logicalDirectory" to "Notes",
            "directoryFlags" to scope.notes.flags,
            "targetName" to target?.name,
            "targetFlags" to target?.flags
        )
    }

    /**
     * Read-only recovery observation for an exported, stable Notes file.
     * Even an exact SHA match is a legacy export, not authority activation.
     * An untracked stable name is shown after private projection loss but is
     * never silently adopted or used to overwrite any user document.
     */
    @Synchronized fun inspectStableExportRecovery(itemId: String): Map<String, Any?> {
        val id = ContentContract.uuid(itemId)
        val scope = access(false)
        val record = projection(id)
        if (record != null &&
            (record.optString("tree") != scope.tree.toString() ||
                record.optString("workspaceId") != scope.root.id)) {
            throw DocumentsFailure("MIGRATION_REQUIRED")
        }
        val mapping = record?.let { row ->
            try {
                OpenStableFileRecoveryPolicy.Projection(
                    documentId = row.optString("documentId"),
                    displayName = row.optString("name"),
                    format = row.optString("format"),
                    revision = row.optLong("revision"),
                    exportedSha256 = row.optString("hash")
                ).also { probe ->
                    // Invariant checks live in the single policy for all readers.
                    OpenStableFileRecoveryPolicy.reconcile(id, probe, emptyList(), false)
                }
            } catch (_: IllegalArgumentException) {
                throw DocumentsFailure("INVALID_PROJECTION")
            }
        }
        val notes = children(scope.tree, scope.notes.id)
        val expectedNames = setOf(
            OpenFileRevisionPolicy.noteFilename(id, "markdown"),
            OpenFileRevisionPolicy.noteFilename(id, "plain")
        )
        val relevant = notes.filter { file ->
            (mapping != null && file.id == mapping.documentId) ||
                expectedNames.any { it.equals(file.name, ignoreCase = true) }
        }
        if (relevant.size > 8) {
            return mapOf("state" to "ambiguous", "itemId" to id,
                "authority" to "legacy_authority", "possibleMatches" to relevant.size,
                "needsManualReview" to true, "sourceRevisionChecked" to false)
        }
        val observed = relevant.map { file ->
            OpenStableFileRecoveryPolicy.Observed(file.id, file.name,
                sha(read(scope.tree, file.id)))
        }
        val pending = prefs.contains("pending:$id")
        val verdict = try {
            OpenStableFileRecoveryPolicy.reconcile(id, mapping, observed, pending)
        } catch (_: IllegalArgumentException) {
            throw DocumentsFailure("INVALID_PROJECTION")
        }
        return mapOf<String, Any?>(
            "state" to verdict.state.name.lowercase(Locale.ROOT),
            "itemId" to id,
            "authority" to "legacy_authority",
            "sourceRevisionChecked" to false,
            "previousRevision" to mapping?.revision,
            "originalName" to mapping?.displayName,
            "expectedSha256" to mapping?.exportedSha256,
            "observedSha256" to verdict.observedSha256,
            "pendingExport" to pending,
            "possibleMatches" to relevant.size,
            "needsManualReview" to (verdict.state !=
                OpenStableFileRecoveryPolicy.State.MATCHING_EXPORT &&
                verdict.state != OpenStableFileRecoveryPolicy.State.NOT_EXPORTED)
        )
    }

    /**
     * Explicitly preserve external bytes in a distinct immutable SAF document.
     * No canonical YAML roundtrip is attempted: unknown frontmatter, CRLF,
     * comments and body bytes are kept exactly. The original file and Room
     * draft are NEVER written by this method. Snapshot names carry full SHA
     * for recovery without private preferences, but are NOT primary heads.
     *
     * Pending journal -> create separate file -> exact SHA readback -> read
     * source again -> clear journal. External edits can race after the final
     * read; there is no claim of provider CAS or stable-file replacement.
     */
    @Synchronized fun captureExternalNoteSnapshot(
        itemId: String, expectedObservedSha256: String, confirmed: Boolean
    ): Map<String, Any?> {
        if (!confirmed) throw DocumentsFailure("CONFIRMATION_REQUIRED")
        val id = ContentContract.uuid(itemId)
        if (!Regex("[0-9a-f]{64}").matches(expectedObservedSha256)) {
            throw DocumentsFailure("INVALID_HASH")
        }
        val inspection = inspectStableExportRecovery(id)
        if (inspection["state"] != "external_edit_conflict") {
            throw DocumentsFailure("SNAPSHOT_REQUIRES_CONFLICT")
        }
        if (inspection["observedSha256"] != expectedObservedSha256) {
            throw DocumentsFailure("STALE_OBSERVATION")
        }
        val scope = access(true)
        val record = projection(id) ?: throw DocumentsFailure("NOT_EXPORTED")
        if (record.optString("tree") != scope.tree.toString() ||
            record.optString("workspaceId") != scope.root.id) {
            throw DocumentsFailure("MIGRATION_REQUIRED")
        }
        val format = record.optString("format")
        val name = try {
            OpenStableFileRecoveryPolicy.snapshotName(id, format, expectedObservedSha256)
        } catch (_: IllegalArgumentException) {
            throw DocumentsFailure("INVALID_PROJECTION")
        }
        val directory = children(scope.tree, scope.notes.id)
        val source = directory.singleOrNull { it.id == record.optString("documentId") &&
            it.name == record.optString("name") } ?: throw DocumentsFailure("EXTERNAL_FILE_MOVED")
        if (directory.count { it.name.equals(source.name, ignoreCase = true) } != 1) {
            throw DocumentsFailure("FILE_CONFLICT")
        }
        val current = read(scope.tree, source.id)
        if (sha(current) != expectedObservedSha256) {
            throw DocumentsFailure("STALE_OBSERVATION")
        }
        if (record.optString("hash") == expectedObservedSha256) {
            throw DocumentsFailure("SNAPSHOT_REQUIRES_CONFLICT")
        }
        val prefix = OpenStableFileRecoveryPolicy.snapshotPrefix(id)
        val priorSnapshots = directory.filter { it.name.startsWith(prefix) }
        if (priorSnapshots.any {
                OpenStableFileRecoveryPolicy.snapshotHash(id, it.name) == null
            }) {
            throw DocumentsFailure("SNAPSHOT_NAME_CONFLICT")
        }
        // Do not silently prune or overwrite any historical snapshot.
        // The provider-wide 2,000-entry directory budget still applies; reads
        // are paged and the original SHA-named files remain discoverable.
        val pendingKey = "external_snapshot_pending:$id"
        val intent = JSONObject()
            .put("tree", scope.tree.toString())
            .put("workspaceId", scope.root.id)
            .put("documentId", source.id)
            .put("sourceName", source.name)
            .put("baseSha256", record.optString("hash"))
            .put("snapshotSha256", expectedObservedSha256)
            .put("snapshotName", name)
        val stored = prefs.getString(pendingKey, null)
        if (stored != null) {
            val previous = try { JSONObject(stored) }
                catch (_: Exception) { throw DocumentsFailure("SNAPSHOT_PENDING_CONFLICT") }
            if (previous.length() != 7 ||
                listOf("tree", "workspaceId", "documentId", "sourceName",
                    "baseSha256", "snapshotSha256", "snapshotName").any {
                    previous.optString(it) != intent.optString(it)
                }) {
                throw DocumentsFailure("SNAPSHOT_PENDING_CONFLICT")
            }
        } else if (!prefs.edit().putString(pendingKey, intent.toString()).commit()) {
            throw DocumentsFailure("STATE_NOT_SAVED")
        }
        val existing = child(scope.tree, scope.notes.id, name)
        val target = existing ?: createFile(scope.tree, scope.notes, name)
        if (target.id == source.id) throw DocumentsFailure("UNSAFE_CREATE_COLLISION")
        if (existing == null) {
            // A provider returning another document instead of a fresh empty
            // create is refused before any write, not trusted as POSIX O_EXCL.
            if (read(scope.tree, target.id).isNotEmpty()) {
                throw DocumentsFailure("UNSAFE_CREATE_COLLISION")
            }
            try {
                resolver.openOutputStream(documentUri(scope.tree, target.id), "wt")?.use {
                    it.write(current)
                    it.flush()
                } ?: throw DocumentsFailure("PROVIDER_UNAVAILABLE")
            } catch (e: DocumentsFailure) { throw e }
            catch (_: SecurityException) { throw DocumentsFailure("PERMISSION_REVOKED") }
            catch (_: Exception) { throw DocumentsFailure("WRITE_UNCERTAIN") }
        }
        if (sha(read(scope.tree, target.id)) != expectedObservedSha256) {
            throw DocumentsFailure("SNAPSHOT_FILE_CONFLICT")
        }
        if (sha(read(scope.tree, source.id)) != expectedObservedSha256) {
            // Preserve the snapshot and the journal: a later external edit
            // must not be lost or incorrectly treated as reconciled.
            throw DocumentsFailure("SOURCE_CHANGED_DURING_SNAPSHOT")
        }
        if (!prefs.edit().remove(pendingKey).commit()) {
            throw DocumentsFailure("STATE_NOT_SAVED")
        }
        return mapOf<String, Any?>(
            "state" to "snapshot_only", "authority" to "legacy_authority",
            "itemId" to id, "snapshotName" to name,
            "sourceSha256" to expectedObservedSha256,
            "baseSha256" to record.optString("hash"),
            "revision" to record.optLong("revision"),
            "unchanged" to (existing != null),
            "sourceRevisionChecked" to false
        )
    }

    /**
     * Read-only, source-independent recovery inventory. A valid snapshot
     * SHA proves only the copied bytes match the name; without prefs it does
     * not identify a trusted migration revision or authorize file-primary.
     * Scans at most 16 snapshot payloads on explicit invocation.
     */
    @Synchronized fun inspectExternalNoteSnapshots(
        itemId: String, cursor: String? = null,
        limit: Int = ExternalSnapshotHistoryPolicy.MAX_PAGE_SIZE
    ): Map<String, Any?> {
        val id = ContentContract.uuid(itemId)
        val scope = access(false)
        val directory = children(scope.tree, scope.notes.id)
        val prefix = OpenStableFileRecoveryPolicy.snapshotPrefix(id)
        val found = directory.filter { it.name.startsWith(prefix) }
        // The cursor is invalidated by any inserted/removed/renamed historic
        // file. It never authorizes a snapshot read or grants business identity.
        val page = try {
            ExternalSnapshotHistoryPolicy.page(id, found.map { it.name }, cursor, limit)
        } catch (error: IllegalArgumentException) {
            throw DocumentsFailure(error.message ?: "SNAPSHOT_HISTORY_INVALID")
        }
        val byName = found.associateBy { it.name }
        val entries = page.names.map { name ->
            val expected = OpenStableFileRecoveryPolicy.snapshotHash(id, name)
            if (expected == null) {
                mapOf<String, Any?>("name" to name, "expectedSha256" to "",
                    "observedSha256" to "", "state" to "invalid_name")
            } else {
                val file = byName[name] ?: throw DocumentsFailure("SNAPSHOT_HISTORY_CHANGED")
                if (file.mime == DocumentsContract.Document.MIME_TYPE_DIR)
                    throw DocumentsFailure("SNAPSHOT_FILE_CONFLICT")
                val actual = sha(read(scope.tree, file.id))
                mapOf<String, Any?>("name" to name,
                    "expectedSha256" to expected, "observedSha256" to actual,
                    "state" to if (actual == expected) "verified_snapshot"
                        else "conflict")
            }
        }
        val pendingRaw = prefs.getString("external_snapshot_pending:$id", null)
        val pendingName = if (pendingRaw == null) null else try {
            JSONObject(pendingRaw).getString("snapshotName")
        } catch (_: Exception) { "" }
        val corruptPending = pendingRaw != null &&
            (pendingName.isNullOrBlank() ||
                OpenStableFileRecoveryPolicy.snapshotHash(id, pendingName) == null)
        val pendingMissing = pendingName != null && !corruptPending &&
            found.none { it.name == pendingName }
        val invalidNames = found.any {
            OpenStableFileRecoveryPolicy.snapshotHash(id, it.name) == null
        }
        val invalid = invalidNames || corruptPending || entries.any {
            it["state"] == "conflict" || it["state"] == "invalid_name"
        }
        val state = when {
            invalid -> "conflict"
            pendingMissing -> "pending_missing"
            pendingRaw != null -> "pending_recovery"
            found.isEmpty() -> "no_snapshots"
            page.hasMore || cursor != null -> "paged_evidence"
            else -> "snapshots_only"
        }
        return mapOf<String, Any?>(
            "protocolFormat" to ExternalSnapshotHistoryPolicy.FORMAT,
            "state" to state, "itemId" to id, "authority" to "none",
            "snapshotCount" to page.total, "truncated" to false,
            "pendingRecovery" to (pendingRaw != null),
            "pendingSnapshotName" to pendingName,
            "verificationScope" to "selected_page_only",
            "allHistoryVerified" to false,
            "hasMore" to page.hasMore, "nextCursor" to page.nextCursor,
            "historyDigest" to page.digest, "pageEntryCount" to entries.size,
            "snapshots" to entries
        )
    }

    // D1c supervised recovery: all new bytes live in isolated, append-only
    // Notes/ExternalRecovery/<UUID>/<expected-SHA>/a-<UUID> attempts.
    // The damaged source and the mapped stable file are NEVER written here.
    private fun externalRecoveryFolder(scope: Scope, itemId: String,
        expectedSha256: String, create: Boolean): Node? {
        var parent = scope.notes
        for (part in ExternalSnapshotHistoryPolicy.folderParts(itemId, expectedSha256)) {
            val existing = child(scope.tree, parent.id, part)
            if (existing == null && !create) return null
            parent = existing ?: folder(scope.tree, parent, part, true)
            if (parent.name != part ||
                    parent.mime != DocumentsContract.Document.MIME_TYPE_DIR)
                throw DocumentsFailure("SNAPSHOT_RECOVERY_FOLDER_CONFLICT")
        }
        return parent
    }

    private data class ExternalSnapshotObserved(
        val file: Node, val bytes: ByteArray, val expected: String, val actual: String
    )

    private fun externalDamagedSnapshot(scope: Scope,
        itemId: String, snapshotName: String): ExternalSnapshotObserved {
        val expected = OpenStableFileRecoveryPolicy.snapshotHash(itemId, snapshotName)
            ?: throw DocumentsFailure("SNAPSHOT_EVIDENCE_IDENTITY")
        if (!snapshotName.endsWith(".md"))
            throw DocumentsFailure("EXTERNAL_MARKDOWN_ONLY")
        val matching = children(scope.tree, scope.notes.id).filter {
            it.name.equals(snapshotName, ignoreCase = true)
        }
        if (matching.size != 1 || matching.single().name != snapshotName ||
                matching.single().mime == DocumentsContract.Document.MIME_TYPE_DIR)
            throw DocumentsFailure("SNAPSHOT_EVIDENCE_SOURCE_MISSING_OR_AMBIGUOUS")
        val bytes = read(scope.tree, matching.single().id)
        val actual = sha(bytes)
        if (actual == expected)
            throw DocumentsFailure("SNAPSHOT_EVIDENCE_NOT_DAMAGED")
        return ExternalSnapshotObserved(matching.single(), bytes, expected, actual)
    }

    private data class ExternalEvidenceInventory(
        val records: List<Map<String, Any?>>, val damagedVerified: Boolean,
        val reconstructedVerified: Boolean, val replicaVerified: Boolean
    )

    private fun externalEvidenceInventory(scope: Scope, itemId: String,
        expected: String, observed: String): ExternalEvidenceInventory {
        val root = externalRecoveryFolder(scope, itemId, expected, false)
            ?: return ExternalEvidenceInventory(emptyList(), false, false, false)
        val attempts = children(scope.tree, root.id)
        if (attempts.size > 64) throw DocumentsFailure("SNAPSHOT_EVIDENCE_ATTEMPT_LIMIT")
        if (attempts.map { it.name.lowercase(Locale.ROOT) }.toSet().size != attempts.size ||
            attempts.any { !Regex("a-[0-9a-f-]{36}").matches(it.name) ||
                it.mime != DocumentsContract.Document.MIME_TYPE_DIR })
            throw DocumentsFailure("SNAPSHOT_EVIDENCE_ATTEMPT_CONFLICT")
        var damagedVerified = false
        var reconstructedVerified = false
        var replicaVerified = false
        val rows = attempts.sortedBy { it.name }.map { attempt ->
            val parts = children(scope.tree, attempt.id)
            if (parts.size > 4 ||
                parts.map { it.name.lowercase(Locale.ROOT) }.toSet().size != parts.size ||
                parts.any { it.mime == DocumentsContract.Document.MIME_TYPE_DIR }) {
                throw DocumentsFailure("SNAPSHOT_EVIDENCE_MEMBER_CONFLICT")
            }
            val relevant = listOf(
                ExternalSnapshotHistoryPolicy.Kind.DAMAGED to observed,
                ExternalSnapshotHistoryPolicy.Kind.RECONSTRUCTED to expected,
                ExternalSnapshotHistoryPolicy.Kind.REPLICA to expected
            )
            var state = "unrelated_or_incomplete"
            var kindLabel = "unknown"
            for ((kind, digest) in relevant) {
                val contentName = ExternalSnapshotHistoryPolicy.contentName(kind, digest)
                val proofName = ExternalSnapshotHistoryPolicy.receiptName(kind, digest)
                val data = parts.singleOrNull { it.name == contentName }
                val proof = parts.singleOrNull { it.name == proofName }
                if (data != null || proof != null) {
                    kindLabel = kind.name.lowercase(Locale.ROOT)
                    state = if (data == null || proof == null) "incomplete"
                        else if (parts.size != 2) "conflict" else {
                        val raw = read(scope.tree, data.id)
                        val encoded = ExternalSnapshotHistoryPolicy.proof(
                            ExternalSnapshotHistoryPolicy.Evidence(kind, itemId,
                                expected, digest, raw.size)).toByteArray(Charsets.UTF_8)
                        if (sha(raw) == digest &&
                            read(scope.tree, proof.id, 1024).contentEquals(encoded))
                            "verified" else "conflict"
                    }
                    if (state == "verified") {
                        when (kind) {
                            ExternalSnapshotHistoryPolicy.Kind.DAMAGED -> damagedVerified = true
                            ExternalSnapshotHistoryPolicy.Kind.RECONSTRUCTED -> reconstructedVerified = true
                            ExternalSnapshotHistoryPolicy.Kind.REPLICA -> replicaVerified = true
                        }
                    }
                    break
                }
            }
            mapOf<String, Any?>("attempt" to attempt.name,
                "kind" to kindLabel, "state" to state)
        }
        return ExternalEvidenceInventory(rows, damagedVerified, reconstructedVerified,
            replicaVerified)
    }

    private data class VerifiedExternalReplica(
        val bytes: ByteArray, val ids: Set<String>
    )

    /**
     * A replica must have been created while the SAME external snapshot SHA
     * still matched its bytes. The old Room export baseline is deliberately
     * NOT a source: a later external edit necessarily has a different SHA.
     *
     * Read only, derived entirely from the SHA-named recovery attempt members
     * and a proof-last receipt. No private prefs or mtime can identify a copy.
     */
    private fun verifiedExternalSnapshotReplica(
        scope: Scope, itemId: String, expected: String,
        forbiddenId: String
    ): VerifiedExternalReplica? {
        val root = externalRecoveryFolder(scope, itemId, expected, false) ?: return null
        val attempts = children(scope.tree, root.id)
        if (attempts.size > 64) throw DocumentsFailure("SNAPSHOT_EVIDENCE_ATTEMPT_LIMIT")
        val name = ExternalSnapshotHistoryPolicy.contentName(
            ExternalSnapshotHistoryPolicy.Kind.REPLICA, expected)
        val proofName = ExternalSnapshotHistoryPolicy.receiptName(
            ExternalSnapshotHistoryPolicy.Kind.REPLICA, expected)
        for (attempt in attempts.sortedBy { it.name }) {
            if (!Regex("a-[0-9a-f-]{36}").matches(attempt.name) ||
                    attempt.mime != DocumentsContract.Document.MIME_TYPE_DIR)
                throw DocumentsFailure("SNAPSHOT_EVIDENCE_ATTEMPT_CONFLICT")
            val items = children(scope.tree, attempt.id)
            if (items.size != 2 || items.any {
                it.mime == DocumentsContract.Document.MIME_TYPE_DIR
            }) continue
            val source = items.singleOrNull { it.name == name } ?: continue
            val proof = items.singleOrNull { it.name == proofName } ?: continue
            if (source.id == proof.id || source.id == forbiddenId ||
                    proof.id == forbiddenId) throw DocumentsFailure("SNAPSHOT_EVIDENCE_ALIAS")
            val raw = read(scope.tree, source.id)
            if (sha(raw) != expected) continue
            val encoded = ExternalSnapshotHistoryPolicy.proof(
                ExternalSnapshotHistoryPolicy.Evidence(
                    ExternalSnapshotHistoryPolicy.Kind.REPLICA,
                    itemId, expected, expected, raw.size
                )).toByteArray(Charsets.UTF_8)
            if (read(scope.tree, proof.id, 1024).contentEquals(encoded)) {
                return VerifiedExternalReplica(raw, setOf(source.id, proof.id))
            }
        }
        return null
    }

    /** Explicit pre-damage redundant copy of a currently verified external
     * snapshot. It is safe to repeat but NEVER rewrites either the original
     * SHA-named snapshot or a previously incomplete recovery attempt. */
    @Synchronized fun preserveVerifiedExternalSnapshotReplica(
        itemId: String, snapshotName: String, expectedSha256: String,
        confirmed: Boolean
    ): Map<String, Any?> = synchronized(workspaceLedgerLock) {
        groupOperation {
            if (!confirmed) throw DocumentsFailure("CONFIRMATION_REQUIRED")
            val id = ContentContract.uuid(itemId)
            WorkspaceGroupProtocol.requireSha(expectedSha256)
            val identified = OpenStableFileRecoveryPolicy.snapshotHash(id, snapshotName)
            if (identified != expectedSha256 || !snapshotName.endsWith(".md"))
                throw DocumentsFailure("SNAPSHOT_EVIDENCE_IDENTITY")
            val scope = access(true)
            val listed = children(scope.tree, scope.notes.id)
            val candidates = listed.filter { it.name.equals(snapshotName, ignoreCase = true) }
            if (candidates.size != 1 || candidates.single().name != snapshotName ||
                    candidates.single().mime == DocumentsContract.Document.MIME_TYPE_DIR)
                throw DocumentsFailure("SNAPSHOT_EVIDENCE_SOURCE_MISSING_OR_AMBIGUOUS")
            val source = candidates.single()
            val bytes = read(scope.tree, source.id)
            if (sha(bytes) != expectedSha256)
                throw DocumentsFailure("SNAPSHOT_REPLICA_REQUIRES_VERIFIED_SOURCE")
            val stable = listed.filter {
                it.name.equals(OpenFileRevisionPolicy.noteFilename(id, "markdown"),
                    ignoreCase = true)
            }
            if (stable.size > 1) throw DocumentsFailure("SNAPSHOT_EVIDENCE_SOURCE_AMBIGUOUS")
            val forbidden = setOfNotNull(source.id, stable.singleOrNull()?.id)
            val result = writeExternalEvidence(scope, id, expectedSha256,
                expectedSha256, bytes, ExternalSnapshotHistoryPolicy.Kind.REPLICA,
                forbidden)
            if (sha(read(scope.tree, source.id)) != expectedSha256)
                throw DocumentsFailure("SNAPSHOT_EVIDENCE_SOURCE_DRIFT")
            result + mapOf(
                "replicaVerified" to true,
                "sourceKind" to "verified_snapshot",
                "sourceReadbackVerified" to true
            )
        }
    }

    /** Read-only inspection: a corrupt historical member can be quarantined
     * but cannot be promoted to valid snapshot or an authoritative NOTE. */
    @Synchronized fun inspectExternalSnapshotRecovery(itemId: String,
        snapshotName: String): Map<String, Any?> = synchronized(workspaceLedgerLock) {
        groupOperation {
            val id = ContentContract.uuid(itemId)
            val scope = access(false)
            val observed = externalDamagedSnapshot(scope, id, snapshotName)
            val evidence = externalEvidenceInventory(scope, id,
                observed.expected, observed.actual)
            // Mapping failures may prevent reconstruction but must not hide a
            // readable damaged snapshot from the quarantine-only workflow.
            val canReconstruct = try {
                val mapping = projection(id)
                val source = mapping?.takeIf {
                    it.optString("tree") == scope.tree.toString() &&
                    it.optString("workspaceId") == scope.root.id &&
                    it.optString("name") == OpenFileRevisionPolicy.noteFilename(id, "markdown") &&
                    it.optString("format") == "markdown"
                }?.let { record ->
                    children(scope.tree, scope.notes.id).singleOrNull {
                        it.id == record.optString("documentId") &&
                            it.name == record.optString("name") }
                }
                source != null && source.id != observed.file.id &&
                    sha(read(scope.tree, source.id)) == observed.expected &&
                    evidence.damagedVerified
            } catch (_: DocumentsFailure) { false }

            mapOf<String, Any?>(
                "protocolFormat" to ExternalSnapshotHistoryPolicy.EVIDENCE_FORMAT,
                "state" to if (evidence.damagedVerified) "isolated_evidence"
                    else "needs_quarantine",
                "itemId" to id, "snapshotName" to snapshotName,
                "expectedSha256" to observed.expected,
                "observedSha256" to observed.actual,
                "damagedByteLength" to observed.bytes.size,
                "quarantineVerified" to evidence.damagedVerified,
                "reconstructedVerified" to evidence.reconstructedVerified,
                "replicaVerified" to evidence.replicaVerified,
                "canReconstructFromStable" to canReconstruct,
                "canReconstructFromReplica" to
                    (evidence.damagedVerified && evidence.replicaVerified),
                "availableReconstructionSources" to listOfNotNull(
                    if (canReconstruct) "stable" else null,
                    if (evidence.damagedVerified && evidence.replicaVerified)
                        "replica" else null
                ),
                "attemptCount" to evidence.records.size,
                "attempts" to evidence.records,
                "originalsModified" to false, "authorityActivated" to false,
                "providerCasGuaranteed" to false, "isolatedOnly" to true
            )
        }
    }

    private fun writeExternalEvidence(scope: Scope, itemId: String,
        expected: String, observed: String, data: ByteArray,
        kind: ExternalSnapshotHistoryPolicy.Kind,
        forbiddenIds: Set<String>): Map<String, Any?> {
        val root = externalRecoveryFolder(scope, itemId, expected, true)
            ?: throw DocumentsFailure("SNAPSHOT_RECOVERY_FOLDER_MISSING")
        val old = externalEvidenceInventory(scope, itemId, expected,
            if (kind == ExternalSnapshotHistoryPolicy.Kind.DAMAGED) observed else expected)
        if ((kind == ExternalSnapshotHistoryPolicy.Kind.DAMAGED && old.damagedVerified) ||
            (kind == ExternalSnapshotHistoryPolicy.Kind.RECONSTRUCTED && old.reconstructedVerified) ||
            (kind == ExternalSnapshotHistoryPolicy.Kind.REPLICA && old.replicaVerified))
            return mapOf("unchanged" to true, "state" to "isolated_verified",
                "protocolFormat" to ExternalSnapshotHistoryPolicy.EVIDENCE_FORMAT,
                "authorityActivated" to false, "originalsModified" to false,
                "providerCasGuaranteed" to false, "isolatedOnly" to true,
                "itemId" to itemId, "expectedSha256" to expected,
                "observedSha256" to observed, "kind" to kind.name.lowercase(Locale.ROOT))
        if (old.records.size >= 64)
            throw DocumentsFailure("SNAPSHOT_EVIDENCE_ATTEMPT_LIMIT")
        val attempt = folder(scope.tree, root, "a-" + UUID.randomUUID().toString(), true)
        if (children(scope.tree, attempt.id).isNotEmpty())
            throw DocumentsFailure("SNAPSHOT_EVIDENCE_ATTEMPT_NOT_EMPTY")
        // Body first, exact readback, then proof last. A failure leaves the
        // attempt intact; later user-confirmed retries use a NEW attempt.
        val contentName = ExternalSnapshotHistoryPolicy.contentName(kind, observed)
        groupWriteNew(scope.tree, attempt, contentName, data,
            if (kind == ExternalSnapshotHistoryPolicy.Kind.DAMAGED)
                "application/octet-stream" else "text/markdown",
            forbiddenIds)
        val saved = child(scope.tree, attempt.id, contentName)
            ?: throw DocumentsFailure("SNAPSHOT_EVIDENCE_READBACK_FAILED")
        val proof = ExternalSnapshotHistoryPolicy.proof(
            ExternalSnapshotHistoryPolicy.Evidence(kind, itemId, expected,
                observed, data.size)).toByteArray(Charsets.UTF_8)
        groupWriteNew(scope.tree, attempt,
            ExternalSnapshotHistoryPolicy.receiptName(kind, observed), proof,
            "application/json", forbiddenIds + saved.id)
        val verified = externalEvidenceInventory(scope, itemId, expected,
            if (kind == ExternalSnapshotHistoryPolicy.Kind.DAMAGED) observed else expected)
        val complete = when (kind) {
            ExternalSnapshotHistoryPolicy.Kind.DAMAGED -> verified.damagedVerified
            ExternalSnapshotHistoryPolicy.Kind.RECONSTRUCTED -> verified.reconstructedVerified
            ExternalSnapshotHistoryPolicy.Kind.REPLICA -> verified.replicaVerified
        }
        if (!complete) throw DocumentsFailure("SNAPSHOT_EVIDENCE_READBACK_FAILED")
        return mapOf("state" to "isolated_verified", "kind" to kind.name.lowercase(Locale.ROOT),
            "protocolFormat" to ExternalSnapshotHistoryPolicy.EVIDENCE_FORMAT,
            "itemId" to itemId, "expectedSha256" to expected,
            "observedSha256" to observed,
            "attempt" to attempt.name,
            "unchanged" to false, "byteLength" to data.size,
            "authorityActivated" to false, "originalsModified" to false,
            "providerCasGuaranteed" to false, "isolatedOnly" to true)
    }

    /** Preserve *actual corrupt bytes*; never rewrite the SHA-named original. */
    @Synchronized fun preserveDamagedExternalSnapshot(itemId: String,
        snapshotName: String, expectedObservedSha256: String,
        confirmed: Boolean): Map<String, Any?> = synchronized(workspaceLedgerLock) {
        groupOperation {
            if (!confirmed) throw DocumentsFailure("CONFIRMATION_REQUIRED")
            WorkspaceGroupProtocol.requireSha(expectedObservedSha256)
            val id = ContentContract.uuid(itemId)
            val scope = access(true)
            val damaged = externalDamagedSnapshot(scope, id, snapshotName)
            if (damaged.actual != expectedObservedSha256)
                throw DocumentsFailure("SNAPSHOT_EVIDENCE_SOURCE_DRIFT")
            // Corrupt private mapping must not prevent rescuing raw damaged
            // bytes. Discover and protect the stable sibling by its known
            // deterministic name, but NEVER adopt it for restoration here.
            val siblings = children(scope.tree, scope.notes.id).filter {
                it.name.equals(OpenFileRevisionPolicy.noteFilename(id, "markdown"),
                    ignoreCase = true)
            }
            if (siblings.size > 1)
                throw DocumentsFailure("SNAPSHOT_EVIDENCE_SOURCE_AMBIGUOUS")
            val forbidden = setOfNotNull(damaged.file.id, siblings.singleOrNull()?.id)
            val result = writeExternalEvidence(scope, id, damaged.expected,
                damaged.actual, damaged.bytes, ExternalSnapshotHistoryPolicy.Kind.DAMAGED,
                forbidden)
            if (sha(read(scope.tree, damaged.file.id)) != damaged.actual)
                throw DocumentsFailure("SNAPSHOT_EVIDENCE_SOURCE_DRIFT")
            result
        }
    }

    /**
     * Strict sourceKind selector: "stable" means the mapped live Markdown
     * still has exactly the expected SHA; "replica" means a separate verified,
     * immutable exact-SHA copy was saved BEFORE the snapshot became damaged.
     *
     * Neither the old export baseline (different SHA) nor an orphan filename
     * may be substituted. All output is an isolated recovered copy only.
     */
    @Synchronized fun reconstructExternalSnapshotCopy(itemId: String,
        snapshotName: String, expectedObservedSha256: String,
        confirmed: Boolean, sourceKind: String = "stable"
    ): Map<String, Any?> = synchronized(workspaceLedgerLock) {
        groupOperation {
            if (!confirmed) throw DocumentsFailure("CONFIRMATION_REQUIRED")
            if (sourceKind !in setOf("stable", "replica"))
                throw DocumentsFailure("SNAPSHOT_RECONSTRUCTION_SOURCE_INVALID")
            WorkspaceGroupProtocol.requireSha(expectedObservedSha256)
            val id = ContentContract.uuid(itemId)
            val scope = access(true)
            val damaged = externalDamagedSnapshot(scope, id, snapshotName)
            if (damaged.actual != expectedObservedSha256)
                throw DocumentsFailure("SNAPSHOT_EVIDENCE_SOURCE_DRIFT")
            val prior = externalEvidenceInventory(scope, id,
                damaged.expected, damaged.actual)
            if (!prior.damagedVerified)
                throw DocumentsFailure("SNAPSHOT_QUARANTINE_REQUIRED")
            val bytes: ByteArray
            val excluded: Set<String>
            if (sourceKind == "replica") {
                if (!prior.replicaVerified)
                    throw DocumentsFailure("SNAPSHOT_REPLICA_UNAVAILABLE")
                val replica = verifiedExternalSnapshotReplica(
                    scope, id, damaged.expected, damaged.file.id
                ) ?: throw DocumentsFailure("SNAPSHOT_REPLICA_UNAVAILABLE")
                bytes = replica.bytes
                val stableSiblings = children(scope.tree, scope.notes.id).filter {
                    it.name.equals(OpenFileRevisionPolicy.noteFilename(id, "markdown"),
                        ignoreCase = true)
                }
                if (stableSiblings.size > 1)
                    throw DocumentsFailure("SNAPSHOT_EVIDENCE_SOURCE_AMBIGUOUS")
                excluded = replica.ids + damaged.file.id +
                    setOfNotNull(stableSiblings.singleOrNull()?.id)
            } else {
                val record = projection(id) ?: throw DocumentsFailure("NOT_EXPORTED")
                if (record.optString("tree") != scope.tree.toString() ||
                        record.optString("workspaceId") != scope.root.id ||
                        record.optString("format") != "markdown" ||
                        record.optString("name") !=
                            OpenFileRevisionPolicy.noteFilename(id, "markdown"))
                    throw DocumentsFailure("INVALID_PROJECTION")
                val matches = children(scope.tree, scope.notes.id).filter {
                    it.id == record.optString("documentId") && it.name == record.optString("name")
                }
                if (matches.size != 1 || matches.single().id == damaged.file.id)
                    throw DocumentsFailure("SNAPSHOT_RECONSTRUCTION_SOURCE_MISSING")
                bytes = read(scope.tree, matches.single().id)
                excluded = setOf(damaged.file.id, matches.single().id)
            }
            if (sha(bytes) != damaged.expected)
                throw DocumentsFailure(if (sourceKind == "replica")
                    "SNAPSHOT_REPLICA_UNAVAILABLE" else
                    "SNAPSHOT_RECONSTRUCTION_SOURCE_UNAVAILABLE")
            val result = writeExternalEvidence(scope, id, damaged.expected,
                damaged.expected, bytes, ExternalSnapshotHistoryPolicy.Kind.RECONSTRUCTED,
                excluded)
            val sourceUnchanged = if (sourceKind == "replica") {
                val reread = verifiedExternalSnapshotReplica(
                    scope, id, damaged.expected, damaged.file.id)
                reread != null && reread.ids.all { it in excluded } &&
                    reread.bytes.contentEquals(bytes)
            } else {
                val stableId = (excluded - damaged.file.id).single()
                sha(read(scope.tree, stableId)) == damaged.expected
            }
            if (!sourceUnchanged ||
                    sha(read(scope.tree, damaged.file.id)) != damaged.actual)
                throw DocumentsFailure("SNAPSHOT_EVIDENCE_SOURCE_DRIFT")
            result + mapOf("sourceKind" to sourceKind,
                "sourceReadbackVerified" to true,
                "authorityActivated" to false, "originalsModified" to false)
        }
    }

    // --- D1c pre-edit baseline evidence. The proof is written LAST; it is
    // compared with the original legacy export mapping, never a file head. ---
    private fun externalBaselineEvidence(scope: Scope, itemId: String,
        exportRevision: Long, exportSha: String, stableDocumentId: String,
        notes: List<Node>): Pair<ByteArray, ExternalNoteBaselinePolicy.Proof>? {
        val baseName = ExternalNoteBaselinePolicy.baseName(itemId, exportSha)
        val proofName = ExternalNoteBaselinePolicy.proofName(itemId, exportSha)
        val baseFiles = notes.filter { it.name.equals(baseName, ignoreCase = true) }
        val proofFiles = notes.filter { it.name.equals(proofName, ignoreCase = true) }
        if (baseFiles.isEmpty() && proofFiles.isEmpty()) return null
        if (baseFiles.size != 1 || proofFiles.size != 1 ||
                baseFiles.single().name != baseName || proofFiles.single().name != proofName ||
                baseFiles.single().mime == DocumentsContract.Document.MIME_TYPE_DIR ||
                proofFiles.single().mime == DocumentsContract.Document.MIME_TYPE_DIR ||
                baseFiles.single().id == proofFiles.single().id ||
                baseFiles.single().id == stableDocumentId ||
                proofFiles.single().id == stableDocumentId) {
            throw DocumentsFailure("EXTERNAL_BASE_INCOMPLETE_OR_AMBIGUOUS")
        }
        val bytes = read(scope.tree, baseFiles.single().id, ExternalNoteBaselinePolicy.MAX_BYTES)
        val manifest = WorkspaceGroupCandidate.utf8(read(scope.tree, proofFiles.single().id, 512))
        val evidence = try {
            ExternalNoteBaselinePolicy.verify(itemId, exportRevision, exportSha, bytes, manifest)
        } catch (_: IllegalArgumentException) {
            throw DocumentsFailure("EXTERNAL_BASE_EVIDENCE_MISMATCH")
        }
        return bytes to evidence
    }

    /**
     * Explicit opt-in *before* the external editor changes a legacy export.
     * Existing older edited files cannot fabricate a historical baseline.
     * The original and any incomplete attempts remain unchanged on failures.
     */
    @Synchronized fun captureExternalNoteBaseline(itemId: String,
        expectedExportSha256: String, confirmed: Boolean,
        database: ContentDatabase? = null): Map<String, Any?> =
        synchronized(workspaceLedgerLock) {
            groupOperation {
                if (!confirmed) throw DocumentsFailure("CONFIRMATION_REQUIRED")
                val id = ContentContract.uuid(itemId)
                WorkspaceGroupProtocol.requireSha(expectedExportSha256)
                val inspection = inspectStableExportRecovery(id)
                if (inspection["state"] != "matching_export" ||
                        inspection["expectedSha256"] != expectedExportSha256) {
                    throw DocumentsFailure("EXTERNAL_BASE_REQUIRES_UNCHANGED_EXPORT")
                }
                val scope = access(true)
                val record = projection(id) ?: throw DocumentsFailure("NOT_EXPORTED")
                if (record.optString("tree") != scope.tree.toString() ||
                        record.optString("workspaceId") != scope.root.id)
                    throw DocumentsFailure("MIGRATION_REQUIRED")
                if (record.optString("format") != "markdown" ||
                        record.optString("name") != OpenFileRevisionPolicy.noteFilename(id, "markdown") ||
                        record.optLong("revision") < 1 ||
                        record.optString("hash") != expectedExportSha256)
                    throw DocumentsFailure("INVALID_PROJECTION")
                val notes = children(scope.tree, scope.notes.id)
                val source = notes.singleOrNull {
                    it.id == record.optString("documentId") &&
                        it.name == record.optString("name")
                } ?: throw DocumentsFailure("EXTERNAL_FILE_MOVED")
                if (notes.count { it.name.equals(source.name, ignoreCase = true) } != 1)
                    throw DocumentsFailure("EXTERNAL_FILE_MOVED")
                val actual = read(scope.tree, source.id, ExternalNoteBaselinePolicy.MAX_BYTES)
                if (sha(actual) != expectedExportSha256)
                    throw DocumentsFailure("EXTERNAL_SOURCE_DRIFT")
                val db = database ?: run {
                    if (!context.getDatabasePath(ContentDatabase.NAME).isFile)
                        throw DocumentsFailure("EXTERNAL_SOURCE_UNAVAILABLE")
                    ContentDatabase.instance(context)
                }
                fun currentNote() = try {
                    S01LegacyNoteRoomSnapshot(db).capture().notes.singleOrNull { it.id == id }
                } catch (error: S01LegacyNoteRoomSnapshot.Rejected) {
                    throw DocumentsFailure(error.code)
                }
                val note = currentNote() ?: throw DocumentsFailure("EXTERNAL_SOURCE_UNAVAILABLE")
                if (note.deletedAt != null || note.revision != record.optLong("revision") ||
                        !actual.contentEquals(note.body.toByteArray(Charsets.UTF_8))) {
                    throw DocumentsFailure("EXTERNAL_BASE_ROOM_CHANGED")
                }
                val sourceFingerprint = S01LegacyNoteAudit.sourceFingerprint(note)
                if (actual.isEmpty()) throw DocumentsFailure("EXTERNAL_BASE_EMPTY")
                val proof = ExternalNoteBaselinePolicy.Proof(id, note.revision,
                    expectedExportSha256, actual.size, sourceFingerprint)
                val proofBytes = ExternalNoteBaselinePolicy.encode(proof).toByteArray(Charsets.UTF_8)
                val name = ExternalNoteBaselinePolicy.baseName(id, expectedExportSha256)
                val proofName = ExternalNoteBaselinePolicy.proofName(id, expectedExportSha256)
                val pendingKey = "external_base_pending:$id"
                val intent = scope.tree.toString() + "|" + scope.root.id + "|" +
                    source.id + "|" + expectedExportSha256 + "|" + sourceFingerprint
                val prior = prefs.getString(pendingKey, null)
                if (prior != null && prior != intent)
                    throw DocumentsFailure("EXTERNAL_BASE_PENDING_CONFLICT")
                if (prior == null && !prefs.edit().putString(pendingKey, intent).commit())
                    throw DocumentsFailure("STATE_NOT_SAVED")
                // Both create-only writes keep originals on interrupted/uncertain IO.
                val oldBase = child(scope.tree, scope.notes.id, name)
                val oldProof = child(scope.tree, scope.notes.id, proofName)
                if (oldProof != null && oldBase == null)
                    throw DocumentsFailure("EXTERNAL_BASE_INCOMPLETE_OR_AMBIGUOUS")
                if (oldBase == null) groupWriteNew(scope.tree, scope.notes, name, actual)
                val writtenBase = child(scope.tree, scope.notes.id, name)
                    ?: throw DocumentsFailure("EXTERNAL_BASE_MISSING")
                if (writtenBase.id == source.id ||
                        !read(scope.tree, writtenBase.id,
                            ExternalNoteBaselinePolicy.MAX_BYTES).contentEquals(actual)) {
                    throw DocumentsFailure("EXTERNAL_BASE_CHANGED")
                }
                if (oldProof == null) {
                    // Check the old export and Room again BEFORE last proof.
                    if (sha(read(scope.tree, source.id)) != expectedExportSha256 ||
                            currentNote()?.let { it.deletedAt == null &&
                                S01LegacyNoteAudit.sourceFingerprint(it) == sourceFingerprint
                            } != true) throw DocumentsFailure("EXTERNAL_BASE_SOURCE_DRIFT")
                    groupWriteNew(scope.tree, scope.notes, proofName, proofBytes, "application/json")
                }
                val now = children(scope.tree, scope.notes.id)
                val readback = externalBaselineEvidence(scope, id, note.revision,
                    expectedExportSha256, source.id, now)
                    ?: throw DocumentsFailure("EXTERNAL_BASE_INCOMPLETE_OR_AMBIGUOUS")
                if (readback.second.sourceFingerprintSha256 != sourceFingerprint)
                    throw DocumentsFailure("EXTERNAL_BASE_SOURCE_DRIFT")
                if (sha(read(scope.tree, source.id)) != expectedExportSha256 ||
                        currentNote()?.let { it.deletedAt == null &&
                            S01LegacyNoteAudit.sourceFingerprint(it) == sourceFingerprint
                        } != true) throw DocumentsFailure("EXTERNAL_BASE_SOURCE_DRIFT")
                if (!prefs.edit().remove(pendingKey).commit())
                    throw DocumentsFailure("STATE_NOT_SAVED")
                mapOf<String, Any?>(
                    "protocolFormat" to ExternalNoteBaselinePolicy.FORMAT,
                    "state" to "baseline_saved", "itemId" to id,
                    "baseName" to name, "proofName" to proofName,
                    "baseSha256" to expectedExportSha256,
                    "baselineEvidenceVerified" to true,
                    "unchanged" to (oldBase != null && oldProof != null),
                    "sourceFrozen" to false,
                    "authorityActivated" to false, "providerCasGuaranteed" to false
                )
            }
        }

    // --- D1c supervised Markdown import: non-destructive review of raw snapshots. ---
    //
    // The existing captureExternalNoteSnapshot() is the ONLY raw-byte writer in
    // this path. Review and open never re-export or update a stable document.
    private fun externalNoteReviewInternal(itemId: String, snapshotName: String,
        expectedSnapshotSha256: String, reviewToken: String?, includeBody: Boolean,
        database: ContentDatabase?, mergeChoices: List<String>? = null,
        hunkChoices: List<String>? = null): Map<String, Any?> {
        val id = ContentContract.uuid(itemId)
        WorkspaceGroupProtocol.requireSha(expectedSnapshotSha256)
        val nameHash = OpenStableFileRecoveryPolicy.snapshotHash(id, snapshotName)
        if (nameHash != expectedSnapshotSha256 || !snapshotName.endsWith(".md"))
            throw DocumentsFailure("EXTERNAL_SNAPSHOT_IDENTITY_MISMATCH")
        val scope = access(false)
        val record = projection(id) ?: throw DocumentsFailure("NOT_EXPORTED")
        if (record.optString("tree") != scope.tree.toString() ||
                record.optString("workspaceId") != scope.root.id)
            throw DocumentsFailure("MIGRATION_REQUIRED")
        if (record.optString("format") != "markdown")
            throw DocumentsFailure("EXTERNAL_MARKDOWN_ONLY")
        if (record.optString("name") != OpenFileRevisionPolicy.noteFilename(id, "markdown") ||
                record.optLong("revision") < 1 ||
                !Regex("[0-9a-f]{64}").matches(record.optString("hash")) ||
                record.optString("documentId").isBlank()) {
            throw DocumentsFailure("INVALID_PROJECTION")
        }
        val files = children(scope.tree, scope.notes.id)
        val stableCandidates = files.filter { it.id == record.optString("documentId") &&
            it.name == record.optString("name") }
        if (stableCandidates.size != 1 ||
                files.count { it.name.equals(record.optString("name"), ignoreCase = true) } != 1)
            throw DocumentsFailure("EXTERNAL_FILE_MOVED")
        val snapshots = files.filter { it.name.equals(snapshotName, ignoreCase = true) }
        if (snapshots.size != 1 || snapshots.single().name != snapshotName ||
                snapshots.single().mime == DocumentsContract.Document.MIME_TYPE_DIR)
            throw DocumentsFailure("EXTERNAL_SNAPSHOT_MISSING_OR_AMBIGUOUS")
        // A hostile/nonconforming Provider must not alias the immutable copy
        // back to the writable stable document under a different display name.
        if (snapshots.single().id == stableCandidates.single().id)
            throw DocumentsFailure("EXTERNAL_SNAPSHOT_ALIAS")
        val snapshotBytes = read(scope.tree, snapshots.single().id)
        val snapshotHash = sha(snapshotBytes)
        if (snapshotHash != expectedSnapshotSha256)
            throw DocumentsFailure("EXTERNAL_SNAPSHOT_CHANGED")
        val stableHash = sha(read(scope.tree, stableCandidates.single().id))
        if (stableHash != expectedSnapshotSha256)
            throw DocumentsFailure("EXTERNAL_SOURCE_DRIFT")
        // This is a fresh domain-owned transaction snapshot, not merely a UI
        // revision supplied by a caller. It does not freeze future Room writers.
        val db = database ?: run {
            if (!context.getDatabasePath(ContentDatabase.NAME).isFile)
                throw DocumentsFailure("EXTERNAL_SOURCE_UNAVAILABLE")
            ContentDatabase.instance(context)
        }
        val source = try { S01LegacyNoteRoomSnapshot(db).capture() }
            catch (error: S01LegacyNoteRoomSnapshot.Rejected) {
                throw DocumentsFailure(error.code)
            }
        val note = source.notes.singleOrNull { it.id == id }
            ?: throw DocumentsFailure("EXTERNAL_SOURCE_UNAVAILABLE")
        if (note.deletedAt != null) throw DocumentsFailure("EXTERNAL_SOURCE_DELETED")
        val review = ExternalNoteImportPolicy.inspect(id, record.optString("hash"),
            expectedSnapshotSha256, snapshotBytes, stableHash,
            note.body, note.revision, record.optLong("revision"))
        val baseline = externalBaselineEvidence(scope, id,
            record.optLong("revision"), record.optString("hash"),
            stableCandidates.single().id, files)
        val baseText = baseline?.let { WorkspaceGroupCandidate.utf8(it.first) }
        val roomDelta = if (baseText != null)
            ExternalNoteThreeWayDiff.between(baseText, note.body) else null
        val externalDelta = if (baseText != null && review.body != null)
            ExternalNoteThreeWayDiff.between(baseText, review.body) else null
        val yamlReview = review.body?.let { ExternalNoteSafeFrontmatter.inspect(id, it) }
        val mergePlan = ExternalNoteManualMerge.plan(baseText, note.body, review.body)
        val hunkPlan = ExternalNoteManualHunkMerge.plan(baseText, note.body, review.body)
        val sourceFingerprint = S01LegacyNoteAudit.sourceFingerprint(note)
        val token = ContentContract.sha256(
            "external-review-v1\u0000" + id + "\u0000" + snapshotName +
                "\u0000" + record.optString("documentId") + "\u0000" +
                record.optString("hash") + "\u0000" + expectedSnapshotSha256 +
                "\u0000" + sourceFingerprint + "\u0000" + note.revision +
                "\u0000" + (baseline?.second?.sourceFingerprintSha256 ?: "no_baseline") +
                "\u0000" + (baseline?.second?.bodySha256 ?: "no_baseline")
        )
        if (reviewToken != null && reviewToken != token)
            throw DocumentsFailure("EXTERNAL_REVIEW_STALE")
        val title = note.title.take(270) + "（外部副本）"
        val result = mutableMapOf<String, Any?>(
            "protocolFormat" to ExternalNoteImportPolicy.FORMAT,
            "state" to review.state.name.lowercase(Locale.ROOT),
            "itemId" to id, "snapshotName" to snapshotName,
            "snapshotSha256" to snapshotHash,
            "baseSha256" to record.optString("hash"),
            "currentRoomBodySha256" to review.currentBodySha256,
            "currentRoomRevision" to note.revision,
            "exportedRevision" to record.optLong("revision"),
            "roomChanged" to review.roomChanged,
            "externalChanged" to review.externalChanged,
            "bothChanged" to (review.roomChanged && review.externalChanged),
            "canImportNewCopy" to review.canImportNewCopy,
            "needsReview" to review.needsReview,
            "reviewToken" to token,
            "suggestedTitle" to title,
            "bodyFormat" to "markdown",
            "previewExternal" to (review.body?.take(2400) ?: "不可解析的原始字节，已保全"),
            "previewRoom" to note.body.take(1200),
            "rawBytesPreserved" to true,
            "externalContentHandling" to "raw_markdown_body",
            "identityAndProtectedMetadataReadOnly" to true,
            "canOverwriteOriginal" to false,
            "canAutoMerge" to false,
            "threeWayBaseContentAvailable" to (baseText != null),
            "baselineEvidenceVerified" to (baseline != null),
            "basePreview" to baseText?.take(1200),
            "baseBodySha256" to baseline?.second?.bodySha256,
            "roomDiffFromBase" to roomDelta?.let { ExternalNoteThreeWayDiff.wire(it) },
            "externalDiffFromBase" to externalDelta?.let { ExternalNoteThreeWayDiff.wire(it) },
            "yamlReview" to yamlReview?.let { ExternalNoteSafeFrontmatter.wire(it) },
            "manualMergePlan" to ExternalNoteManualMerge.wire(mergePlan),
            "manualHunkPlan" to ExternalNoteManualHunkMerge.wire(hunkPlan),
            "sourceFreshnessChecked" to false,
            "providerCasGuaranteed" to false,
            "authorityActivated" to false
        )
        if (includeBody) {
            if (!review.canImportNewCopy)
                throw DocumentsFailure("EXTERNAL_COPY_NOT_ALLOWED")
            // A second observed read binds exact bytes to the same user-reviewed
            // token; caller must create an independent new B05 identity.
            result["importBody"] = review.body!!
            result["idempotencyKey"] = "external-import:" + id + ":" + snapshotHash
        }
        if (mergeChoices != null && hunkChoices != null)
            throw DocumentsFailure("EXTERNAL_MERGE_AMBIGUOUS_MODE")
        if (mergeChoices != null) {
            if (!includeBody || reviewToken == null || !review.canImportNewCopy)
                throw DocumentsFailure("EXTERNAL_MERGE_NOT_REVIEWED")
            val merged = try {
                ExternalNoteManualMerge.apply(baseText ?: "", note.body,
                    review.body ?: "", mergeChoices)
            } catch (error: IllegalArgumentException) {
                throw DocumentsFailure(error.message ?: "EXTERNAL_MERGE_INVALID")
            }
            val mergedHash = ContentContract.sha256(merged)
            result["mergeBody"] = merged
            result["mergeBodySha256"] = mergedHash
            result["mergeIdempotencyKey"] = "external-merge:" + id + ":" + mergedHash.take(32)
            result["mergeCandidateOnly"] = true
            result["authorityActivated"] = false
        }
        if (hunkChoices != null) {
            if (!includeBody || reviewToken == null || !review.canImportNewCopy)
                throw DocumentsFailure("EXTERNAL_HUNK_NOT_REVIEWED")
            val merged = try {
                ExternalNoteManualHunkMerge.apply(baseText ?: "", note.body,
                    review.body ?: "", hunkChoices)
            } catch (error: IllegalArgumentException) {
                throw DocumentsFailure(error.message ?: "EXTERNAL_HUNK_INVALID")
            }
            val mergedHash = ContentContract.sha256(merged)
            result["mergeBody"] = merged
            result["mergeBodySha256"] = mergedHash
            result["mergeIdempotencyKey"] = "external-hunk:" + id + ":" + mergedHash.take(32)
            result["mergeCandidateOnly"] = true
            result["authorityActivated"] = false
        }
        return result
    }

    @Synchronized fun inspectExternalNoteImport(itemId: String, snapshotName: String,
        expectedSnapshotSha256: String, database: ContentDatabase? = null):
        Map<String, Any?> = synchronized(workspaceLedgerLock) {
        groupOperation {
            externalNoteReviewInternal(itemId, snapshotName, expectedSnapshotSha256,
                null, false, database)
        }
    }

    @Synchronized fun openReviewedExternalNoteImport(itemId: String, snapshotName: String,
        expectedSnapshotSha256: String, expectedReviewToken: String,
        confirmed: Boolean, database: ContentDatabase? = null):
        Map<String, Any?> = synchronized(workspaceLedgerLock) {
        groupOperation {
            if (!confirmed) throw DocumentsFailure("CONFIRMATION_REQUIRED")
            WorkspaceGroupProtocol.requireSha(expectedReviewToken)
            externalNoteReviewInternal(itemId, snapshotName, expectedSnapshotSha256,
                expectedReviewToken, true, database)
        }
    }

    /**
     * Reconstruct from the currently verified BASE, Room transaction and
     * immutable EXTERNAL snapshot; no client-supplied body is accepted.
     * Even the "confirmed" path is read-only. Only the user's separate
     * ContentRepository.create call may create a NEW NOTE identity.
     */
    @Synchronized fun composeReviewedExternalManualMerge(
        itemId: String, snapshotName: String, expectedSnapshotSha256: String,
        expectedReviewToken: String, choices: List<String>, confirmed: Boolean,
        database: ContentDatabase? = null
    ): Map<String, Any?> = synchronized(workspaceLedgerLock) {
        groupOperation {
            WorkspaceGroupProtocol.requireSha(expectedReviewToken)
            val result = externalNoteReviewInternal(itemId, snapshotName,
                expectedSnapshotSha256, expectedReviewToken, true, database, choices)
            result + mapOf("mergeConfirmed" to confirmed, "canOverwriteOriginal" to false,
                "providerCasGuaranteed" to false, "authorityActivated" to false)
        }
    }

    /**
     * Bounded, explicit insert/delete hunk choices. Identical to the previous
     * line-by-line path in safety properties: fresh Room and SAF readback,
     * exact review token, output only for a separate new NOTE identity.
     * Preview and confirmed calls NEVER mutate the old NOTE or stable file.
     */
    @Synchronized fun composeReviewedExternalHunkMerge(
        itemId: String, snapshotName: String, expectedSnapshotSha256: String,
        expectedReviewToken: String, choices: List<String>, confirmed: Boolean,
        database: ContentDatabase? = null
    ): Map<String, Any?> = synchronized(workspaceLedgerLock) {
        groupOperation {
            if (choices.size > ExternalNoteManualHunkMerge.MAX_CHANGES)
                throw DocumentsFailure("EXTERNAL_HUNK_CHOICE_COUNT")
            WorkspaceGroupProtocol.requireSha(expectedReviewToken)
            val output = externalNoteReviewInternal(itemId, snapshotName,
                expectedSnapshotSha256, expectedReviewToken, true, database,
                hunkChoices = choices)
            output + mapOf("mergeConfirmed" to confirmed,
                "canOverwriteOriginal" to false,
                "providerCasGuaranteed" to false, "authorityActivated" to false)
        }
    }

    /** Minimal, validated file identity; the JSON record is not a grant of authority. */
    private fun migrationProjection(key: String, id: String): JSONObject? {
        val raw = prefs.getString(key + id, null) ?: return null
        val record = try { JSONObject(raw) }
            catch (_: Exception) { throw DocumentsFailure("INVALID_PROJECTION") }
        val rev = record.optLong("revision")
        val hash = record.optString("sha256")
        val name = record.optString("name")
        if (!OpenNoteMigrationPolicy.verifyName(id, rev, hash, name) ||
            record.optString("tree").isBlank() ||
            record.optString("workspaceId").isBlank() ||
            (key == "migration:" && record.optString("documentId").isBlank())) {
            throw DocumentsFailure("INVALID_PROJECTION")
        }
        val schema = record.optString("schema", "note.v1")
        if (schema !in setOf("note.v1", "note.v2")) {
            throw DocumentsFailure("INVALID_PROJECTION")
        }
        val bodyHash = record.optString("sourceBodyHash")
        if (bodyHash.isNotBlank() && !Regex("[0-9a-f]{64}").matches(bodyHash)) {
            throw DocumentsFailure("INVALID_PROJECTION")
        }
        return record
    }

    private fun migrationScope(record: JSONObject, scope: Scope) {
        if (record.optString("tree") != scope.tree.toString() ||
            record.optString("workspaceId") != scope.root.id) {
            throw DocumentsFailure("MIGRATION_REQUIRED")
        }
    }

    /**
     * Prepare a durable intent before writing an immutable migration candidate.
     * Retrying the same source reuses the file after SHA verification; other
     * intents are rejected until the pending candidate has been reconciled.
     * No version pointer is promoted, Room remains authoritative.
     */
    @Synchronized fun stageNoteMigration(
        itemId: String, revision: Long, title: String, body: String,
        expectedBodyHash: String? = null,
        metadata: Map<String, Any?>? = null
    ): Map<String, Any?> {
        val id = ContentContract.uuid(itemId)
        ContentContract.requireUnicode(title)
        ContentContract.requireUnicode(body)
        val sourceBodyHash = ContentContract.sha256(body)
        if (expectedBodyHash != null && expectedBodyHash != sourceBodyHash) {
            throw DocumentsFailure("SOURCE_BODY_CHANGED")
        }
        val schema = if (metadata == null) "note.v1" else "note.v2"
        val text = try {
            if (metadata == null) OpenNoteMarkdown.render(id, revision, title, body)
            else OpenNoteMarkdown.renderV2(id, revision, title, body, metadata)
        } catch (_: Exception) { throw DocumentsFailure("INVALID_METADATA") }
        val content = bytes(text, maxPortableBytes)
        val hash = sha(content)
        val name = OpenNoteMarkdown.candidateName(id, revision, hash)
        val scope = access(true)

        val previous = migrationProjection("migration:", id)
        if (previous != null) {
            migrationScope(previous, scope)
            val verdict = try {
                OpenNoteMigrationPolicy.decide(
                    previous.optLong("revision"), previous.optString("sha256"), revision, hash)
            } catch (_: IllegalArgumentException) {
                throw DocumentsFailure("INVALID_PROJECTION")
            }
            when (verdict) {
                OpenNoteMigrationPolicy.Decision.STALE_REVISION ->
                    throw DocumentsFailure("STALE_REVISION")
                OpenNoteMigrationPolicy.Decision.REVISION_CONFLICT -> {
                    // An explicit upgrade from the old incomplete v1 envelope
                    // may create a new immutable v2 candidate at the same Room
                    // revision; the v1 file is retained for manual review.
                    if (previous.optString("schema", "note.v1") != "note.v1" ||
                        schema != "note.v2" ||
                        previous.optLong("revision") != revision) {
                        throw DocumentsFailure("REVISION_PAYLOAD_CONFLICT")
                    }
                }
                else -> Unit
            }
            // Never replace a previous mapping if its backing bytes were edited
            // or disappeared. The user must resolve that ambiguity explicitly.
            val prev = children(scope.tree, scope.notes.id)
                .singleOrNull { it.id == previous.optString("documentId") &&
                    it.name == previous.optString("name") }
                ?: throw DocumentsFailure("MIGRATION_BASE_MISSING")
            if (sha(read(scope.tree, prev.id, maxPortableBytes)) != previous.optString("sha256")) {
                throw DocumentsFailure("MIGRATION_BASE_CONFLICT")
            }
        }
        val pending = migrationProjection("migration_pending:", id)
        if (pending != null) {
            migrationScope(pending, scope)
            if (pending.optString("name") != name ||
                pending.optString("sha256") != hash ||
                pending.optLong("revision") != revision ||
                pending.optString("schema", "note.v1") != schema ||
                (pending.optString("sourceBodyHash").isNotEmpty() &&
                    pending.optString("sourceBodyHash") != sourceBodyHash)) {
                throw DocumentsFailure("MIGRATION_PENDING_RECOVERY")
            }
        } else {
            // Commit the intent before creating the SAF document, so a crash
            // between writing and mapping leaves recoverable state.
            val prepared = JSONObject().put("tree", scope.tree.toString())
                .put("workspaceId", scope.root.id)
                .put("name", name).put("sha256", hash)
                .put("revision", revision).put("sourceBodyHash", sourceBodyHash)
                .put("schema", schema).put("state", "prepared")
            if (!prefs.edit().putString("migration_pending:$id", prepared.toString()).commit()) {
                throw DocumentsFailure("STATE_NOT_SAVED")
            }
        }

        val existing = child(scope.tree, scope.notes.id, name)
        val file = existing ?: createFile(scope.tree, scope.notes, name)
        if (existing == null) {
            try {
                resolver.openOutputStream(documentUri(scope.tree, file.id), "wt")?.use {
                    it.write(content)
                    it.flush()
                } ?: throw DocumentsFailure("PROVIDER_UNAVAILABLE")
            } catch (e: DocumentsFailure) {
                throw e
            } catch (_: SecurityException) {
                throw DocumentsFailure("PERMISSION_REVOKED")
            } catch (_: Exception) {
                throw DocumentsFailure("WRITE_UNCERTAIN")
            }
        }
        // Do not adopt a same-name but different-content file after a crash.
        if (sha(read(scope.tree, file.id, maxPortableBytes)) != hash) {
            throw DocumentsFailure(if (existing == null) "WRITE_UNCERTAIN" else "FILE_CONFLICT")
        }
        val record = JSONObject().put("tree", scope.tree.toString())
            .put("workspaceId", scope.root.id).put("documentId", file.id)
            .put("name", name).put("sha256", hash).put("revision", revision)
            .put("sourceBodyHash", sourceBodyHash).put("schema", schema)
            .put("state", "candidate_only")
        if (!prefs.edit().putString("migration:$id", record.toString())
                .remove("migration_pending:$id").commit()) {
            throw DocumentsFailure("STATE_NOT_SAVED")
        }
        return mapOf("state" to "candidate_only", "name" to name,
            "sha256" to hash, "revision" to revision,
            "sourceBodyHash" to sourceBodyHash, "schema" to schema,
            "unchanged" to (existing != null))
    }

    /**
     * Read-only crash recovery inspection. 'verified' means that the candidate
     * bytes match the staged hash, NOT that Room is up-to-date or was migrated.
     */
    @Synchronized fun inspectNoteMigration(
        itemId: String, currentRevision: Long? = null, currentBodyHash: String? = null
    ): Map<String, Any?> {
        val id = ContentContract.uuid(itemId)
        val pending = migrationProjection("migration_pending:", id)
        val committed = migrationProjection("migration:", id)
        val record = pending ?: committed
            ?: return mapOf("state" to "not_staged", "itemId" to id)
        val scope = access(false)
        migrationScope(record, scope)
        val name = record.optString("name")
        val revision = record.optLong("revision")
        val expected = record.optString("sha256")
        val match = if (pending != null) {
            child(scope.tree, scope.notes.id, name)
        } else {
            children(scope.tree, scope.notes.id)
                .singleOrNull { it.id == record.optString("documentId") && it.name == name }
        }
        val state = if (match == null) "missing" else {
            val actual = sha(read(scope.tree, match.id, maxPortableBytes))
            if (actual == expected) "verified" else "conflict"
        }
        val sourceState = try {
            OpenNoteMigrationPolicy.source(
                revision, record.optString("sourceBodyHash").takeIf { it.isNotBlank() },
                currentRevision, currentBodyHash
            ).name.lowercase(Locale.ROOT)
        } catch (_: IllegalArgumentException) { throw DocumentsFailure("INVALID_INPUT") }
        return mapOf("state" to (if (pending != null) "pending_$state" else state),
            "sourceState" to sourceState, "itemId" to id, "name" to name,
            "revision" to revision, "expectedSha256" to expected,
            "schema" to record.optString("schema", "note.v1"),
            "pendingRecovery" to (pending != null))
    }

    /**
     * Finish a crash-interrupted mapping only after independently checking that
     * the user's current Room source matches the persisted source fingerprint.
     * This writes the mapping receipt, never edits SAF bytes or Room content.
     */
    @Synchronized fun recoverStagedNoteMigration(
        itemId: String, currentRevision: Long, currentBodyHash: String
    ): Map<String, Any?> {
        val id = ContentContract.uuid(itemId)
        val pending = migrationProjection("migration_pending:", id)
            ?: return mapOf("state" to "not_pending", "itemId" to id)
        val verdict = try {
            OpenNoteMigrationPolicy.source(
                pending.optLong("revision"),
                pending.optString("sourceBodyHash").takeIf { it.isNotBlank() },
                currentRevision, currentBodyHash)
        } catch (_: IllegalArgumentException) {
            throw DocumentsFailure("INVALID_INPUT")
        }
        if (verdict != OpenNoteMigrationPolicy.SourceCheck.CURRENT) {
            throw DocumentsFailure("MIGRATION_SOURCE_STALE")
        }
        val scope = access(true)
        migrationScope(pending, scope)
        val previous = migrationProjection("migration:", id)
        if (previous != null) {
            migrationScope(previous, scope)
            val decision = try {
                OpenNoteMigrationPolicy.decide(previous.optLong("revision"),
                    previous.optString("sha256"), pending.optLong("revision"),
                    pending.optString("sha256"))
            } catch (_: IllegalArgumentException) { throw DocumentsFailure("INVALID_PROJECTION") }
            if (decision in setOf(OpenNoteMigrationPolicy.Decision.STALE_REVISION,
                OpenNoteMigrationPolicy.Decision.REVISION_CONFLICT) &&
                !(decision == OpenNoteMigrationPolicy.Decision.REVISION_CONFLICT &&
                    previous.optString("schema", "note.v1") == "note.v1" &&
                    pending.optString("schema", "note.v1") == "note.v2" &&
                    previous.optLong("revision") == pending.optLong("revision"))) {
                throw DocumentsFailure("MIGRATION_BASE_CONFLICT")
            }
            val oldFile = children(scope.tree, scope.notes.id).singleOrNull {
                it.id == previous.optString("documentId") &&
                    it.name == previous.optString("name")
            } ?: throw DocumentsFailure("MIGRATION_BASE_MISSING")
            if (sha(read(scope.tree, oldFile.id, maxPortableBytes)) != previous.optString("sha256")) {
                throw DocumentsFailure("MIGRATION_BASE_CONFLICT")
            }
        }
        val name = pending.optString("name")
        val file = child(scope.tree, scope.notes.id, name)
            ?: return mapOf("state" to "pending_missing", "itemId" to id)
        if (sha(read(scope.tree, file.id, maxPortableBytes)) != pending.optString("sha256")) {
            throw DocumentsFailure("MIGRATION_PENDING_CONFLICT")
        }
        val committed = JSONObject(pending.toString())
            .put("documentId", file.id).put("state", "candidate_only")
        if (!prefs.edit().putString("migration:$id", committed.toString())
                .remove("migration_pending:$id").commit()) {
            throw DocumentsFailure("STATE_NOT_SAVED")
        }
        return mapOf("state" to "candidate_only", "itemId" to id,
            "name" to name, "revision" to pending.optLong("revision"),
            "recovered" to true, "schema" to pending.optString("schema", "note.v1"))
    }

    /**
     * List recognizable candidate filenames without assuming they are trusted.
     * Older untracked files may be orphaned after a crash. No bytes or Room
     * records are modified or imported by this method.
     */
    @Synchronized fun scanNoteMigrationCandidates(itemId: String): Map<String, Any?> {
        val id = ContentContract.uuid(itemId)
        val scope = access(false)
        val tracked = listOfNotNull(
            migrationProjection("migration:", id),
            migrationProjection("migration_pending:", id)
        ).onEach { migrationScope(it, scope) }
            .map { it.optString("name") }.toSet()
        val found = children(scope.tree, scope.notes.id)
            .filter { OpenNoteMigrationPolicy.parseName(it.name)?.id == id }
        val untracked = found.filter { it.name !in tracked }
        return mapOf("state" to "scanned", "trackedCount" to found.size - untracked.size,
            "untrackedCount" to untracked.size, "truncated" to (untracked.size > 32),
            "untrackedNames" to untracked.take(32).map { it.name })
    }

    /** Inspect unmapped legacy Markdown with exact observed bytes, no adoption. */
    @Synchronized fun inspectNoteOrphan(
        itemId: String, candidateName: String
    ): Map<String, Any?> {
        val id = ContentContract.uuid(itemId)
        val parsed = OpenNoteMigrationPolicy.parseName(candidateName)
            ?: throw DocumentsFailure("INVALID_ORPHAN")
        if (parsed.id != id) throw DocumentsFailure("INVALID_ORPHAN")
        val scope = access(false)
        val files = children(scope.tree, scope.notes.id)
        val found = files.filter { it.name == candidateName }
        if (found.size != 1) throw DocumentsFailure(
            if (found.isEmpty()) "ORPHAN_MISSING" else "ORPHAN_AMBIGUOUS")
        val tracked = listOfNotNull(
            migrationProjection("migration:", id),
            migrationProjection("migration_pending:", id)
        ).onEach { migrationScope(it, scope) }
            .map { it.optString("name") }.toSet()
        if (candidateName in tracked) throw DocumentsFailure("ORPHAN_IS_TRACKED")
        val linked = try { candidateHead(scope, id, files) }
            catch (_: DocumentsFailure) { null }
        if (linked?.entry?.candidateName == candidateName)
            throw DocumentsFailure("ORPHAN_IS_REFERENCED")
        val raw = read(scope.tree, found.single().id, maxPortableBytes)
        val observedSha256 = sha(raw)
        return mapOf<String, Any?>(
            "state" to "untracked_candidate",
            "itemId" to id, "candidateName" to candidateName,
            "sourceRevision" to parsed.revision,
            "observedSha256" to observedSha256,
            "filenameHashMatchesBytes" to
                (observedSha256.take(12) == parsed.digestPrefix),
            "byteLength" to raw.size,
            "allowedActions" to listOf("inspect", "preserve_evidence"),
            "authority" to "none", "sourceRevisionChecked" to false,
            "deletionAllowed" to false
        )
    }

    /**
     * User-confirmed byte-for-byte copy into the EXISTING S00 recovery bucket.
     * Does not call a new file engine; same SAF document helpers and
     * WorkspaceFileRecoveryPolicy preservation naming are reused.
     */
    @Synchronized fun preserveNoteOrphan(
        itemId: String, candidateName: String,
        expectedObservedSha256: String, confirmed: Boolean
    ): Map<String, Any?> = synchronized(workspaceLedgerLock) {
        if (!confirmed) throw DocumentsFailure("CONFIRMATION_REQUIRED")
        val id = ContentContract.uuid(itemId)
        if (!Regex("[0-9a-f]{64}").matches(expectedObservedSha256))
            throw DocumentsFailure("INVALID_HASH")
        val inspection = inspectNoteOrphan(id, candidateName)
        if (inspection["observedSha256"] != expectedObservedSha256)
            throw DocumentsFailure("EVIDENCE_CHANGED")
        val revision = inspection["sourceRevision"] as? Long
            ?: throw DocumentsFailure("INVALID_ORPHAN")
        val scope = access(true)
        val original = children(scope.tree, scope.notes.id)
            .singleOrNull { it.name == candidateName }
            ?: throw DocumentsFailure("ORPHAN_MISSING")
        val content = read(scope.tree, original.id, maxPortableBytes)
        if (sha(content) != expectedObservedSha256)
            throw DocumentsFailure("EVIDENCE_CHANGED")
        val target = WorkspaceFileLedger.Target(
            "notes", id, "Notes/note-$id.md", revision,
            expectedObservedSha256, "note.v2").validate()
        val ledger = workspaceLedgerFolder(scope.tree, scope.root, target, true)
            ?: throw DocumentsFailure("LEDGER_UNAVAILABLE")
        val pendingKey = "note_orphan_preserve_pending:$id"
        val intent = listOf(scope.root.id, candidateName,
            expectedObservedSha256, original.id).joinToString("|")
        val oldIntent = prefs.getString(pendingKey, null)
        if (oldIntent != null && oldIntent != intent)
            throw DocumentsFailure("EVIDENCE_PENDING_CONFLICT")
        if (oldIntent == null &&
            !prefs.edit().putString(pendingKey, intent).commit())
            throw DocumentsFailure("STATE_NOT_SAVED")
        val directory = folder(scope.tree, ledger, "recovery", true)
        val name = WorkspaceFileRecoveryPolicy.preservationName(
            expectedObservedSha256)
        val existing = child(scope.tree, directory.id, name)
        val copy = existing ?: createFile(scope.tree, directory, name)
        if (existing == null) {
            if (read(scope.tree, copy.id, maxPortableBytes).isNotEmpty())
                throw DocumentsFailure("UNSAFE_CREATE_COLLISION")
            try {
                resolver.openOutputStream(documentUri(scope.tree, copy.id), "wt")
                    ?.use { it.write(content); it.flush() }
                    ?: throw DocumentsFailure("PROVIDER_UNAVAILABLE")
            } catch (e: DocumentsFailure) { throw e }
            catch (_: SecurityException) { throw DocumentsFailure("PERMISSION_REVOKED") }
            catch (_: Exception) { throw DocumentsFailure("WRITE_UNCERTAIN") }
        }
        if (sha(read(scope.tree, copy.id, maxPortableBytes)) !=
                expectedObservedSha256 ||
            sha(read(scope.tree, original.id, maxPortableBytes)) !=
                expectedObservedSha256)
            throw DocumentsFailure("EVIDENCE_COPY_CONFLICT")
        if (!prefs.edit().putBoolean(workspaceSeenKey(target), true)
                .remove(pendingKey).commit())
            throw DocumentsFailure("STATE_NOT_SAVED")
        return@synchronized mapOf<String, Any?>(
            "state" to "evidence_preserved", "itemId" to id,
            "copyName" to name, "copySha256" to expectedObservedSha256,
            "originalFileRetained" to true, "deletedFiles" to 0,
            "authority" to "none", "resolvedConflict" to false,
            "providerCasGuaranteed" to false,
            "unchanged" to (existing != null)
        )
    }

    /**
     * File-only recovery preview for a portable note.v2. This does not consult
     * Room, local migration mappings or file write receipts, so it can be used
     * to reconstruct a record even if the private index is lost. It NEVER
     * marks an external candidate as authoritative.
     *
     * A name embeds only the first 12 SHA-256 hex digits; this is an integrity
     * hint, not a signature or an authorization to execute referenced actions.
     */
    @Synchronized fun previewPortableNote(itemId: String): Map<String, Any?> {
        val id = ContentContract.uuid(itemId)
        val scope = access(false)
        val directory = children(scope.tree, scope.notes.id)
        val head = candidateHead(scope, id, directory)
        val revisions = directory.mapNotNull { file ->
            val parsed = OpenNoteMigrationPolicy.parseName(file.name)
            if (parsed?.id == id) parsed to file else null
        }
        if (revisions.isEmpty()) {
            if (head != null) throw DocumentsFailure("COMMIT_CANDIDATE_MISSING")
            return mapOf("state" to "not_found", "itemId" to id)
        }
        val highest = head?.entry?.sourceRevision ?: revisions.maxOf { it.first.revision }
        val latest = if (head != null) {
            revisions.filter { it.first.revision == highest &&
                it.second.name == head.entry.candidateName }
                .also { if (it.size != 1) throw DocumentsFailure("COMMIT_CANDIDATE_MISSING") }
        } else revisions.filter { it.first.revision == highest }
        var snapshot: OpenNotePortableReader.Snapshot? = null
        var acceptedName: String? = null
        var acceptedSha256: String? = null
        for ((name, file) in latest) {
            val raw = read(scope.tree, file.id, maxPortableBytes)
            val digest = sha(raw)
            if (!digest.startsWith(name.digestPrefix) ||
                (head != null && digest != head.entry.candidateSha256)) {
                throw DocumentsFailure("PORTABLE_FILE_CHANGED")
            }
            val text = try {
                Charsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(raw)).toString()
            } catch (_: Exception) { throw DocumentsFailure("INVALID_UTF8") }
            // An old v1 snapshot contains incomplete metadata. It must never
            // win over a complete v2 at the same source revision.
            if (text.startsWith("---\nomni_schema: note.v1\n")) continue
            val parsed = try { OpenNotePortableReader.parse(text) }
                catch (_: Exception) { throw DocumentsFailure("INVALID_PORTABLE_NOTE") }
            if (parsed.id != id || parsed.revision != name.revision) {
                throw DocumentsFailure("PORTABLE_IDENTITY_CONFLICT")
            }
            if (snapshot != null) throw DocumentsFailure("PORTABLE_REVISION_CONFLICT")
            snapshot = parsed
            acceptedName = file.name
            acceptedSha256 = digest
        }
        val note = snapshot ?: throw DocumentsFailure("PORTABLE_SCHEMA_INCOMPLETE")
        val fileHash = acceptedSha256 ?: throw DocumentsFailure("PORTABLE_FILE_CHANGED")
        val candidateName = acceptedName ?: throw DocumentsFailure("PORTABLE_FILE_CHANGED")
        val receipt = OpenNoteAttestation.Record(
            itemId = id, revision = note.revision,
            candidateName = candidateName, candidateSha256 = fileHash,
            bodySha256 = note.bodyHash
        )
        val expectedMarkerName = OpenNoteAttestation.fileName(receipt)
        val prefix = "note-$id-attest-r${note.revision}-"
        val markers = directory.filter { it.name.startsWith(prefix) }
        if (markers.size > 1 || (markers.size == 1 &&
            markers.single().name != expectedMarkerName)) {
            throw DocumentsFailure("ATTESTATION_REVISION_CONFLICT")
        }
        val attested = if (markers.isEmpty()) false else {
            val contents = read(scope.tree, markers.single().id)
            val recorded = try {
                OpenNoteAttestation.decode(contents.toString(Charsets.UTF_8))
            } catch (_: Exception) { throw DocumentsFailure("ATTESTATION_CONFLICT") }
            if (recorded != receipt) throw DocumentsFailure("ATTESTATION_CONFLICT")
            true
        }
        return mapOf(
            "state" to "file_preview_unverified", "itemId" to id,
            "revision" to note.revision, "title" to note.title,
            "body" to note.body, "bodyFormat" to note.bodyFormat,
            "bodyHash" to note.bodyHash, "name" to candidateName,
            "metadata" to note.metadata, "attested" to attested,
            "candidateHead" to (head != null),
            "candidateGeneration" to head?.entry?.generation,
            "candidateCommitSha256" to head?.sha256,
            "authority" to "none"
        )
    }

    /**
     * Durable, user-readable portable proof that a specific note.v2 candidate
     * matches the current B05 record at the moment of checking.
     *
     * This is append-only and independent of private SharedPreferences after
     * writing. It is NOT an active-head pointer or a cutover: Room remains the
     * sole writer and may change immediately afterwards.
     */
    @Synchronized fun attestNoteCandidate(
        itemId: String, currentRevision: Long, currentBodyHash: String
    ): Map<String, Any?> {
        val id = ContentContract.uuid(itemId)
        if (migrationProjection("migration_pending:", id) != null) {
            throw DocumentsFailure("MIGRATION_PENDING_RECOVERY")
        }
        val record = migrationProjection("migration:", id)
            ?: throw DocumentsFailure("MIGRATION_NOT_STAGED")
        if (record.optString("schema", "note.v1") != "note.v2") {
            throw DocumentsFailure("PORTABLE_SCHEMA_INCOMPLETE")
        }
        val source = try {
            OpenNoteMigrationPolicy.source(record.optLong("revision"),
                record.optString("sourceBodyHash").takeIf { it.isNotBlank() },
                currentRevision, currentBodyHash)
        } catch (_: IllegalArgumentException) {
            throw DocumentsFailure("INVALID_INPUT")
        }
        if (source != OpenNoteMigrationPolicy.SourceCheck.CURRENT) {
            throw DocumentsFailure("MIGRATION_SOURCE_STALE")
        }
        val scope = access(true)
        migrationScope(record, scope)
        val notes = children(scope.tree, scope.notes.id)
        val sourceFile = notes.singleOrNull {
            it.id == record.optString("documentId") &&
                it.name == record.optString("name")
        } ?: throw DocumentsFailure("MIGRATION_BASE_MISSING")
        val raw = read(scope.tree, sourceFile.id, maxPortableBytes)
        val digest = sha(raw)
        if (digest != record.optString("sha256")) {
            throw DocumentsFailure("MIGRATION_BASE_CONFLICT")
        }
        val text = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(raw)).toString()
        } catch (_: Exception) { throw DocumentsFailure("INVALID_UTF8") }
        val parsed = try { OpenNotePortableReader.parse(text) }
            catch (_: Exception) { throw DocumentsFailure("INVALID_PORTABLE_NOTE") }
        if (parsed.id != id || parsed.revision != currentRevision ||
            parsed.bodyHash != currentBodyHash) {
            throw DocumentsFailure("MIGRATION_SOURCE_STALE")
        }
        val attestation = OpenNoteAttestation.Record(
            itemId = id, revision = parsed.revision,
            candidateName = sourceFile.name, candidateSha256 = digest,
            bodySha256 = parsed.bodyHash
        )
        val name = OpenNoteAttestation.fileName(attestation)
        val value = OpenNoteAttestation.encode(attestation)
        // Same-revision concurrent variants are evidence of a conflict and
        // must never be silently treated as one authoritative version.
        val prefix = "note-$id-attest-r${parsed.revision}-"
        if (notes.any { it.name.startsWith(prefix) && it.name != name }) {
            throw DocumentsFailure("ATTESTATION_REVISION_CONFLICT")
        }
        val old = child(scope.tree, scope.notes.id, name)
        val target = old ?: createFile(scope.tree, scope.notes, name)
        if (old == null) {
            try {
                resolver.openOutputStream(documentUri(scope.tree, target.id), "wt")?.use {
                    it.write(value.toByteArray(Charsets.UTF_8))
                    it.flush()
                } ?: throw DocumentsFailure("PROVIDER_UNAVAILABLE")
            } catch (e: DocumentsFailure) { throw e }
            catch (_: SecurityException) { throw DocumentsFailure("PERMISSION_REVOKED") }
            catch (_: Exception) { throw DocumentsFailure("WRITE_UNCERTAIN") }
        }
        val verified = read(scope.tree, target.id)
        if (!verified.contentEquals(value.toByteArray(Charsets.UTF_8))) {
            throw DocumentsFailure("ATTESTATION_CONFLICT")
        }
        return mapOf("state" to "attested_candidate", "itemId" to id,
            "file" to name, "revision" to parsed.revision,
            "fileSha256" to digest, "authority" to "none",
            "unchanged" to (old != null))
    }


    companion object {
        // SAF bridge instances are short-lived; per-instance @Synchronized
        // cannot serialize commits across them. This only protects one process.
        private val candidateCommitLock = Any()
        private val workspaceLedgerLock = Any()
    }

    /** Only SAF files are used to recover candidate commit-chain history. */
    private fun candidateHead(scope: Scope, id: String, directory: List<Node>): OpenNoteCommitChain.Head? {
        val markers = directory.filter { OpenNoteCommitChain.isPossibleName(it.name, id) }
        if (markers.size > OpenNoteCommitChain.MAX_COMMITS) throw DocumentsFailure("COMMIT_HISTORY_LIMIT")
        if (markers.any { !OpenNoteCommitChain.matchesName(it.name, id) }) {
            throw DocumentsFailure("COMMIT_CHAIN_CONFLICT")
        }
        val records = markers.map { file ->
            val bytes = read(scope.tree, file.id, 4096)
            val text = try {
                Charsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString()
            } catch (_: Exception) { throw DocumentsFailure("COMMIT_CHAIN_CONFLICT") }
            OpenNoteCommitChain.FileRecord(file.name, text)
        }
        return try { OpenNoteCommitChain.resolve(id, records) }
            catch (_: IllegalArgumentException) { throw DocumentsFailure("COMMIT_CHAIN_CONFLICT") }
    }

    /**
     * Append an immutable candidate head only after verifying the live B05
     * source, canonical note.v2 bytes and portable attestation. This is NOT
     * an authoritative read/write cutover. Forks fail closed on re-scan.
     */
    @Synchronized fun commitNoteCandidate(
        itemId: String, currentRevision: Long, currentBodyHash: String
    ): Map<String, Any?> = synchronized(candidateCommitLock) {
        val id = ContentContract.uuid(itemId)
        if (migrationProjection("migration_pending:", id) != null) {
            throw DocumentsFailure("MIGRATION_PENDING_RECOVERY")
        }
        val mapping = migrationProjection("migration:", id)
            ?: throw DocumentsFailure("MIGRATION_NOT_STAGED")
        if (mapping.optString("schema", "note.v1") != "note.v2") {
            throw DocumentsFailure("PORTABLE_SCHEMA_INCOMPLETE")
        }
        val source = try {
            OpenNoteMigrationPolicy.source(mapping.optLong("revision"),
                mapping.optString("sourceBodyHash").takeIf { it.isNotBlank() },
                currentRevision, currentBodyHash)
        } catch (_: IllegalArgumentException) { throw DocumentsFailure("INVALID_INPUT") }
        if (source != OpenNoteMigrationPolicy.SourceCheck.CURRENT) {
            throw DocumentsFailure("MIGRATION_SOURCE_STALE")
        }
        val scope = access(true)
        migrationScope(mapping, scope)
        val directory = children(scope.tree, scope.notes.id)
        val candidate = directory.singleOrNull {
            it.id == mapping.optString("documentId") &&
                it.name == mapping.optString("name")
        } ?: throw DocumentsFailure("MIGRATION_BASE_MISSING")
        val bytes = read(scope.tree, candidate.id, maxPortableBytes)
        val digest = sha(bytes)
        if (digest != mapping.optString("sha256")) throw DocumentsFailure("MIGRATION_BASE_CONFLICT")
        val text = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: Exception) { throw DocumentsFailure("INVALID_UTF8") }
        val note = try { OpenNotePortableReader.parse(text) }
            catch (_: Exception) { throw DocumentsFailure("INVALID_PORTABLE_NOTE") }
        if (note.id != id || note.revision != currentRevision ||
            note.bodyHash != currentBodyHash) throw DocumentsFailure("MIGRATION_SOURCE_STALE")
        val proof = OpenNoteAttestation.Record(
            id, note.revision, candidate.name, digest, note.bodyHash)
        val proofName = OpenNoteAttestation.fileName(proof)
        val proofPrefix = "note-$id-attest-r${note.revision}-"
        if (directory.any { it.name.startsWith(proofPrefix) && it.name != proofName }) {
            throw DocumentsFailure("ATTESTATION_REVISION_CONFLICT")
        }
        val marker = directory.singleOrNull { it.name == proofName }
            ?: throw DocumentsFailure("ATTESTATION_REQUIRED")
        val evidence = try {
            OpenNoteAttestation.decode(
                read(scope.tree, marker.id, 4096).toString(Charsets.UTF_8))
        } catch (_: Exception) { throw DocumentsFailure("ATTESTATION_CONFLICT") }
        if (evidence != proof) throw DocumentsFailure("ATTESTATION_CONFLICT")

        val previous = candidateHead(scope, id, directory)
        val pendingKey = "candidate_commit_pending:$id"
        val pending = prefs.getString(pendingKey, null)
        if (previous?.entry?.sourceRevision == note.revision) {
            if (previous.entry.candidateSha256 != digest ||
                previous.entry.bodySha256 != note.bodyHash ||
                previous.entry.candidateName != candidate.name) {
                throw DocumentsFailure("COMMIT_REVISION_CONFLICT")
            }
            if (pending != null && pending != OpenNoteCommitChain.encode(previous.entry)) {
                throw DocumentsFailure("COMMIT_PENDING_CONFLICT")
            }
            if (pending != null && !prefs.edit().remove(pendingKey).commit()) {
                throw DocumentsFailure("STATE_NOT_SAVED")
            }
            return@synchronized mapOf(
                "state" to "candidate_head_only", "authority" to "none",
                "generation" to previous.entry.generation,
                "revision" to note.revision, "file" to previous.fileName,
                "unchanged" to true)
        }
        val next = try {
            OpenNoteCommitChain.next(id, previous, note.revision,
                candidate.name, digest, note.bodyHash)
        } catch (_: IllegalArgumentException) {
            throw DocumentsFailure("COMMIT_REVISION_CONFLICT")
        }
        val serialized = OpenNoteCommitChain.encode(next)
        val filename = OpenNoteCommitChain.fileName(next)
        if (pending != null && pending != serialized) {
            throw DocumentsFailure("COMMIT_PENDING_CONFLICT")
        }
        if (pending == null && !prefs.edit().putString(pendingKey, serialized).commit()) {
            throw DocumentsFailure("STATE_NOT_SAVED")
        }
        val old = child(scope.tree, scope.notes.id, filename)
        val file = old ?: createFile(scope.tree, scope.notes, filename)
        if (old == null) {
            try {
                resolver.openOutputStream(documentUri(scope.tree, file.id), "wt")?.use {
                    it.write(serialized.toByteArray(Charsets.UTF_8))
                    it.flush()
                } ?: throw DocumentsFailure("PROVIDER_UNAVAILABLE")
            } catch (e: DocumentsFailure) { throw e }
            catch (_: SecurityException) { throw DocumentsFailure("PERMISSION_REVOKED") }
            catch (_: Exception) { throw DocumentsFailure("WRITE_UNCERTAIN") }
        }
        if (!read(scope.tree, file.id, 4096).contentEquals(serialized.toByteArray(Charsets.UTF_8))) {
            throw DocumentsFailure("COMMIT_MARKER_CONFLICT")
        }
        // Re-scan verifies the new marker is the unique linked tip.
        val head = candidateHead(scope, id, children(scope.tree, scope.notes.id))
            ?: throw DocumentsFailure("COMMIT_CHANGED_DURING_WRITE")
        if (head.sha256 != OpenNoteCommitChain.sha256(next)) {
            throw DocumentsFailure("COMMIT_CHANGED_DURING_WRITE")
        }
        if (!prefs.edit().remove(pendingKey).commit()) throw DocumentsFailure("STATE_NOT_SAVED")
        return@synchronized mapOf(
            "state" to "candidate_head_only", "authority" to "none",
            "generation" to next.generation, "revision" to next.sourceRevision,
            "file" to filename, "commitSha256" to head.sha256,
            "unchanged" to (old != null))
    }

    /** Read the candidate chain entirely from SAF, not Room/private prefs. */
    @Synchronized fun inspectCandidateCommit(itemId: String): Map<String, Any?> {
        val id = ContentContract.uuid(itemId)
        val scope = access(false)
        val directory = children(scope.tree, scope.notes.id)
        val head = candidateHead(scope, id, directory)
            ?: return mapOf("state" to "no_candidate_head",
                "itemId" to id, "authority" to "none")
        val file = directory.singleOrNull { it.name == head.entry.candidateName }
            ?: throw DocumentsFailure("COMMIT_CANDIDATE_MISSING")
        val raw = read(scope.tree, file.id, maxPortableBytes)
        if (sha(raw) != head.entry.candidateSha256) {
            throw DocumentsFailure("COMMIT_CANDIDATE_CHANGED")
        }
        val note = try {
            val text = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(raw)).toString()
            OpenNotePortableReader.parse(text)
        } catch (_: Exception) { throw DocumentsFailure("INVALID_PORTABLE_NOTE") }
        if (note.id != id || note.revision != head.entry.sourceRevision ||
            note.bodyHash != head.entry.bodySha256) {
            throw DocumentsFailure("COMMIT_CANDIDATE_CHANGED")
        }
        return mapOf(
            "state" to "candidate_head_only", "itemId" to id,
            "generation" to head.entry.generation,
            "revision" to head.entry.sourceRevision,
            "file" to head.entry.candidateName,
            "commitFile" to head.fileName,
            "commitSha256" to head.sha256,
            "authority" to "none")
    }

    /** Non-destructive alternative to a collision or a format change. */
    @Synchronized fun publishCopy(
        itemId: String, format: String, body: String
    ): Map<String, Any?> {
        val id = ContentContract.uuid(itemId)
        val scope = access(true)
        val content = bytes(body)
        val ext = extension(format)
        repeat(6) {
            val name = "note-$id-copy-" + UUID.randomUUID().toString().take(8) + ".$ext"
            if (child(scope.tree, scope.notes.id, name) != null) return@repeat
            val file = createFile(scope.tree, scope.notes, name)
            try {
                resolver.openOutputStream(documentUri(scope.tree, file.id), "wt")
                    ?.use { it.write(content); it.flush() }
                    ?: throw DocumentsFailure("PROVIDER_UNAVAILABLE")
                if (sha(read(scope.tree, file.id)) != sha(content)) {
                    throw DocumentsFailure("WRITE_UNCERTAIN")
                }
            } catch (e: DocumentsFailure) {
                throw e
            } catch (_: Exception) {
                throw DocumentsFailure("WRITE_UNCERTAIN")
            }
            return mapOf("state" to "copied", "name" to name, "sha256" to sha(content))
        }
        throw DocumentsFailure("FILE_CONFLICT")
    }

    /** Preview external bytes, never silently mutate Room or tracked hash. */
    @Synchronized fun inspectNote(itemId: String): Map<String, Any?> {
        val id = ContentContract.uuid(itemId)
        val scope = access(false)
        val record = projection(id) ?: throw DocumentsFailure("NOT_EXPORTED")
        if (record.optString("tree") != scope.tree.toString() ||
            record.optString("workspaceId") != scope.root.id) {
            throw DocumentsFailure("MIGRATION_REQUIRED")
        }
        val file = children(scope.tree, scope.notes.id)
            .singleOrNull { it.id == record.optString("documentId") }
            ?: throw DocumentsFailure("FILE_MISSING")
        val content = read(scope.tree, file.id)
        val hash = sha(content)
        val text = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(content)).toString()
        } catch (_: Exception) {
            throw DocumentsFailure("INVALID_UTF8")
        }
        return mapOf("name" to file.name, "text" to text, "sha256" to hash,
            "expectedSha256" to record.optString("hash"),
            "externallyChanged" to (hash != record.optString("hash")),
            "format" to record.optString("format"),
            "revision" to record.optLong("revision"))
    }


    // --- Batch B shared SAF port (versioned observations, NOT authority cutover) ---

    // D1b first slice. These methods share S00's grant, exact-folder, read and create-only IO.
    // A candidate copy is not an observed-head update or business-authority activation.
    private data class GroupScan(val payload: WorkspaceGroupCandidate.Payload?,
        val attempt: String?, val incomplete: List<Map<String, Any?>>)

    private fun <T> groupOperation(block: () -> T): T = try { block() }
        catch (error: DocumentsFailure) { throw error }
        catch (_: SecurityException) { throw DocumentsFailure("PERMISSION_REVOKED") }
        catch (error: IllegalArgumentException) {
            val code = error.message?.takeIf { Regex("[A-Z][A-Z0-9_]{1,80}").matches(it) }
                ?: "GROUP_INVALID_INPUT"
            throw DocumentsFailure(code)
        }

    private fun groupPrepared(payload: WorkspaceGroupCandidate.Payload) =
        WorkspaceGroupCandidate.receipt(payload, "candidate_prepared") + mapOf(
            "manifestJson" to WorkspaceGroupProtocol.encode(payload.manifest),
            "markdown" to payload.markdown, "legacyMetadata" to payload.metadata,
            "title" to payload.note.title, "bodyFormat" to payload.note.bodyFormat,
            "preparedFrom" to "provided_bundle", "graphProofKind" to "decoded_pair_only")

    fun groupPrepareNoteCandidate(markdown: ByteArray, legacyMetadata: ByteArray): Map<String, Any?> =
        groupOperation { groupPrepared(WorkspaceGroupCandidate.prepare(markdown, legacyMetadata)) }

    /** Explicit advanced action only; uses the existing bounded transactional read adapter. */
    fun groupPrepareFromNote(nativeId: String, database: ContentDatabase? = null): Map<String, Any?> =
        groupOperation {
            val id = ContentContract.uuid(nativeId)
            val snapshot = try {
                S01LegacyNoteRoomSnapshot(database ?: ContentDatabase.instance(context)).capture()
            } catch (error: S01LegacyNoteRoomSnapshot.Rejected) { throw DocumentsFailure(error.code) }
            val note = snapshot.notes.singleOrNull { it.id == id }
                ?: throw DocumentsFailure("GROUP_SOURCE_NOTE_MISSING")
            val bundle = S01LegacyNoteContinuityCodec.encode(note)
            groupPrepared(WorkspaceGroupCandidate.prepare(bundle.markdown.toByteArray(Charsets.UTF_8),
                bundle.supplement.toByteArray(Charsets.UTF_8))) + mapOf(
                "preparedFrom" to "room_transaction_snapshot", "sourceSnapshotCount" to snapshot.notes.size,
                "sourceSnapshotCapturedAt" to snapshot.capturedAt,
                "sourceSnapshotSchema" to snapshot.schemaVersion)
        }

    private fun groupFolder(tree: Uri, root: Node, parts: List<String>, create: Boolean): Node? {
        var current = root
        for (part in parts) {
            val old = child(tree, current.id, part)
            if (old == null && !create) return null
            current = old ?: folder(tree, current, part, true)
            if (current.name != part || current.mime != DocumentsContract.Document.MIME_TYPE_DIR)
                throw DocumentsFailure("GROUP_FOLDER_CONFLICT")
        }
        return current
    }

    private fun groupParts(nativeId: String, commit: String): List<String> {
        val id = ContentContract.uuid(nativeId)
        require(id == nativeId) { "GROUP_INVALID_ENTITY" }
        WorkspaceGroupProtocol.requireSha(commit)
        val hash = ContentContract.sha256("b05:" + id)
        return listOf(".omniflow", "Groups", "b05", hash.take(2), hash, commit)
    }

    /**
     * Only verified complete member pairs count as ancestors. An unrelated incomplete
     * candidate or an unexpected Provider entry blocks updates; no "latest by mtime".
     */
    private fun groupHistory(tree: Uri, root: Node, nativeId: String,
            requestedCommit: String): List<WorkspaceGroupProtocol.Manifest> {
        val entityFolder = groupFolder(tree, root, groupParts(nativeId, requestedCommit).dropLast(1),
            false) ?: return emptyList()
        val entries = children(tree, entityFolder.id)
        if (entries.size > WorkspaceGroupHistory.MAX_COMMITS)
            throw DocumentsFailure("GROUP_HISTORY_LIMIT")
        if (entries.map { it.name.lowercase(Locale.ROOT) }.toSet().size != entries.size)
            throw DocumentsFailure("GROUP_HISTORY_ENTRY_CONFLICT")
        val observed = mutableListOf<WorkspaceGroupProtocol.Manifest>()
        for (entry in entries.sortedBy { it.name }) {
            if (!Regex("[0-9a-f]{64}").matches(entry.name) ||
                    entry.mime != DocumentsContract.Document.MIME_TYPE_DIR)
                throw DocumentsFailure("GROUP_HISTORY_ENTRY_CONFLICT")
            val scan = groupScan(tree, entry, nativeId, entry.name)
            if (scan.payload == null && entry.name != requestedCommit)
                throw DocumentsFailure("GROUP_HISTORY_INCOMPLETE")
            scan.payload?.let { observed += it.manifest }
        }
        return observed
    }

    /** Room remains the owner. No Room transaction is held while SAF I/O executes. */
    private fun groupRoomSourceMatches(payload: WorkspaceGroupCandidate.Payload,
            database: ContentDatabase?): Boolean {
        val db = database ?: run {
            if (!context.getDatabasePath(ContentDatabase.NAME).isFile) return false
            ContentDatabase.instance(context)
        }
        val snapshot = try {
            S01LegacyNoteRoomSnapshot(db).capture()
        } catch (error: S01LegacyNoteRoomSnapshot.Rejected) {
            throw DocumentsFailure(error.code)
        }
        val actual = snapshot.notes.singleOrNull { it.id == payload.note.id } ?: return false
        return actual.deletedAt == null && actual.incoming.isEmpty() && actual.outgoing.isEmpty() &&
            actual.sources.none { it.owner == "b10_excerpt" } &&
            actual.revision == payload.manifest.source.rowRevision &&
            S01LegacyNoteAudit.sourceFingerprint(actual) == payload.manifest.source.fingerprintSha256
    }

    /**
     * Prepare a child only from the unique verified current candidate tip and a fresh
     * bounded Room snapshot. The resulting pair remains an unactivated copy.
     */
    @Synchronized fun groupPrepareNoteUpdateFromNote(nativeId: String,
            parentCommitSha256: String, database: ContentDatabase? = null): Map<String, Any?> =
        synchronized(workspaceLedgerLock) {
            groupOperation {
                val id = ContentContract.uuid(nativeId)
                val (tree, root) = workspaceRoot(false)
                val history = groupHistory(tree, root, id, parentCommitSha256)
                val tip = WorkspaceGroupHistory.tip(
                    WorkspaceGroupProtocol.Entity("b05", id, WorkspaceGroupProtocol.Owner.NOTE), history)
                if (tip == null || WorkspaceGroupProtocol.commitSha256(tip) != parentCommitSha256)
                    throw DocumentsFailure("GROUP_PARENT_NOT_LATEST")
                val directory = groupFolder(tree, root, groupParts(id, parentCommitSha256), false)
                    ?: throw DocumentsFailure("GROUP_PARENT_MISSING")
                val parent = groupScan(tree, directory, id, parentCommitSha256).payload
                    ?: throw DocumentsFailure("GROUP_PARENT_MISSING")
                val source = groupPrepareFromNote(id, database)
                val next = WorkspaceGroupCandidate.prepareUpdate(parent,
                    source["markdown"] as ByteArray, source["legacyMetadata"] as ByteArray)
                groupPrepared(next) + mapOf(
                    "preparedFrom" to "room_transaction_snapshot",
                    "parentCommitSha256" to parentCommitSha256,
                    "sourceSnapshotCount" to source["sourceSnapshotCount"],
                    "sourceSnapshotCapturedAt" to source["sourceSnapshotCapturedAt"],
                    "sourceSnapshotSchema" to source["sourceSnapshotSchema"])
            }
        }

    private fun groupScan(tree: Uri, directory: Node, nativeId: String, commit: String): GroupScan {
        val entries = children(tree, directory.id)
        if (entries.size > 8) throw DocumentsFailure("GROUP_ATTEMPT_LIMIT")
        if (entries.map { it.name.lowercase(Locale.ROOT) }.toSet().size != entries.size)
            throw DocumentsFailure("GROUP_ATTEMPT_CONFLICT")
        if (entries.any { !Regex("a-[0-9a-f-]{36}").matches(it.name) ||
                it.mime != DocumentsContract.Document.MIME_TYPE_DIR })
            throw DocumentsFailure("GROUP_ATTEMPT_CONFLICT")
        val incomplete = mutableListOf<Map<String, Any?>>()
        var selected: WorkspaceGroupCandidate.Payload? = null
        var selectedAttempt: String? = null
        for (attempt in entries.sortedBy { it.name }) {
            val files = children(tree, attempt.id)
            if (files.map { it.name }.toSet().size != files.size || files.any {
                    it.name !in setOf("note.md", "legacy-metadata.json", "manifest.json") ||
                        it.mime == DocumentsContract.Document.MIME_TYPE_DIR })
                throw DocumentsFailure("GROUP_ATTEMPT_CONFLICT")
            val manifest = files.singleOrNull { it.name == "manifest.json" }
            val markdown = files.singleOrNull { it.name == "note.md" }
            val metadata = files.singleOrNull { it.name == "legacy-metadata.json" }
            if (manifest == null || markdown == null || metadata == null) {
                incomplete += mapOf("attempt" to attempt.name, "errorCode" to "GROUP_MEMBER_MISSING")
                continue
            }
            val payload = try {
                WorkspaceGroupCandidate.validate(WorkspaceGroupCandidate.utf8(
                    read(tree, manifest.id, WorkspaceGroupProtocol.MAX_MANIFEST_BYTES)),
                    read(tree, markdown.id, maxPortableBytes), read(tree, metadata.id, 512 * 1024))
            } catch (error: IllegalArgumentException) {
                incomplete += mapOf("attempt" to attempt.name, "errorCode" to (error.message ?: "GROUP_INVALID_MEMBER"))
                continue
            }
            if (payload.note.id != nativeId || payload.commitSha256 != commit)
                throw DocumentsFailure("GROUP_CANDIDATE_CONFLICT")
            selected = selected ?: payload
            selectedAttempt = selectedAttempt ?: attempt.name
        }
        return GroupScan(selected, selectedAttempt, incomplete.toList())
    }

    private fun groupWriteNew(tree: Uri, parent: Node, name: String, content: ByteArray,
        mime: String = "text/plain", forbiddenIds: Set<String> = emptySet()) {
        if (child(tree, parent.id, name) != null) throw DocumentsFailure("GROUP_FILE_EXISTS_NO_OVERWRITE")
        val file = createFile(tree, parent, name, mime)
        if (file.id in forbiddenIds)
            throw DocumentsFailure("UNSAFE_CREATE_COLLISION")
        if (read(tree, file.id, content.size + 1).isNotEmpty())
            throw DocumentsFailure("UNSAFE_CREATE_COLLISION")
        try {
            resolver.openOutputStream(documentUri(tree, file.id), "wt")?.use {
                it.write(content); it.flush()
            } ?: throw DocumentsFailure("PROVIDER_UNAVAILABLE")
        } catch (error: DocumentsFailure) { throw error }
        catch (_: SecurityException) { throw DocumentsFailure("PERMISSION_REVOKED") }
        catch (_: Exception) { throw DocumentsFailure("GROUP_WRITE_UNCERTAIN") }
        val after = child(tree, parent.id, name) ?: throw DocumentsFailure("GROUP_MEMBER_MISSING")
        if (after.id != file.id || !read(tree, file.id, content.size + 1).contentEquals(content))
            throw DocumentsFailure("GROUP_READBACK_CHANGED")
    }

    private fun groupPublishInto(tree: Uri, directory: Node, payload: WorkspaceGroupCandidate.Payload): Pair<GroupScan, Boolean> {
        val prior = groupScan(tree, directory, payload.note.id, payload.commitSha256)
        if (prior.payload != null) return prior to true
        if (children(tree, directory.id).size >= 8) throw DocumentsFailure("GROUP_ATTEMPT_LIMIT")
        // A retry never truncates a partial file. It retains that attempt and uses a fresh empty directory.
        val attempt = folder(tree, directory, "a-" + UUID.randomUUID().toString(), true)
        if (children(tree, attempt.id).isNotEmpty()) throw DocumentsFailure("GROUP_ATTEMPT_NOT_EMPTY")
        groupWriteNew(tree, attempt, "note.md", payload.markdown)
        groupWriteNew(tree, attempt, "legacy-metadata.json", payload.metadata)
        val markdown = child(tree, attempt.id, "note.md") ?: throw DocumentsFailure("GROUP_MEMBER_MISSING")
        val metadata = child(tree, attempt.id, "legacy-metadata.json") ?: throw DocumentsFailure("GROUP_MEMBER_MISSING")
        WorkspaceGroupCandidate.validate(WorkspaceGroupProtocol.encode(payload.manifest),
            read(tree, markdown.id, maxPortableBytes), read(tree, metadata.id, 512 * 1024))
        // This last file creates logical candidate visibility, not a portable physical transaction/CAS.
        groupWriteNew(tree, attempt, "manifest.json", WorkspaceGroupProtocol.encode(payload.manifest).toByteArray(Charsets.UTF_8), "application/json")
        val verified = groupScan(tree, directory, payload.note.id, payload.commitSha256)
        if (verified.payload == null) throw DocumentsFailure("GROUP_CANDIDATE_INCOMPLETE")
        return verified to false
    }

    private fun groupObservation(scan: GroupScan, state: String, unchanged: Boolean): Map<String, Any?> {
        val payload = scan.payload ?: throw DocumentsFailure("GROUP_CANDIDATE_INCOMPLETE")
        return WorkspaceGroupCandidate.receipt(payload, state) + mapOf(
            "manifestJson" to WorkspaceGroupProtocol.encode(payload.manifest),
            "markdown" to payload.markdown, "legacyMetadata" to payload.metadata,
            "attempt" to scan.attempt, "incompleteAttempts" to scan.incomplete,
            "incompleteAttemptCount" to scan.incomplete.size, "unchanged" to unchanged,
            "pendingRecovery" to false, "d2RestoreProof" to false)
    }

    @Synchronized fun groupWriteNoteCandidate(manifestJson: String, markdown: ByteArray,
        legacyMetadata: ByteArray, confirmed: Boolean,
        database: ContentDatabase? = null): Map<String, Any?> = synchronized(workspaceLedgerLock) {
        groupOperation {
            if (!confirmed) throw DocumentsFailure("CONFIRMATION_REQUIRED")
            val payload = WorkspaceGroupCandidate.validate(manifestJson, markdown, legacyMetadata)
            val (tree, root) = workspaceRoot(true)
            val history = groupHistory(tree, root, payload.note.id, payload.commitSha256)
            val disposition = WorkspaceGroupHistory.inspectWrite(payload.manifest, history)
            val previousAttempt = groupFolder(tree, root, groupParts(payload.note.id, payload.commitSha256),
                false)?.let { groupScan(tree, it, payload.note.id, payload.commitSha256) }
            val resumingPartial = previousAttempt?.payload == null &&
                previousAttempt?.incomplete?.isNotEmpty() == true
            val needsSourceCheck = payload.manifest.generation > 1L &&
                disposition == WorkspaceGroupHistory.Decision.NEW_CANDIDATE && !resumingPartial
            val sourceMatchedBefore = if (needsSourceCheck) groupRoomSourceMatches(payload, database) else false
            if (needsSourceCheck && !sourceMatchedBefore) throw DocumentsFailure("GROUP_SOURCE_CHANGED")
            val key = "group_pending:copy:" + payload.commitSha256
            val intent = tree.toString() + "|" + root.id + "|" + payload.commitSha256
            val old = prefs.getString(key, null)
            if (old != null && old != intent) throw DocumentsFailure("GROUP_PENDING_CONFLICT")
            if (!prefs.edit().putString(key, intent).commit()) throw DocumentsFailure("STATE_NOT_SAVED")
            val directory = groupFolder(tree, root, groupParts(payload.note.id, payload.commitSha256), true)!!
            val (scan, unchanged) = groupPublishInto(tree, directory, payload)
            // Verify the complete path again after last-manifest publication. Provider CAS
            // is still NOT implied; a cross-process editor may race with either observation.
            val postDisposition = WorkspaceGroupHistory.inspectWrite(payload.manifest,
                groupHistory(tree, root, payload.note.id, payload.commitSha256))
            if (postDisposition != WorkspaceGroupHistory.Decision.IDENTICAL_RETRY)
                throw DocumentsFailure("GROUP_HISTORY_UNVERIFIED")
            val sourceMatchedAfter = if (payload.manifest.generation > 1L)
                groupRoomSourceMatches(payload, database) else false
            if (!prefs.edit().remove(key).putBoolean("group_seen:" + payload.commitSha256, true).commit())
                throw DocumentsFailure("STATE_NOT_SAVED")
            groupObservation(scan, "candidate_published", unchanged) + mapOf(
                "sourceObservedSameBeforeWrite" to sourceMatchedBefore,
                "sourceObservedSameAfterWrite" to sourceMatchedAfter,
                "sourceObservationStable" to (sourceMatchedBefore && sourceMatchedAfter))
        }
    }

    @Synchronized fun groupReadNoteCandidate(nativeId: String, commitSha256: String): Map<String, Any?> = synchronized(workspaceLedgerLock) {
        groupOperation {
            val parts = groupParts(nativeId, commitSha256)
            val (tree, root) = workspaceRoot(false)
            val directory = groupFolder(tree, root, parts, false) ?: throw DocumentsFailure("GROUP_CANDIDATE_MISSING")
            groupObservation(groupScan(tree, directory, nativeId, commitSha256), "candidate_read", true)
        }
    }

    @Synchronized fun groupInspectNoteCandidate(nativeId: String, commitSha256: String): Map<String, Any?> = synchronized(workspaceLedgerLock) {
        groupOperation {
            val parts = groupParts(nativeId, commitSha256)
            val (tree, root) = workspaceRoot(false)
            val directory = groupFolder(tree, root, parts, false)
            val scan = directory?.let { groupScan(tree, it, nativeId, commitSha256) }
            mapOf("protocolFormat" to WorkspaceGroupCandidate.EXECUTOR_FORMAT,
                "state" to if (scan?.payload != null) "candidate_available" else "candidate_incomplete_or_missing",
                "nativeId" to nativeId, "candidateCommitSha256" to commitSha256,
                "incompleteAttempts" to (scan?.incomplete ?: emptyList<Map<String, Any?>>()),
                "authorityActivated" to false, "sourceFreshnessChecked" to false,
                "providerCasGuaranteed" to false, "stableFilesChanged" to 0)
        }
    }

    @Synchronized fun groupExportNoteBackup(nativeId: String, commitSha256: String,
        confirmed: Boolean): Map<String, Any?> = synchronized(workspaceLedgerLock) {
        groupOperation {
            if (!confirmed) throw DocumentsFailure("CONFIRMATION_REQUIRED")
            val parts = groupParts(nativeId, commitSha256)
            val (tree, root) = workspaceRoot(true)
            val directory = groupFolder(tree, root, parts, false) ?: throw DocumentsFailure("GROUP_CANDIDATE_MISSING")
            val scan = groupScan(tree, directory, nativeId, commitSha256)
            val payload = scan.payload ?: throw DocumentsFailure("GROUP_CANDIDATE_INCOMPLETE")
            val archive = WorkspaceGroupArchive.encode(payload)
            val digest = sha(archive)
            val key = "group_pending:backup:" + digest
            val intent = tree.toString() + "|" + root.id + "|" + digest
            val pending = prefs.getString(key, null)
            if (pending != null && pending != intent) throw DocumentsFailure("GROUP_PENDING_CONFLICT")
            if (!prefs.edit().putString(key, intent).commit())
                throw DocumentsFailure("STATE_NOT_SAVED")
            val backups = groupFolder(tree, root, listOf("Backups"), true)!!
            val prefix = "group-" + digest
            val copies = children(tree, backups.id).filter { it.name.startsWith(prefix) }
            if (copies.size > 8 || copies.any {
                    !Regex("group-" + digest + "(?:-[0-9a-f]{8})?\\.zip").matches(it.name) ||
                        it.mime == DocumentsContract.Document.MIME_TYPE_DIR })
                throw DocumentsFailure("GROUP_BACKUP_CONFLICT")
            val old = copies.firstOrNull { read(tree, it.id, WorkspaceGroupArchive.MAX_ARCHIVE_BYTES).contentEquals(archive) }
            if (old == null && copies.size >= 8) throw DocumentsFailure("GROUP_BACKUP_ATTEMPT_LIMIT")
            val name = old?.name ?: if (copies.isEmpty()) prefix + ".zip"
                else prefix + "-" + UUID.randomUUID().toString().take(8) + ".zip"
            if (old == null) groupWriteNew(tree, backups, name, archive, "application/zip")
            val file = child(tree, backups.id, name) ?: throw DocumentsFailure("GROUP_BACKUP_MISSING")
            val reread = read(tree, file.id, WorkspaceGroupArchive.MAX_ARCHIVE_BYTES)
            if (!reread.contentEquals(archive)) throw DocumentsFailure("GROUP_BACKUP_CHANGED")
            WorkspaceGroupArchive.decode(reread)
            if (!prefs.edit().remove(key).putBoolean("group_seen:" + digest, true).commit())
                throw DocumentsFailure("STATE_NOT_SAVED")
            groupObservation(scan, "backup_exported", old != null) + mapOf(
                "archiveFormat" to WorkspaceGroupArchive.FORMAT, "archive" to reread,
                "archiveSha256" to digest, "archiveByteLength" to reread.size,
                "backupName" to name, "backupReadbackVerified" to true,
                "retainedOtherBackupCopyCount" to copies.count { it.name != old?.name })
        }
    }

    private fun groupRestoreSession(archiveSha256: String, provided: String?): String {
        WorkspaceGroupProtocol.requireSha(archiveSha256)
        val expected = "r-" + archiveSha256
        if (provided != null && provided != expected) throw DocumentsFailure("GROUP_RESTORE_SESSION_MISMATCH")
        return expected
    }

    @Synchronized fun groupRestoreNoteBackup(archive: ByteArray, expectedArchiveSha256: String,
        restoreSessionId: String?, confirmed: Boolean): Map<String, Any?> = synchronized(workspaceLedgerLock) {
        groupOperation {
            if (!confirmed) throw DocumentsFailure("CONFIRMATION_REQUIRED")
            val session = groupRestoreSession(expectedArchiveSha256, restoreSessionId)
            require(archive.size in 1..WorkspaceGroupArchive.MAX_ARCHIVE_BYTES) { "GROUP_ARCHIVE_SIZE_LIMIT" }
            if (sha(archive) != expectedArchiveSha256) throw DocumentsFailure("GROUP_ARCHIVE_HASH_MISMATCH")
            val payload = WorkspaceGroupArchive.decode(archive) // Complete preflight BEFORE any destination IO.
            val (tree, root) = workspaceRoot(true)
            val parts = listOf(".omniflow", "Restores", session)
            val old = groupFolder(tree, root, parts, false)
            val scopeKey = "group_restore_scope:" + session
            val pendingKey = "group_pending:restore:" + session
            val intent = tree.toString() + "|" + root.id + "|" + payload.commitSha256 + "|" + expectedArchiveSha256
            val registered = prefs.getString(scopeKey, null)
            if (registered != null && registered != intent) throw DocumentsFailure("GROUP_PENDING_CONFLICT")
            val empty = old == null || children(tree, old.id).isEmpty()
            if (!empty && registered == null) {
                // After prefs loss, allow only an independently verifiable identical completed copy.
                val scan = groupScan(tree, old!!, payload.note.id, payload.commitSha256)
                if (scan.payload == null) throw DocumentsFailure("GROUP_RESTORE_SCOPE_NOT_EMPTY")
                return@groupOperation groupObservation(scan, "candidate_restored", true) + mapOf(
                    "restoreSessionId" to session, "archiveSha256" to expectedArchiveSha256,
                    "isolated_empty_restore_scope" to true, "emptyScopeVerifiedBeforeWrite" to false)
            }
            if (!prefs.edit().putString(scopeKey, intent).putString(pendingKey, intent).commit())
                throw DocumentsFailure("STATE_NOT_SAVED")
            val destination = old ?: groupFolder(tree, root, parts, true)!!
            val (scan, unchanged) = groupPublishInto(tree, destination, payload)
            if (sha(WorkspaceGroupArchive.encode(scan.payload!!)) != expectedArchiveSha256)
                throw DocumentsFailure("GROUP_RESTORE_ARCHIVE_MISMATCH")
            if (!prefs.edit().remove(pendingKey).putBoolean("group_seen:" + session, true).commit())
                throw DocumentsFailure("STATE_NOT_SAVED")
            groupObservation(scan, "candidate_restored", unchanged) + mapOf(
                "restoreSessionId" to session, "archiveSha256" to expectedArchiveSha256,
                "isolated_empty_restore_scope" to true, "emptyScopeVerifiedBeforeWrite" to true)
        }
    }

    @Synchronized fun groupReadRestoredNoteCandidate(restoreSessionId: String, nativeId: String,
        commitSha256: String): Map<String, Any?> = synchronized(workspaceLedgerLock) {
        groupOperation {
            require(Regex("r-[0-9a-f]{64}").matches(restoreSessionId)) { "GROUP_INVALID_RESTORE_SESSION" }
            groupParts(nativeId, commitSha256) // Validate opaque identity before locating the scope.
            val (tree, root) = workspaceRoot(false)
            val directory = groupFolder(tree, root, listOf(".omniflow", "Restores", restoreSessionId), false)
                ?: throw DocumentsFailure("GROUP_RESTORE_MISSING")
            val scan = groupScan(tree, directory, nativeId, commitSha256)
            val payload = scan.payload ?: throw DocumentsFailure("GROUP_CANDIDATE_INCOMPLETE")
            val digest = sha(WorkspaceGroupArchive.encode(payload))
            if ("r-" + digest != restoreSessionId)
                throw DocumentsFailure("GROUP_RESTORE_ARCHIVE_MISMATCH")
            val expectedIntent = tree.toString() + "|" + root.id + "|" + commitSha256 + "|" + digest
            groupObservation(scan, "restored_candidate_read", true) + mapOf(
                "restoreSessionId" to restoreSessionId, "archiveSha256" to digest,
                "isolated_empty_restore_scope" to true,
                "emptyScopeVerifiedBeforeWrite" to (prefs.getString("group_restore_scope:" + restoreSessionId, null) == expectedIntent))
        }
    }

    private fun workspaceRoot(write: Boolean): Pair<Uri, Node> {
        val raw = prefs.getString("treeUri", null) ?: throw DocumentsFailure("UNCONFIGURED")
        val id = prefs.getString("workspaceId", null)
            ?: throw DocumentsFailure("WORKSPACE_MISSING")
        val tree = try { Uri.parse(raw) }
            catch (_: Exception) { throw DocumentsFailure("INVALID_TREE") }
        val grant = resolver.persistedUriPermissions.firstOrNull {
            it.uri == tree && it.isReadPermission
        } ?: throw DocumentsFailure("PERMISSION_REVOKED")
        if (write && !grant.isWritePermission) throw DocumentsFailure("READ_ONLY")
        val root = node(tree, id) ?: throw DocumentsFailure("WORKSPACE_MISSING")
        if (root.mime != DocumentsContract.Document.MIME_TYPE_DIR)
            throw DocumentsFailure("WORKSPACE_MISSING")
        if (root.name != "OmniFlow") throw DocumentsFailure("WORKSPACE_RENAMED")
        return tree to root
    }

    @Synchronized override fun workspaceGrantStatus(): Map<String, Any?> {
        val (tree, root) = workspaceRoot(false)
        val grant = resolver.persistedUriPermissions.first {
            it.uri == tree && it.isReadPermission
        }
        val names = children(tree, root.id).filter {
            it.mime == DocumentsContract.Document.MIME_TYPE_DIR
        }.map { it.name }.toSet()
        val canCreate = root.flags and
            DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE != 0
        return mapOf(
            "state" to if (!grant.isWritePermission) "read_only"
                else if (canCreate) "available" else "unsupported",
            "authority" to "none", "workspaceId" to root.id,
            "directoryCanCreate" to canCreate,
            "logicalRoots" to WorkspaceFileLedger.logicalRoots.map { name ->
                mapOf("name" to name, "exists" to (name in names))
            },
            "internalLedgerExists" to (".omniflow" in names),
            "lazyCreation" to true, "providerCasGuaranteed" to false
        )
    }

    /**
     * Lazy, bucketed per-entity history: .omniflow/Records/<module>/<2 hex>/<64 hex>.
     * No full vault scan. When the Provider cannot create exact named folders,
     * fail closed; a hidden-looking directory is NOT a protected private folder.
     */
    private fun workspaceLedgerFolder(
        tree: Uri, root: Node, target: WorkspaceFileLedger.Target, create: Boolean
    ): Node? {
        val hash = target.idHash
        val parts = listOf(".omniflow", "Records", target.module, hash.take(2), hash)
        var current = root
        for (part in parts) {
            val old = child(tree, current.id, part)
            if (old == null && !create) return null
            current = if (old == null) folder(tree, current, part, true) else {
                if (old.mime != DocumentsContract.Document.MIME_TYPE_DIR)
                    throw DocumentsFailure("LEDGER_FOLDER_CONFLICT")
                old
            }
            if (current.name != part) throw DocumentsFailure("UNEXPECTED_FOLDER_NAME")
        }
        return current
    }

    /** Null means the user-visible parent folder does not exist. */
    private fun workspaceStableParent(
        tree: Uri, root: Node, target: WorkspaceFileLedger.Target, create: Boolean
    ): Node? {
        var current = root
        for (part in target.logicalPath.split("/").dropLast(1)) {
            val old = child(tree, current.id, part)
            if (old == null && !create) return null
            current = if (old == null) folder(tree, current, part, true) else {
                if (old.mime != DocumentsContract.Document.MIME_TYPE_DIR)
                    throw DocumentsFailure("STABLE_DIRECTORY_CONFLICT")
                old
            }
            if (current.name != part) throw DocumentsFailure("UNEXPECTED_FOLDER_NAME")
        }
        return current
    }

    private fun workspaceHead(
        tree: Uri, directory: Node?, target: WorkspaceFileLedger.Target,
        sourceRevisionFloor: Long = 0L
    ): WorkspaceFileLedger.Head? {
        if (directory == null) return null
        val all = children(tree, directory.id)
        val markers = all.filter { WorkspaceFileLedger.isPossibleMarker(it.name) }
        if (markers.size > WorkspaceFileLedger.MAX_VERSIONS)
            throw DocumentsFailure("HISTORY_LIMIT")
        val records = markers.map { file ->
            val raw = read(tree, file.id, 4096)
            val text = try {
                Charsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(raw)).toString()
            } catch (_: Exception) { throw DocumentsFailure("HEAD_CHAIN_CONFLICT") }
            WorkspaceFileLedger.FileRecord(file.name, text)
        }
        return try { WorkspaceFileLedger.resolve(target, records, sourceRevisionFloor) }
            catch (_: IllegalArgumentException) { throw DocumentsFailure("HEAD_CHAIN_CONFLICT") }
    }


    private data class WorkspaceEpoch(
        val number: Int, val directory: Node,
        val head: WorkspaceFileLedger.Head?,
        val anchor: WorkspaceFileEpochs.Anchor?
    )

    /**
     * Rebuild every epoch from user-authorized SAF files, including epoch 1's
     * pre-existing V1 layout. No local preference is a head pointer.
     * Invalid, missing, duplicate or partial cross-epoch anchors fail closed.
     */
    private fun workspaceEpochChain(
        tree: Uri, ledger: Node, target: WorkspaceFileLedger.Target,
        allowTrailingEmptyPending: Boolean = false
    ): List<WorkspaceEpoch> {
        val primaryHead = workspaceHead(tree, ledger, target)
        val result = arrayListOf(WorkspaceEpoch(1, ledger, primaryHead, null))
        val container = child(tree, ledger.id, "epochs") ?: return result
        if (container.mime != DocumentsContract.Document.MIME_TYPE_DIR ||
            container.name != "epochs") throw DocumentsFailure("ARCHIVE_DIRECTORY_CONFLICT")
        val nodes = children(tree, container.id)
        if (nodes.size >= WorkspaceFileEpochs.MAX_EPOCHS)
            throw DocumentsFailure("ARCHIVE_LIMIT")
        if (nodes.any {
                it.mime != DocumentsContract.Document.MIME_TYPE_DIR ||
                    WorkspaceFileEpochs.parseEpochDir(it.name) == null
            }) throw DocumentsFailure("ARCHIVE_DIRECTORY_CONFLICT")
        val indexed = nodes.sortedBy { WorkspaceFileEpochs.parseEpochDir(it.name) }
        for ((index, node) in indexed.withIndex()) {
            val number = index + 2
            if (WorkspaceFileEpochs.parseEpochDir(node.name) != number)
                throw DocumentsFailure("ARCHIVE_GAP_OR_FORK")
            val records = children(tree, node.id).filter {
                WorkspaceFileEpochs.isPossibleAnchor(it.name)
            }.map { file ->
                val raw = read(tree, file.id, 4096)
                val value = try {
                    Charsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(raw)).toString()
                } catch (_: Exception) { throw DocumentsFailure("ARCHIVE_ANCHOR_CONFLICT") }
                WorkspaceFileEpochs.AnchorFile(file.name, value)
            }
            if (records.isEmpty() && allowTrailingEmptyPending &&
                index == indexed.lastIndex) {
                val contents = children(tree, node.id)
                if (contents.isNotEmpty()) {
                    throw DocumentsFailure("ARCHIVE_ANCHOR_PENDING")
                }
                break
            }
            val previous = result.last().head
            val validated = try {
                WorkspaceFileEpochs.verify(target, number, previous, records)
            } catch (_: IllegalArgumentException) {
                throw DocumentsFailure(if (records.isEmpty()) "ARCHIVE_ANCHOR_PENDING"
                    else "ARCHIVE_ANCHOR_CONFLICT")
            }
            // The FIRST head of the new epoch must advance the archived source,
            // not just its final head. A later high revision cannot repair a
            // rollback hidden in an otherwise internally monotonic segment.
            val head = workspaceHead(tree, node, target, validated.previousSourceRevision)
            if (head != null && head.entry.sourceRevision <=
                validated.previousSourceRevision) {
                throw DocumentsFailure("ARCHIVE_SOURCE_ROLLBACK")
            }
            result.add(WorkspaceEpoch(number, node, head, validated))
        }
        return result
    }

    private fun workspaceLatestHead(chain: List<WorkspaceEpoch>): WorkspaceEpoch? =
        chain.lastOrNull { it.head != null }

    private fun workspaceEpochForStage(
        chain: List<WorkspaceEpoch>, target: WorkspaceFileLedger.Target,
        contentSha256: String
    ): WorkspaceEpoch {
        val current = chain.last()
        val last = workspaceLatestHead(chain)
        val lastHead = last?.head
        if (last != null && lastHead != null &&
            lastHead.entry.sourceRevision == target.sourceRevision) {
            val head = lastHead
            if (head.entry.sourceHash != target.sourceHash ||
                head.entry.formatVersion != target.formatVersion ||
                head.entry.contentSha256 != contentSha256)
                throw DocumentsFailure("HEAD_REVISION_CONFLICT")
            return last
        }
        if (lastHead != null &&
            target.sourceRevision <= lastHead.entry.sourceRevision)
            throw DocumentsFailure("STALE_HEAD")
        if (current.head?.entry?.generation == WorkspaceFileLedger.MAX_VERSIONS.toLong())
            throw DocumentsFailure("ARCHIVE_REQUIRED")
        return current
    }

    private fun workspaceEpochSummaries(
        tree: Uri, chain: List<WorkspaceEpoch>
    ): List<WorkspaceFileEpochs.Summary> = chain.mapIndexed { index, epoch ->
        val all = children(tree, epoch.directory.id)
        val records = all.filter { WorkspaceFileLedger.isPossibleMarker(it.name) }
        val referenced = records.map { file ->
            val raw = read(tree, file.id, 4096)
            val serialized = try {
                Charsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(raw)).toString()
            } catch (_: Exception) { throw DocumentsFailure("HEAD_CHAIN_CONFLICT") }
            try {
                WorkspaceFileLedger.decode(
                    WorkspaceFileLedger.FileRecord(file.name, serialized)
                ).entry.stageName
            } catch (_: IllegalArgumentException) {
                throw DocumentsFailure("HEAD_CHAIN_CONFLICT")
            }
        }.toSet()
        val staged = all.filter { WorkspaceFileLedger.isStageFile(it.name) }
        WorkspaceFileEpochs.Summary(
            epoch = epoch.number,
            committedVersions = records.size,
            headSha256 = epoch.head?.sha256,
            archived = index < chain.lastIndex,
            stagedFiles = staged.size,
            orphanFiles = staged.count {
                WorkspaceFileEpochs.parseStageName(it.name) == null ||
                    it.name !in referenced
            }
        )
    }

    /**
     * Explicit archive rollover, without moving or deleting historical
     * objects. A hash-linked anchor seals the previous full 256-commit epoch.
     * Repeating the same request is idempotent. Interruption leaves a pending
     * record and an incomplete new epoch, not a fabricated latest head.
     */
    @Synchronized override fun workspacePrepareNextEpoch(
        target: WorkspaceFileLedger.Target, expectedHeadSha256: String,
        confirmed: Boolean
    ): Map<String, Any?> = synchronized(workspaceLedgerLock) {
        if (!confirmed) throw DocumentsFailure("CONFIRMATION_REQUIRED")
        try { target.validate() }
        catch (_: IllegalArgumentException) { throw DocumentsFailure("INVALID_TARGET") }
        if (!Regex("[0-9a-f]{64}").matches(expectedHeadSha256))
            throw DocumentsFailure("INVALID_PARENT")
        val (tree, root) = workspaceRoot(true)
        val ledger = workspaceLedgerFolder(tree, root, target, false)
            ?: throw DocumentsFailure("STAGE_MISSING")
        // Interrupted directory creation may leave a node lacking its anchor.
        // Do not silently repair an unknown epoch; require the exact retained
        // local pending intent to resume its single immutable anchor.
        val dirGroup = child(tree, ledger.id, "epochs")
        val dirs = if (dirGroup == null) emptyList() else children(tree, dirGroup.id)
        val archiveKey = "workspace_archive_pending:${target.module}:${target.idHash}"
        val pending = prefs.getString(archiveKey, null)
        val partial = dirs.any { node ->
            val epoch = WorkspaceFileEpochs.parseEpochDir(node.name)
            epoch != null && children(tree, node.id).none {
                WorkspaceFileEpochs.isPossibleAnchor(it.name)
            }
        }
        if (partial && pending == null)
            throw DocumentsFailure("ARCHIVE_ANCHOR_PENDING")
        val chain = workspaceEpochChain(
            tree, ledger, target, allowTrailingEmptyPending = partial && pending != null
        )
        // Exact retry of a successfully prepared but still empty next epoch.
        // No new anchor/file is written; the sealed historical segment stays.
        if (!partial && chain.size > 1 && chain.last().head == null) {
            val prepared = chain.last()
            val prior = chain[chain.lastIndex - 1].head
            val archivedAnchor = prepared.anchor
                ?: throw DocumentsFailure("ARCHIVE_ANCHOR_CONFLICT")
            if (prior != null && prior.sha256 == expectedHeadSha256 &&
                prior.entry.sourceRevision == target.sourceRevision &&
                prior.entry.sourceHash == target.sourceHash &&
                archivedAnchor.previousHeadSha256 == prior.sha256) {
                if (pending != null && pending !=
                    WorkspaceFileEpochs.encode(archivedAnchor))
                    throw DocumentsFailure("ARCHIVE_PENDING_CONFLICT")
                if (!prefs.edit().putBoolean(workspaceSeenKey(target), true)
                        .remove(archiveKey).commit())
                    throw DocumentsFailure("STATE_NOT_SAVED")
                return@synchronized mapOf<String, Any?>(
                    "state" to "archive_prepared", "authorityState" to "staged",
                    "authorityActivated" to false, "epoch" to prepared.number,
                    "archivedHeadSha256" to prior.sha256,
                    "anchorSha256" to WorkspaceFileEpochs.anchorSha256(
                        archivedAnchor),
                    "archivedFilesRemoved" to 0, "unchanged" to true)
            }
        }
        val previous = chain.last().head ?: throw DocumentsFailure("ARCHIVE_NOT_READY")
        if (previous.sha256 != expectedHeadSha256 ||
            previous.entry.sourceRevision != target.sourceRevision ||
            previous.entry.sourceHash != target.sourceHash)
            throw DocumentsFailure("ARCHIVE_SOURCE_CHANGED")
        if (previous.entry.generation != WorkspaceFileLedger.MAX_VERSIONS.toLong())
            throw DocumentsFailure("ARCHIVE_NOT_READY")
        val nextEpoch = chain.last().number + 1
        if (nextEpoch > WorkspaceFileEpochs.MAX_EPOCHS)
            throw DocumentsFailure("ARCHIVE_LIMIT")
        val anchor = WorkspaceFileEpochs.fromPrevious(target, nextEpoch, previous)
        val anchorData = WorkspaceFileEpochs.encode(anchor)
        if (pending != null && pending != anchorData)
            throw DocumentsFailure("ARCHIVE_PENDING_CONFLICT")
        if (pending == null && !prefs.edit().putString(archiveKey, anchorData).commit())
            throw DocumentsFailure("STATE_NOT_SAVED")
        val epochs = dirGroup ?: folder(tree, ledger, "epochs", true)
        val next = folder(tree, epochs, WorkspaceFileEpochs.epochDir(nextEpoch), true)
        val known = children(tree, next.id).filter {
            WorkspaceFileEpochs.isPossibleAnchor(it.name)
        }
        if (known.size > 1 || known.any { it.name != WorkspaceFileEpochs.anchorName(anchor) })
            throw DocumentsFailure("ARCHIVE_ANCHOR_CONFLICT")
        val existing = known.singleOrNull()
        val file = existing ?: createFile(tree, next, WorkspaceFileEpochs.anchorName(anchor))
        if (existing == null) {
            if (read(tree, file.id, 4096).isNotEmpty())
                throw DocumentsFailure("UNSAFE_CREATE_COLLISION")
            try {
                resolver.openOutputStream(documentUri(tree, file.id), "wt")?.use {
                    it.write(anchorData.toByteArray(Charsets.UTF_8))
                    it.flush()
                } ?: throw DocumentsFailure("PROVIDER_UNAVAILABLE")
            } catch (e: DocumentsFailure) { throw e }
            catch (_: SecurityException) { throw DocumentsFailure("PERMISSION_REVOKED") }
            catch (_: Exception) { throw DocumentsFailure("WRITE_UNCERTAIN") }
        }
        if (!read(tree, file.id, 4096).contentEquals(anchorData.toByteArray(Charsets.UTF_8)))
            throw DocumentsFailure("ARCHIVE_ANCHOR_CONFLICT")
        val checked = workspaceEpochChain(tree, ledger, target)
        if (checked.last().number != nextEpoch ||
            checked.last().anchor != anchor)
            throw DocumentsFailure("ARCHIVE_ANCHOR_CONFLICT")
        if (!prefs.edit().putBoolean(workspaceSeenKey(target), true)
                .remove(archiveKey).commit())
            throw DocumentsFailure("STATE_NOT_SAVED")
        return@synchronized mapOf<String, Any?>(
            "state" to "archive_prepared", "authorityState" to "staged",
            "authorityActivated" to false, "epoch" to nextEpoch,
            "archivedHeadSha256" to previous.sha256,
            "anchorSha256" to WorkspaceFileEpochs.anchorSha256(anchor),
            "archivedFilesRemoved" to 0, "unchanged" to (existing != null)
        )
    }

    @Synchronized override fun workspaceListArchive(
        target: WorkspaceFileLedger.Target, cursor: String?, limit: Int
    ): Map<String, Any?> {
        try { target.validate() }
        catch (_: IllegalArgumentException) { throw DocumentsFailure("INVALID_TARGET") }
        val (tree, root) = workspaceRoot(false)
        val ledger = workspaceLedgerFolder(tree, root, target, false)
        val chain = if (ledger == null) emptyList() else workspaceEpochChain(
            tree, ledger, target
        )
        val summaries = workspaceEpochSummaries(tree, chain)
        val page = try { WorkspaceFileEpochs.page(summaries, cursor, limit) }
            catch (_: IllegalArgumentException) { throw DocumentsFailure("ARCHIVE_CURSOR_INVALID") }
        return mapOf<String, Any?>(
            "state" to if (chain.isEmpty()) "archive_empty" else "archive_inventory",
            "authorityState" to if (chain.isEmpty()) "legacy_authority" else "staged",
            "authorityActivated" to false,
            "items" to page.items.map {
                mapOf("epoch" to it.epoch,
                    "committedVersions" to it.committedVersions,
                    "headSha256" to it.headSha256,
                    "archived" to it.archived,
                    "stagedFiles" to it.stagedFiles,
                    "orphanFiles" to it.orphanFiles)
            },
            "nextCursor" to page.nextCursor,
            "snapshotDigest" to page.snapshotDigest,
            "totalSegments" to page.totalSegments,
            "totalCommittedVersions" to page.totalCommittedVersions,
            "noDelete" to true
        )
    }

    /**
     * Read a named committed historical generation (1..256 inside an epoch)
     * after validating the whole cross-epoch marker/anchor chain. This only
     * returns bytes; the stable file is never replaced, rolled back or edited.
     * Consumers must ask the user before applying old content externally.
     */
    @Synchronized override fun workspaceReadHistoricalVersion(
        target: WorkspaceFileLedger.Target, epoch: Int,
        localGeneration: Int
    ): Map<String, Any?> {
        try { target.validate() }
        catch (_: IllegalArgumentException) { throw DocumentsFailure("INVALID_TARGET") }
        if (epoch !in 1..WorkspaceFileEpochs.MAX_EPOCHS ||
            localGeneration !in 1..WorkspaceFileLedger.MAX_VERSIONS)
            throw DocumentsFailure("INVALID_GLOBAL_GENERATION")
        val (tree, root) = workspaceRoot(false)
        val ledger = workspaceLedgerFolder(tree, root, target, false)
            ?: throw DocumentsFailure("HISTORY_MISSING")
        val chain = workspaceEpochChain(tree, ledger, target)
        val location = chain.singleOrNull { it.number == epoch }
            ?: throw DocumentsFailure("HISTORY_MISSING")
        val head = location.head ?: throw DocumentsFailure("HISTORY_MISSING")
        if (localGeneration.toLong() > head.entry.generation)
            throw DocumentsFailure("HISTORY_MISSING")
        val candidates = children(tree, location.directory.id).filter {
            WorkspaceFileLedger.isPossibleMarker(it.name)
        }
        val decoded = candidates.map { file ->
            val raw = read(tree, file.id, 4096)
            val text = try {
                Charsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(raw)).toString()
            } catch (_: Exception) { throw DocumentsFailure("HEAD_CHAIN_CONFLICT") }
            try { WorkspaceFileLedger.decode(
                WorkspaceFileLedger.FileRecord(file.name, text))
            } catch (_: IllegalArgumentException) {
                throw DocumentsFailure("HEAD_CHAIN_CONFLICT")
            }
        }
        if (decoded.size != head.entry.generation.toInt() ||
            decoded.count { it.entry.generation == localGeneration.toLong() } != 1)
            throw DocumentsFailure("HEAD_CHAIN_CONFLICT")
        val selected = decoded.single { it.entry.generation == localGeneration.toLong() }
        val revision = selected.entry.sourceRevision
        val source = target.copy(
            sourceRevision = revision,
            sourceHash = selected.entry.sourceHash,
            formatVersion = selected.entry.formatVersion)
        val bytes = workspaceStageBytes(
            tree, location.directory, source, selected.entry.contentSha256)
        if (sha(bytes) != selected.entry.contentSha256)
            throw DocumentsFailure("HISTORY_CHANGED")
        return mapOf<String, Any?>(
            "state" to "historical_bytes_only",
            "authorityState" to "staged", "authorityActivated" to false,
            "epoch" to epoch, "localGeneration" to localGeneration,
            "globalGeneration" to WorkspaceFileEpochs.globalGeneration(
                epoch, localGeneration.toLong()),
            "headSha256" to selected.sha256,
            "contentSha256" to selected.entry.contentSha256,
            "sourceRevision" to revision,
            "sourceHash" to selected.entry.sourceHash,
            "fileFormatVersion" to selected.entry.formatVersion,
            "content" to bytes, "revertedStableFile" to false,
            "requiresUserReviewBeforeRestore" to true
        )
    }

    private fun workspaceRawEpochDirectory(
        tree: Uri, ledger: Node, epoch: Int
    ): Node {
        if (epoch == 1) return ledger
        val dirName = try { WorkspaceFileEpochs.epochDir(epoch) }
            catch (_: IllegalArgumentException) { throw DocumentsFailure("INVALID_EPOCH") }
        val parent = child(tree, ledger.id, "epochs")
            ?: throw DocumentsFailure("ARCHIVE_EPOCH_MISSING")
        if (parent.mime != DocumentsContract.Document.MIME_TYPE_DIR)
            throw DocumentsFailure("ARCHIVE_DIRECTORY_CONFLICT")
        val dir = child(tree, parent.id, dirName)
            ?: throw DocumentsFailure("ARCHIVE_EPOCH_MISSING")
        if (dir.mime != DocumentsContract.Document.MIME_TYPE_DIR ||
            dir.name != dirName) throw DocumentsFailure("ARCHIVE_DIRECTORY_CONFLICT")
        return dir
    }

    private fun workspaceRecoveryKey(target: WorkspaceFileLedger.Target) =
        "workspace_evidence_pending:${target.module}:${target.idHash}"

    private fun workspaceRestoreKey(target: WorkspaceFileLedger.Target) =
        "workspace_restore_pending:${target.module}:${target.idHash}"

    private fun workspaceStageBytes(
        tree: Uri, directory: Node, target: WorkspaceFileLedger.Target, hash: String
    ): ByteArray {
        val name = try { WorkspaceFileLedger.stageName(target, hash) }
            catch (_: IllegalArgumentException) { throw DocumentsFailure("INVALID_TARGET") }
        val candidates = children(tree, directory.id).filter {
            it.name.startsWith("data-r${target.sourceRevision}-")
        }
        if (candidates.size != 1 || candidates.single().name != name)
            throw DocumentsFailure(if (candidates.isEmpty()) "STAGE_MISSING"
                else "STAGE_REVISION_CONFLICT")
        val bytes = read(tree, candidates.single().id, WorkspaceFileLedger.MAX_BYTES)
        if (sha(bytes) != hash) throw DocumentsFailure("STAGE_CHANGED")
        return bytes
    }

    private fun workspacePendingKey(target: WorkspaceFileLedger.Target) =
        "workspace_pending:${target.module}:${target.idHash}"

    private fun workspacePublishKey(target: WorkspaceFileLedger.Target) =
        "workspace_publish_pending:${target.module}:${target.idHash}"

    private fun workspaceSeenKey(target: WorkspaceFileLedger.Target) =
        "workspace_seen:${target.module}:${target.idHash}"

    /** Single shared writer: stage new immutable bytes, never truncate older data. */
    @Synchronized override fun workspaceStageImmutable(
        target: WorkspaceFileLedger.Target, content: ByteArray
    ): Map<String, Any?> = synchronized(workspaceLedgerLock) {
        try { target.validate() }
        catch (_: IllegalArgumentException) { throw DocumentsFailure("INVALID_TARGET") }
        if (content.size > WorkspaceFileLedger.MAX_BYTES)
            throw DocumentsFailure("CONTENT_TOO_LARGE_OR_INVALID")
        val digest = sha(content)
        val name = WorkspaceFileLedger.stageName(target, digest)
        val (tree, root) = workspaceRoot(true)
        if (prefs.contains("workspace_archive_pending:${target.module}:${target.idHash}"))
            throw DocumentsFailure("ARCHIVE_PENDING_RECOVERY")
        val ledger = workspaceLedgerFolder(tree, root, target, true)
            ?: throw DocumentsFailure("LEDGER_UNAVAILABLE")
        val chain = workspaceEpochChain(tree, ledger, target)
        val epoch = workspaceEpochForStage(chain, target, digest)
        if (epoch.number != chain.last().number) {
            // Idempotent retry of a committed, sealed historical generation:
            // read only; never place a duplicate revision into the active epoch.
            if (!workspaceStageBytes(tree, epoch.directory, target, digest)
                    .contentEquals(content)) throw DocumentsFailure("STAGE_CHANGED")
            return@synchronized WorkspaceFileLedger.receipt(
                target, "staged", digest, epoch.head
            ) + mapOf("state" to "already_committed",
                "epoch" to epoch.number, "unchanged" to true,
                "pendingRecovery" to false)
        }
        val directory = epoch.directory
        val inventory = children(tree, directory.id)
        val existing = inventory.filter {
            it.name.startsWith("data-r${target.sourceRevision}-")
        }
        if (inventory.count { WorkspaceFileLedger.isStageFile(it.name) } >=
            WorkspaceFileLedger.MAX_VERSIONS && existing.isEmpty()) {
            throw DocumentsFailure("HISTORY_LIMIT")
        }
        if (existing.any { it.name != name } || existing.size > 1)
            throw DocumentsFailure("STAGE_REVISION_CONFLICT")
        val key = workspacePendingKey(target)
        val intent = listOf(target.module, target.idHash, target.logicalPath,
            target.sourceRevision.toString(), target.sourceHash,
            target.formatVersion, digest).joinToString("|")
        val prior = prefs.getString(key, null)
        if (prior != null && prior != intent) throw DocumentsFailure("PENDING_RECOVERY")
        if (prior == null && !prefs.edit().putString(key, intent).commit())
            throw DocumentsFailure("STATE_NOT_SAVED")
        val old = existing.singleOrNull()
        val file = old ?: createFile(tree, directory, name)
        if (old == null) {
            if (read(tree, file.id, WorkspaceFileLedger.MAX_BYTES).isNotEmpty())
                throw DocumentsFailure("UNSAFE_CREATE_COLLISION")
            try {
                resolver.openOutputStream(documentUri(tree, file.id), "wt")?.use {
                    it.write(content)
                    it.flush()
                } ?: throw DocumentsFailure("PROVIDER_UNAVAILABLE")
            } catch (e: DocumentsFailure) { throw e }
            catch (_: SecurityException) { throw DocumentsFailure("PERMISSION_REVOKED") }
            catch (_: Exception) { throw DocumentsFailure("WRITE_UNCERTAIN") }
        }
        val selected = child(tree, directory.id, name)
            ?: throw DocumentsFailure("STAGE_MISSING")
        if (selected.id != file.id || sha(read(tree, file.id,
                WorkspaceFileLedger.MAX_BYTES)) != digest) {
            throw DocumentsFailure("STAGE_CHANGED")
        }
        if (!prefs.edit().putBoolean(workspaceSeenKey(target), true).commit())
            throw DocumentsFailure("STATE_NOT_SAVED")
        return@synchronized WorkspaceFileLedger.receipt(target, "staged", digest, epoch.head) +
            mapOf("state" to "staged", "stageName" to name,
                "epoch" to epoch.number, "unchanged" to (old != null),
                "pendingRecovery" to true)
    }

    /**
     * Two-phase observed head publication:
     *  - first publish may create a missing stable file once from a verified stage;
     *  - later publishes NEVER write the existing stable file. The user/editor
     *    must apply the staged version, then explicitly confirm matching SHA.
     *  - marker is appended only after observing the stable bytes. It is
     *    re-read together with the stable bytes afterwards. Races can still
     *    happen after return; recheck on every read; NEVER claim file_primary.
     */
    @Synchronized override fun workspaceCommitObservedHead(
        target: WorkspaceFileLedger.Target, contentSha256: String,
        expectedParentSha256: String?, userConfirmed: Boolean
    ): Map<String, Any?> = synchronized(workspaceLedgerLock) {
        if (!userConfirmed) throw DocumentsFailure("CONFIRMATION_REQUIRED")
        if (prefs.contains(workspaceRecoveryKey(target)) ||
            prefs.contains(workspaceRestoreKey(target)))
            throw DocumentsFailure("RECOVERY_PENDING")
        try { target.validate(); WorkspaceFileLedger.stageName(target, contentSha256) }
        catch (_: IllegalArgumentException) { throw DocumentsFailure("INVALID_TARGET") }
        if (expectedParentSha256 != null &&
            !Regex("[0-9a-f]{64}").matches(expectedParentSha256))
            throw DocumentsFailure("INVALID_PARENT")
        if (prefs.contains("workspace_archive_pending:${target.module}:${target.idHash}"))
            throw DocumentsFailure("ARCHIVE_PENDING_RECOVERY")
        val (tree, root) = workspaceRoot(true)
        val ledger = workspaceLedgerFolder(tree, root, target, false)
            ?: throw DocumentsFailure("STAGE_MISSING")
        val chain = workspaceEpochChain(tree, ledger, target)
        val active = chain.last()
        val latest = workspaceLatestHead(chain)
        val globalParent = latest?.head
        val stageIntent = listOf(target.module, target.idHash, target.logicalPath,
            target.sourceRevision.toString(), target.sourceHash,
            target.formatVersion, contentSha256).joinToString("|")
        val pendingStage = prefs.getString(workspacePendingKey(target), null)
        if (pendingStage != null && pendingStage != stageIntent)
            throw DocumentsFailure("PENDING_RECOVERY")
        val stableParent = workspaceStableParent(tree, root, target, false)
        val leaf = target.logicalPath.substringAfterLast("/")
        val initialStable = stableParent?.let { child(tree, it.id, leaf) }

        // Retry of a previously committed generation, including a sealed
        // epoch. Its previous global SHA is the local parent SHA, or the epoch
        // anchor's previous head for the first generation of an epoch.
        if (globalParent != null &&
            globalParent.entry.sourceRevision == target.sourceRevision) {
            val epoch = latest ?: throw DocumentsFailure("HEAD_MISSING")
            val actualParent = if (globalParent.entry.generation == 1L &&
                epoch.number > 1) epoch.anchor?.previousHeadSha256
                else globalParent.entry.parentCommitSha256
            if (globalParent.entry.sourceHash != target.sourceHash ||
                globalParent.entry.contentSha256 != contentSha256 ||
                globalParent.entry.formatVersion != target.formatVersion ||
                actualParent != expectedParentSha256)
                throw DocumentsFailure("HEAD_REVISION_CONFLICT")
            val saved = workspaceStageBytes(
                tree, epoch.directory, target, contentSha256
            )
            if (initialStable == null ||
                sha(read(tree, initialStable.id, WorkspaceFileLedger.MAX_BYTES)) !=
                    contentSha256 ||
                sha(saved) != contentSha256)
                throw DocumentsFailure("STABLE_CHANGED_CONFLICT")
            if (!prefs.edit().putBoolean(workspaceSeenKey(target), true)
                    .remove(workspacePendingKey(target))
                    .remove(workspacePublishKey(target)).commit())
                throw DocumentsFailure("STATE_NOT_SAVED")
            return@synchronized WorkspaceFileLedger.receipt(target, "staged",
                contentSha256, globalParent) + mapOf(
                "state" to "observed_head", "epoch" to epoch.number,
                "globalGeneration" to WorkspaceFileEpochs.globalGeneration(
                    epoch.number, globalParent.entry.generation),
                "unchanged" to true)
        }
        if (globalParent?.sha256 != expectedParentSha256)
            throw DocumentsFailure("STALE_HEAD")
        if (globalParent != null &&
            target.sourceRevision <= globalParent.entry.sourceRevision)
            throw DocumentsFailure("STALE_HEAD")
        if (active.head?.entry?.generation ==
            WorkspaceFileLedger.MAX_VERSIONS.toLong())
            throw DocumentsFailure("ARCHIVE_REQUIRED")

        val directory = active.directory
        val data = workspaceStageBytes(tree, directory, target, contentSha256)
        val next = try {
            WorkspaceFileLedger.next(target, active.head, contentSha256)
        } catch (_: IllegalArgumentException) { throw DocumentsFailure("STALE_HEAD") }
        val serialized = WorkspaceFileLedger.encode(next)
        val pendingKey = workspacePublishKey(target)
        val oldIntent = prefs.getString(pendingKey, null)
        if (oldIntent != null && oldIntent != serialized)
            throw DocumentsFailure("HEAD_PENDING_CONFLICT")
        if (globalParent == null && initialStable != null && oldIntent == null)
            throw DocumentsFailure("UNTRACKED_STABLE_FILE")
        if (globalParent != null && initialStable == null)
            throw DocumentsFailure("STABLE_MISSING")
        if (oldIntent == null &&
            !prefs.edit().putString(pendingKey, serialized).commit())
            throw DocumentsFailure("STATE_NOT_SAVED")

        // Only first-ever publication may write the stable target. A later
        // version must already have been applied by an external/user editor.
        val stable = if (initialStable == null) {
            if (globalParent != null) throw DocumentsFailure("STABLE_MISSING")
            val parent = workspaceStableParent(tree, root, target, true)
                ?: throw DocumentsFailure("STABLE_DIRECTORY_MISSING")
            if (child(tree, parent.id, leaf) != null)
                throw DocumentsFailure("UNTRACKED_STABLE_FILE")
            val created = createFile(tree, parent, leaf)
            if (read(tree, created.id, WorkspaceFileLedger.MAX_BYTES).isNotEmpty())
                throw DocumentsFailure("UNSAFE_CREATE_COLLISION")
            try {
                resolver.openOutputStream(documentUri(tree, created.id), "wt")?.use {
                    it.write(data)
                    it.flush()
                } ?: throw DocumentsFailure("PROVIDER_UNAVAILABLE")
            } catch (e: DocumentsFailure) { throw e }
            catch (_: SecurityException) { throw DocumentsFailure("PERMISSION_REVOKED") }
            catch (_: Exception) { throw DocumentsFailure("WRITE_UNCERTAIN") }
            val checked = child(tree, parent.id, leaf)
                ?: throw DocumentsFailure("STABLE_MISSING")
            if (checked.id != created.id)
                throw DocumentsFailure("STABLE_CHANGED_CONFLICT")
            checked
        } else initialStable
        if (sha(read(tree, stable.id, WorkspaceFileLedger.MAX_BYTES)) != contentSha256)
            throw DocumentsFailure("STABLE_CHANGED_CONFLICT")

        val markerName = WorkspaceFileLedger.headName(next)
        val priorFile = child(tree, directory.id, markerName)
        val newFile = priorFile ?: createFile(tree, directory, markerName)
        if (priorFile == null) {
            if (read(tree, newFile.id, 4096).isNotEmpty())
                throw DocumentsFailure("UNSAFE_CREATE_COLLISION")
            try {
                resolver.openOutputStream(documentUri(tree, newFile.id), "wt")?.use {
                    it.write(serialized.toByteArray(Charsets.UTF_8))
                    it.flush()
                } ?: throw DocumentsFailure("PROVIDER_UNAVAILABLE")
            } catch (e: DocumentsFailure) { throw e }
            catch (_: SecurityException) { throw DocumentsFailure("PERMISSION_REVOKED") }
            catch (_: Exception) { throw DocumentsFailure("WRITE_UNCERTAIN") }
        }
        if (!read(tree, newFile.id, 4096)
            .contentEquals(serialized.toByteArray(Charsets.UTF_8)))
            throw DocumentsFailure("HEAD_MARKER_CONFLICT")

        val restored = workspaceEpochChain(tree, ledger, target)
        val final = restored.lastOrNull()?.head ?: throw DocumentsFailure("HEAD_MISSING")
        if (restored.last().number != active.number ||
            final.sha256 != WorkspaceFileLedger.headSha256(next))
            throw DocumentsFailure("HEAD_CHAIN_CONFLICT")
        if (sha(read(tree, stable.id, WorkspaceFileLedger.MAX_BYTES)) != contentSha256)
            throw DocumentsFailure("STABLE_CHANGED_DURING_COMMIT")
        if (!workspaceStageBytes(tree, directory, target, contentSha256)
            .contentEquals(data)) throw DocumentsFailure("STAGE_CHANGED")
        if (!prefs.edit().putBoolean(workspaceSeenKey(target), true)
                .remove(workspacePendingKey(target)).remove(pendingKey).commit())
            throw DocumentsFailure("STATE_NOT_SAVED")
        return@synchronized WorkspaceFileLedger.receipt(target, "staged",
            contentSha256, final) + mapOf(
            "state" to "observed_head", "epoch" to active.number,
            "globalGeneration" to WorkspaceFileEpochs.globalGeneration(
                active.number, final.entry.generation),
            "unchanged" to (priorFile != null))
    }

    /**
     * Recovery status always comes from SAF artifacts, NOT the private pending
     * map. Never select highest mtime or silently skip malformed head files.
     */
    /**
     * On-demand cross-epoch inventory. Every epoch anchor and parent-linked
     * head is independently reconstructed from SAF; a broken archived segment
     * is never skipped. Orphan data is preserved and explicitly reported.
     */
    @Synchronized override fun workspaceListSnapshot(
        target: WorkspaceFileLedger.Target
    ): Map<String, Any?> {
        try { target.validate() }
        catch (_: IllegalArgumentException) { throw DocumentsFailure("INVALID_TARGET") }
        val (tree, root) = workspaceRoot(false)
        val ledger = workspaceLedgerFolder(tree, root, target, false)
        val chain = if (ledger == null) emptyList()
            else workspaceEpochChain(tree, ledger, target)
        val latest = workspaceLatestHead(chain)
        val head = latest?.head
        val summary = workspaceEpochSummaries(tree, chain)
        val active = chain.lastOrNull()
        val files = if (active == null) emptyList() else
            children(tree, active.directory.id)
        val stages = files.filter { WorkspaceFileLedger.isStageFile(it.name) }
            .map { it.name }.sorted()
        val markers = files.filter { WorkspaceFileLedger.isPossibleMarker(it.name) }
            .map { it.name }.sorted()
        val orphanCount = summary.sumOf { it.orphanFiles }
        val pending = prefs.contains(workspacePendingKey(target)) ||
            prefs.contains(workspacePublishKey(target)) ||
            prefs.contains(workspaceRecoveryKey(target)) ||
            prefs.contains(workspaceRestoreKey(target)) ||
            prefs.contains("workspace_archive_pending:${target.module}:${target.idHash}")
        var issue: String? = null
        if (orphanCount > 0) issue = "ORPHAN_FILES"
        if (head != null && head.entry.sourceRevision == target.sourceRevision &&
            (head.entry.sourceHash != target.sourceHash ||
                head.entry.formatVersion != target.formatVersion)) {
            issue = "SOURCE_IDENTITY_CONFLICT"
        }
        val parent = workspaceStableParent(tree, root, target, false)
        val stable = parent?.let {
            child(tree, it.id, target.logicalPath.substringAfterLast("/"))
        }
        val stableHash = if (stable == null) null
            else sha(read(tree, stable.id, WorkspaceFileLedger.MAX_BYTES))
        if (head != null) {
            if (stableHash == null) issue = "STABLE_MISSING"
            else if (head.entry.contentSha256 != stableHash)
                issue = "STABLE_CHANGED_CONFLICT"
            else if (issue == null) {
                try {
                    val epoch = latest ?: throw DocumentsFailure("HEAD_MISSING")
                    workspaceStageBytes(tree, epoch.directory, target.copy(
                        sourceRevision = head.entry.sourceRevision,
                        sourceHash = head.entry.sourceHash,
                        formatVersion = head.entry.formatVersion
                    ), head.entry.contentSha256)
                } catch (e: DocumentsFailure) { issue = e.code }
            }
        } else if (stable != null) issue = "UNTRACKED_STABLE_FILE"
        val state = when {
            issue != null && issue != "ORPHAN_FILES" -> "conflict"
            issue != null || pending -> "partial"
            head != null -> "staged"
            summary.any { it.stagedFiles > 0 } -> "staged"
            else -> "legacy_authority"
        }
        return WorkspaceFileLedger.receipt(target, state,
            stableHash ?: head?.entry?.contentSha256, head, issue) +
            mapOf(
                "state" to state, "stableFilePresent" to (stable != null),
                "stableObservedSha256" to stableHash,
                "pendingRecovery" to pending, "orphanCount" to orphanCount,
                "stageCount" to summary.sumOf { it.stagedFiles },
                "headCount" to summary.sumOf { it.committedVersions },
                "stageNames" to stages.take(32), "headNames" to markers.take(32),
                "truncated" to (stages.size > 32 || markers.size > 32),
                "epochCount" to chain.size,
                "activeEpoch" to active?.number,
                "archivedEpochCount" to chain.count { it.number < (active?.number ?: 1) },
                "headEpoch" to latest?.number,
                "globalGeneration" to if (head == null || latest == null) null
                    else WorkspaceFileEpochs.globalGeneration(
                        latest.number, head.entry.generation),
                "headCurrentSourceRevision" to head?.entry?.sourceRevision,
                "fileObservationMatchesHead" to (
                    head != null && stableHash == head.entry.contentSha256 &&
                        issue == null),
                "authorityActivated" to false,
                "historyArchivedInPlace" to true
            )
    }

    @Synchronized override fun workspaceReconcile(
        target: WorkspaceFileLedger.Target
    ): Map<String, Any?> = try {
        workspaceListSnapshot(target)
    } catch (e: DocumentsFailure) {
        val state = when (e.code) {
            "PERMISSION_REVOKED", "UNCONFIGURED", "READ_ONLY" -> "permission_lost"
            "WORKSPACE_MISSING" -> "missing"
            "DIRECTORY_TOO_LARGE", "HISTORY_LIMIT", "ARCHIVE_LIMIT",
            "ARCHIVE_ANCHOR_PENDING", "ARCHIVE_PENDING_RECOVERY",
            "ORPHAN_FILES" -> "partial"
            else -> "conflict"
        }
        WorkspaceFileLedger.receipt(target, state, null, null, e.code)
    } catch (_: SecurityException) {
        WorkspaceFileLedger.receipt(target, "permission_lost", null, null,
            "PERMISSION_REVOKED")
    }

    /** Verified stable+staged bytes only; no claim of full business authority. */
    @Synchronized override fun workspaceReadVerified(
        target: WorkspaceFileLedger.Target
    ): Map<String, Any?> {
        val report = workspaceListSnapshot(target)
        val hash = report["destinationHash"] as? String
        if (report["lastErrorCode"] != null || hash == null ||
            report["headSha256"] == null || report["pendingRecovery"] == true ||
            report["headCurrentSourceRevision"] != target.sourceRevision ||
            report["fileObservationMatchesHead"] != true) {
            throw DocumentsFailure("UNVERIFIED_OR_CONFLICTED")
        }
        val (tree, root) = workspaceRoot(false)
        val parent = workspaceStableParent(tree, root, target, false)
            ?: throw DocumentsFailure("STABLE_MISSING")
        val stable = child(tree, parent.id, target.logicalPath.substringAfterLast("/"))
            ?: throw DocumentsFailure("STABLE_MISSING")
        val bytes = read(tree, stable.id, WorkspaceFileLedger.MAX_BYTES)
        if (sha(bytes) != hash) throw DocumentsFailure("STABLE_CHANGED_DURING_READ")
        val ledger = workspaceLedgerFolder(tree, root, target, false)
            ?: throw DocumentsFailure("STAGE_MISSING")
        val chain = workspaceEpochChain(tree, ledger, target)
        val current = workspaceLatestHead(chain)
            ?: throw DocumentsFailure("HEAD_MISSING")
        val committed = current.head ?: throw DocumentsFailure("HEAD_MISSING")
        if (committed.sha256 != report["headSha256"] ||
            committed.entry.contentSha256 != hash)
            throw DocumentsFailure("HEAD_CHANGED_DURING_READ")
        if (!workspaceStageBytes(tree, current.directory, target, hash)
            .contentEquals(bytes)) throw DocumentsFailure("STAGE_CHANGED")
        return report + mapOf("content" to bytes, "state" to "observed_bytes",
            "authorityState" to "staged")
    }


    /**
     * Read-only, bounded operational recovery plan: inspect the actual entity
     * files, report exact SHA/filename mismatches and list *possible* orphan
     * artifacts. Neither a newer mtime nor a matching truncated hash grants
     * authority. All mutating actions require a fresh explicit confirmation.
     */
    @Synchronized override fun workspaceInspectRecovery(
        target: WorkspaceFileLedger.Target
    ): Map<String, Any?> {
        try { target.validate() }
        catch (_: IllegalArgumentException) { throw DocumentsFailure("INVALID_TARGET") }
        val receipt = workspaceReconcile(target)
        val preliminary = receipt["authorityState"] as? String ?: "conflict"
        if (preliminary == "permission_lost" || preliminary == "missing") {
            return receipt + mapOf(
                "state" to preliminary,
                "actions" to WorkspaceFileRecoveryPolicy.actions(
                    true, false, false, false, false, false),
                "candidates" to emptyList<Any>(),
                "needsUserConfirmation" to true
            )
        }
        val (tree, root) = workspaceRoot(false)
        val ledger = workspaceLedgerFolder(tree, root, target, false)
        val stableParent = workspaceStableParent(tree, root, target, false)
        val stable = stableParent?.let {
            child(tree, it.id, target.logicalPath.substringAfterLast("/"))
        }
        val stableHash = if (stable == null) null
            else sha(read(tree, stable.id, WorkspaceFileLedger.MAX_BYTES))
        val pendingKinds = listOfNotNull(
            "stage".takeIf { prefs.contains(workspacePendingKey(target)) },
            "commit".takeIf { prefs.contains(workspacePublishKey(target)) },
            "archive".takeIf {
                prefs.contains("workspace_archive_pending:${target.module}:${target.idHash}")
            },
            "evidence".takeIf { prefs.contains(workspaceRecoveryKey(target)) },
            "restore".takeIf { prefs.contains(workspaceRestoreKey(target)) }
        )
        val directories = mutableListOf<Pair<Int, Node>>()
        if (ledger != null) {
            directories.add(1 to ledger)
            val container = child(tree, ledger.id, "epochs")
            if (container != null) {
                if (container.mime != DocumentsContract.Document.MIME_TYPE_DIR)
                    throw DocumentsFailure("ARCHIVE_DIRECTORY_CONFLICT")
                val found = children(tree, container.id)
                if (found.size >= WorkspaceFileEpochs.MAX_EPOCHS)
                    throw DocumentsFailure("ARCHIVE_LIMIT")
                found.forEach { dir ->
                    val number = WorkspaceFileEpochs.parseEpochDir(dir.name)
                        ?: throw DocumentsFailure("ARCHIVE_DIRECTORY_CONFLICT")
                    if (dir.mime != DocumentsContract.Document.MIME_TYPE_DIR)
                        throw DocumentsFailure("ARCHIVE_DIRECTORY_CONFLICT")
                    directories.add(number to dir)
                }
            }
        }
        val candidates = mutableListOf<Map<String, Any?>>()
        var candidateCount = 0
        var malformedCount = 0
        var orphanCount = 0
        for ((epoch, folder) in directories.sortedBy { it.first }) {
            val files = children(tree, folder.id)
            val recorded = mutableSetOf<String>()
            var recordTrustworthy = true
            for (node in files.filter {
                WorkspaceFileLedger.isPossibleMarker(it.name)
            }) {
                try {
                    val raw = read(tree, node.id, 4096)
                    val content = Charsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(raw)).toString()
                    recorded.add(WorkspaceFileLedger.decode(
                        WorkspaceFileLedger.FileRecord(node.name, content)
                    ).entry.stageName)
                } catch (_: Exception) { recordTrustworthy = false }
            }
            for (file in files.filter {
                WorkspaceFileLedger.isStageFile(it.name) ||
                    WorkspaceFileLedger.isPossibleMarker(it.name) ||
                    WorkspaceFileEpochs.isPossibleAnchor(it.name)
            }) {
                val stageCandidate = WorkspaceFileEpochs.parseStageName(file.name)
                val reportedError = receipt["lastErrorCode"] as? String
                val regularMarker = WorkspaceFileLedger.isPossibleMarker(file.name)
                val archivedAnchor = WorkspaceFileEpochs.isPossibleAnchor(file.name)
                // Return a bounded *anomaly* list, not the first 32 routine
                // committed files in an epoch with 512 normal artifacts.
                if (regularMarker && recordTrustworthy &&
                    reportedError != "HEAD_CHAIN_CONFLICT") continue
                if (archivedAnchor && reportedError?.startsWith("ARCHIVE") != true)
                    continue
                val damagedCurrentStage = reportedError == "STAGE_CHANGED" &&
                    stageCandidate?.revision == receipt["headCurrentSourceRevision"]
                if (stageCandidate != null && recordTrustworthy &&
                    file.name in recorded && !damagedCurrentStage) continue
                candidateCount++
                if (candidateCount > WorkspaceFileRecoveryPolicy.MAX_PREVIEW_ITEMS) continue
                val raw = try { read(tree, file.id, WorkspaceFileLedger.MAX_BYTES) }
                    catch (e: DocumentsFailure) {
                        malformedCount++
                        candidates.add(mapOf("epoch" to epoch, "name" to file.name,
                            "state" to "unreadable", "errorCode" to e.code))
                        continue
                    }
                val observed = sha(raw)
                val stage = WorkspaceFileEpochs.parseStageName(file.name)
                val status = when {
                    WorkspaceFileLedger.isStageFile(file.name) && stage == null ->
                        "invalid_stage_name"
                    stage != null && stage.sha256 != observed -> "damaged_or_partial"
                    stage != null && !recordTrustworthy -> "possibly_unlinked"
                    stage != null && file.name !in recorded -> "orphan_unlinked"
                    stage != null -> "referenced_stage"
                    WorkspaceFileLedger.isPossibleMarker(file.name) &&
                        !recordTrustworthy -> "untrusted_marker"
                    WorkspaceFileEpochs.isPossibleAnchor(file.name) ->
                        "archive_anchor_inspect"
                    else -> "committed_marker"
                }
                if (status in setOf("invalid_stage_name", "damaged_or_partial",
                        "untrusted_marker")) malformedCount++
                if (status == "orphan_unlinked" || status == "possibly_unlinked")
                    orphanCount++
                candidates.add(mapOf<String, Any?>(
                    "epoch" to epoch, "name" to file.name,
                    "observedSha256" to observed,
                    "expectedSha256" to stage?.sha256,
                    "state" to status,
                    "sourceRevision" to stage?.revision,
                    "preservationAllowed" to try {
                        WorkspaceFileRecoveryPolicy.requireSourceName(
                            WorkspaceFileRecoveryPolicy.Kind.ENTITY_ARTIFACT,
                            file.name)
                        true
                    } catch (_: IllegalArgumentException) { false }
                ))
            }
        }
        val latest = if (ledger == null) null else try {
            workspaceLatestHead(workspaceEpochChain(tree, ledger, target))
        } catch (_: DocumentsFailure) {
            if (prefs.contains("workspace_archive_pending:${target.module}:${target.idHash}"))
                try {
                    workspaceLatestHead(workspaceEpochChain(
                        tree, ledger, target, allowTrailingEmptyPending = true))
                } catch (_: DocumentsFailure) { null }
            else null
        }
        val current = latest?.head
        val missingRestoreReady = if (stable == null && latest != null &&
            current != null) try {
            val stageTarget = target.copy(
                sourceRevision = current.entry.sourceRevision,
                sourceHash = current.entry.sourceHash,
                formatVersion = current.entry.formatVersion)
            workspaceStageBytes(
                tree, latest.directory, stageTarget, current.entry.contentSha256)
            true
        } catch (_: DocumentsFailure) { false } else false
        val actions = WorkspaceFileRecoveryPolicy.actions(
            permissionLost = false,
            hasStable = stable != null,
            hasUnresolvedEvidence = (orphanCount > 0 || malformedCount > 0 ||
                receipt["lastErrorCode"] != null),
            recoverableMissingStable = WorkspaceFileRecoveryPolicy.canOfferRestore(
                stable != null, current?.sha256, missingRestoreReady,
                receipt["lastErrorCode"]?.toString()?.startsWith("ARCHIVE") == true),
            canArchive = current?.entry?.generation ==
                WorkspaceFileLedger.MAX_VERSIONS.toLong() &&
                directories.size < WorkspaceFileEpochs.MAX_EPOCHS &&
                pendingKinds.isEmpty(),
            hasPending = pendingKinds.isNotEmpty()
        )
        return receipt + mapOf<String, Any?>(
            "state" to if (receipt["lastErrorCode"] != null)
                receipt["authorityState"] else "recovery_inspection",
            "stableObservedSha256" to stableHash,
            "stableFilePresent" to (stable != null),
            "candidates" to candidates,
            "candidateCount" to candidateCount,
            "orphanPreviewCount" to orphanCount,
            "malformedPreviewCount" to malformedCount,
            "truncated" to (candidateCount > WorkspaceFileRecoveryPolicy.MAX_PREVIEW_ITEMS),
            "pendingKinds" to pendingKinds,
            "pendingProofs" to pendingKinds.map { kind ->
                val key = when (kind) {
                    "stage" -> workspacePendingKey(target)
                    "commit" -> workspacePublishKey(target)
                    "archive" -> "workspace_archive_pending:${target.module}:${target.idHash}"
                    "evidence" -> workspaceRecoveryKey(target)
                    else -> workspaceRestoreKey(target)
                }
                mapOf("kind" to kind,
                    "pendingSha256" to prefs.getString(key, null)?.let {
                        ContentContract.sha256(it)
                    },
                    "canDismissWithoutFileChanges" to
                        (kind == "stage" || kind == "evidence"))
            },
            "archiveResumeExpectedHeadSha256" to if (
                "archive" in pendingKinds &&
                current?.entry?.generation == WorkspaceFileLedger.MAX_VERSIONS.toLong()
            ) current.sha256 else null,
            "actions" to actions,
            "needsUserConfirmation" to true,
            "automaticAdoption" to false,
            "deletedFileCount" to 0
        )
    }

    /**
     * Supervised release of an obsolete *private hint*, not any user file.
     * Allows a new revision to be staged while old orphan/corrupt artifacts
     * remain discoverable. Committed head, archive and restore intents cannot
     * be dismissed through this API because they may represent a partial
     * business-visible publication.
     */
    @Synchronized override fun workspaceDismissPending(
        target: WorkspaceFileLedger.Target, kind: String,
        expectedPendingSha256: String, confirmed: Boolean
    ): Map<String, Any?> = synchronized(workspaceLedgerLock) {
        if (!confirmed) throw DocumentsFailure("CONFIRMATION_REQUIRED")
        try { target.validate()
            WorkspaceFileRecoveryPolicy.dismissiblePendingKind(kind)
        } catch (_: IllegalArgumentException) {
            throw DocumentsFailure("PENDING_KIND_BLOCKED")
        }
        if (!Regex("[0-9a-f]{64}").matches(expectedPendingSha256))
            throw DocumentsFailure("INVALID_HASH")
        workspaceRoot(true) // no revoke bypass; this action only touches local prefs
        val key = if (kind == "stage") workspacePendingKey(target)
            else workspaceRecoveryKey(target)
        val stored = prefs.getString(key, null)
            ?: throw DocumentsFailure("PENDING_NOT_FOUND")
        if (ContentContract.sha256(stored) != expectedPendingSha256)
            throw DocumentsFailure("PENDING_CHANGED")
        if (!prefs.edit().putBoolean(workspaceSeenKey(target), true)
                .remove(key).commit()) throw DocumentsFailure("STATE_NOT_SAVED")
        return@synchronized mapOf<String, Any?>(
            "state" to "pending_hint_dismissed",
            "authorityState" to "partial", "authorityActivated" to false,
            "kind" to kind, "droppedUserFiles" to 0,
            "originalArtifactsRetained" to true,
            "stillRequiresManualReview" to true
        )
    }

    /**
     * Exact user-confirmed evidence preservation. The source may be a stable
     * editable file or an orphan/partial artifact in one named epoch. Copies
     * raw bytes into another *new* document; never repairs, adopts, deletes or
     * rewrites the source. A damaged anchor/marker can be preserved even if
     * the linked chain itself cannot currently be decoded.
     */
    @Synchronized override fun workspacePreserveEvidence(
        target: WorkspaceFileLedger.Target, kindText: String, epoch: Int?,
        sourceName: String?, expectedObservedSha256: String,
        confirmed: Boolean
    ): Map<String, Any?> = synchronized(workspaceLedgerLock) {
        if (!confirmed) throw DocumentsFailure("CONFIRMATION_REQUIRED")
        val kind = try {
            target.validate()
            WorkspaceFileRecoveryPolicy.kind(kindText).also {
                WorkspaceFileRecoveryPolicy.requireSourceName(it, sourceName)
            }
        } catch (_: IllegalArgumentException) {
            throw DocumentsFailure("INVALID_EVIDENCE_SOURCE")
        }
        val copyName = try {
            WorkspaceFileRecoveryPolicy.preservationName(expectedObservedSha256)
        } catch (_: IllegalArgumentException) { throw DocumentsFailure("INVALID_HASH") }
        if (kind == WorkspaceFileRecoveryPolicy.Kind.STABLE && epoch != null)
            throw DocumentsFailure("INVALID_EPOCH")
        if (kind == WorkspaceFileRecoveryPolicy.Kind.ENTITY_ARTIFACT &&
            (epoch == null || epoch !in 1..WorkspaceFileEpochs.MAX_EPOCHS))
            throw DocumentsFailure("INVALID_EPOCH")
        val (tree, root) = workspaceRoot(true)
        val ledger = workspaceLedgerFolder(tree, root, target, true)
            ?: throw DocumentsFailure("LEDGER_UNAVAILABLE")
        val source = if (kind == WorkspaceFileRecoveryPolicy.Kind.STABLE) {
            val parent = workspaceStableParent(tree, root, target, false)
                ?: throw DocumentsFailure("STABLE_MISSING")
            child(tree, parent.id, target.logicalPath.substringAfterLast("/"))
                ?: throw DocumentsFailure("STABLE_MISSING")
        } else {
            val folder = workspaceRawEpochDirectory(tree, ledger,
                epoch ?: throw DocumentsFailure("INVALID_EPOCH"))
            child(tree, folder.id, sourceName ?: throw DocumentsFailure("INVALID_INPUT"))
                ?: throw DocumentsFailure("EVIDENCE_SOURCE_MISSING")
        }
        val bytes = read(tree, source.id, WorkspaceFileLedger.MAX_BYTES)
        val observed = sha(bytes)
        if (observed != expectedObservedSha256)
            throw DocumentsFailure("EVIDENCE_CHANGED")
        val pendingKey = workspaceRecoveryKey(target)
        val intent = listOf(target.idHash, kindText, epoch ?: 0,
            source.id, source.name, observed).joinToString("|")
        val previous = prefs.getString(pendingKey, null)
        if (previous != null && previous != intent)
            throw DocumentsFailure("EVIDENCE_PENDING_CONFLICT")
        if (previous == null && !prefs.edit().putString(pendingKey, intent).commit())
            throw DocumentsFailure("STATE_NOT_SAVED")
        val recovery = folder(tree, ledger, "recovery", true)
        val previousFile = child(tree, recovery.id, copyName)
        val saved = previousFile ?: createFile(tree, recovery, copyName)
        if (previousFile == null) {
            if (read(tree, saved.id, WorkspaceFileLedger.MAX_BYTES).isNotEmpty())
                throw DocumentsFailure("UNSAFE_CREATE_COLLISION")
            try {
                resolver.openOutputStream(documentUri(tree, saved.id), "wt")?.use {
                    it.write(bytes)
                    it.flush()
                } ?: throw DocumentsFailure("PROVIDER_UNAVAILABLE")
            } catch (e: DocumentsFailure) { throw e }
            catch (_: SecurityException) { throw DocumentsFailure("PERMISSION_REVOKED") }
            catch (_: Exception) { throw DocumentsFailure("WRITE_UNCERTAIN") }
        }
        if (sha(read(tree, saved.id, WorkspaceFileLedger.MAX_BYTES)) != observed)
            throw DocumentsFailure("EVIDENCE_COPY_CONFLICT")
        if (sha(read(tree, source.id, WorkspaceFileLedger.MAX_BYTES)) != observed)
            throw DocumentsFailure("SOURCE_CHANGED_DURING_PRESERVATION")
        if (!prefs.edit().putBoolean(workspaceSeenKey(target), true)
                .remove(pendingKey).commit()) throw DocumentsFailure("STATE_NOT_SAVED")
        return@synchronized mapOf<String, Any?>(
            "state" to "evidence_preserved", "authorityState" to "staged",
            "authorityActivated" to false, "sourceKind" to kindText,
            "sourceName" to source.name, "sourceEpoch" to epoch,
            "sourceSha256" to observed, "copyName" to copyName,
            "copySha256" to observed, "unchanged" to (previousFile != null),
            "deletedSources" to 0, "resolvedConflict" to false
        )
    }

    /**
     * Explicit, create-only stable file reconstruction from a validated
     * append-only head. A deleted file might have been moved or intentionally
     * removed, so callers must preview and obtain fresh user confirmation.
     * Existing same-name/partial documents are NEVER truncated or replaced.
     */
    @Synchronized override fun workspaceRestoreStable(
        target: WorkspaceFileLedger.Target,
        expectedHeadSha256: String, confirmed: Boolean
    ): Map<String, Any?> = synchronized(workspaceLedgerLock) {
        if (!confirmed) throw DocumentsFailure("CONFIRMATION_REQUIRED")
        try { target.validate() }
        catch (_: IllegalArgumentException) { throw DocumentsFailure("INVALID_TARGET") }
        if (!Regex("[0-9a-f]{64}").matches(expectedHeadSha256))
            throw DocumentsFailure("INVALID_PARENT")
        val (tree, root) = workspaceRoot(true)
        val ledger = workspaceLedgerFolder(tree, root, target, false)
            ?: throw DocumentsFailure("HEAD_MISSING")
        val chain = workspaceEpochChain(tree, ledger, target)
        val latest = workspaceLatestHead(chain)
            ?: throw DocumentsFailure("HEAD_MISSING")
        val head = latest.head ?: throw DocumentsFailure("HEAD_MISSING")
        if (head.sha256 != expectedHeadSha256 ||
            head.entry.sourceRevision != target.sourceRevision ||
            head.entry.sourceHash != target.sourceHash)
            throw DocumentsFailure("RESTORE_HEAD_CHANGED")
        val version = target.copy(formatVersion = head.entry.formatVersion)
        val savedBytes = workspaceStageBytes(
            tree, latest.directory, version, head.entry.contentSha256
        )
        val pendingKey = workspaceRestoreKey(target)
        val intent = head.sha256 + "|" + head.entry.contentSha256
        val previous = prefs.getString(pendingKey, null)
        if (previous != null && previous != intent)
            throw DocumentsFailure("RESTORE_PENDING_CONFLICT")
        val existingParent = workspaceStableParent(tree, root, target, false)
        val fileName = target.logicalPath.substringAfterLast("/")
        val existing = existingParent?.let { child(tree, it.id, fileName) }
        // A crash after a successful write/readback can leave the exact restore
        // intent behind. Complete that retry by READ ONLY verification; never
        // adopt an unrelated existing document or open it for writing.
        if (existing != null && previous == null)
            throw DocumentsFailure("STABLE_EXISTS_NO_OVERWRITE")
        if (previous == null &&
            !prefs.edit().putString(pendingKey, intent).commit())
            throw DocumentsFailure("STATE_NOT_SAVED")
        val parent = workspaceStableParent(tree, root, target, true)
            ?: throw DocumentsFailure("STABLE_DIRECTORY_MISSING")
        val created = existing ?: run {
            if (child(tree, parent.id, fileName) != null)
                throw DocumentsFailure("STABLE_EXISTS_NO_OVERWRITE")
            val fresh = createFile(tree, parent, fileName)
            if (read(tree, fresh.id, WorkspaceFileLedger.MAX_BYTES).isNotEmpty())
                throw DocumentsFailure("UNSAFE_CREATE_COLLISION")
            try {
                resolver.openOutputStream(documentUri(tree, fresh.id), "wt")?.use {
                    it.write(savedBytes)
                    it.flush()
                } ?: throw DocumentsFailure("PROVIDER_UNAVAILABLE")
            } catch (e: DocumentsFailure) { throw e }
            catch (_: SecurityException) { throw DocumentsFailure("PERMISSION_REVOKED") }
            catch (_: Exception) { throw DocumentsFailure("WRITE_UNCERTAIN") }
            fresh
        }
        val reread = child(tree, parent.id, fileName)
            ?: throw DocumentsFailure("STABLE_MISSING")
        if (reread.id != created.id ||
            sha(read(tree, reread.id, WorkspaceFileLedger.MAX_BYTES)) !=
                head.entry.contentSha256 ||
            workspaceLatestHead(workspaceEpochChain(tree, ledger, target))
                ?.head?.sha256 != head.sha256)
            throw DocumentsFailure("RESTORE_UNCERTAIN")
        if (!prefs.edit().putBoolean(workspaceSeenKey(target), true)
                .remove(pendingKey).commit())
            throw DocumentsFailure("STATE_NOT_SAVED")
        return@synchronized mapOf<String, Any?>(
            "state" to "stable_restored_observation", "authorityState" to "staged",
            "authorityActivated" to false, "headSha256" to head.sha256,
            "contentSha256" to head.entry.contentSha256,
            "destinationLogicalPath" to target.logicalPath,
            "originalHistoryRetained" to true, "deletedSources" to 0,
            "unchanged" to (existing != null)
        )
    }

    private fun projection(id: String): JSONObject? {
        val json = prefs.getString("note:$id", null) ?: return null
        return try { JSONObject(json) }
            catch (_: Exception) { throw DocumentsFailure("INVALID_PROJECTION") }
    }
    private fun extension(format: String): String = when (format) {
        "markdown" -> "md"
        "plain" -> "txt"
        else -> throw DocumentsFailure("INVALID_FORMAT")
    }
    private fun bytes(value: String, limit: Int = ContentContract.MAX_BODY_BYTES): ByteArray {
        ContentContract.requireUnicode(value)
        val result = value.toByteArray(Charsets.UTF_8)
        if (result.size > limit || value.any { it == '\u0000' }) {
            throw DocumentsFailure("CONTENT_TOO_LARGE_OR_INVALID")
        }
        return result
    }
    private fun sha(value: ByteArray) = MessageDigest.getInstance("SHA-256")
        .digest(value).joinToString("") {
            "%02x".format(Locale.ROOT, it.toInt() and 255)
        }
    private fun receipt(name: String, hash: String, revision: Long, unchanged: Boolean) =
        mapOf<String, Any?>("state" to "synced", "name" to name,
            "sha256" to hash, "revision" to revision, "unchanged" to unchanged)

    private fun access(requireWrite: Boolean): Scope {
        val raw = prefs.getString("treeUri", null) ?: throw DocumentsFailure("UNCONFIGURED")
        val id = prefs.getString("workspaceId", null)
            ?: throw DocumentsFailure("WORKSPACE_MISSING")
        val tree = try { Uri.parse(raw) }
            catch (_: Exception) { throw DocumentsFailure("INVALID_TREE") }
        val grant = resolver.persistedUriPermissions.firstOrNull {
            it.uri == tree && it.isReadPermission
        } ?: throw DocumentsFailure("PERMISSION_REVOKED")
        if (requireWrite && !grant.isWritePermission) throw DocumentsFailure("READ_ONLY")
        val root = node(tree, id) ?: throw DocumentsFailure("WORKSPACE_MISSING")
        if (root.mime != DocumentsContract.Document.MIME_TYPE_DIR) {
            throw DocumentsFailure("WORKSPACE_MISSING")
        }
        val notes = folder(tree, root, "Notes", false)
        if (requireWrite && notes.flags and
            DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE == 0) {
            throw DocumentsFailure("READ_ONLY")
        }
        return Scope(tree, root, notes)
    }
    private fun documentUri(tree: Uri, id: String) =
        DocumentsContract.buildDocumentUriUsingTree(tree, id)
    private fun node(tree: Uri, id: String): Node? =
        resolver.query(documentUri(tree, id), columns, null, null, null)?.use { c ->
            if (c.moveToFirst()) current(c) else null
        }
    private fun current(c: android.database.Cursor): Node {
        fun field(key: String): String {
            val i = c.getColumnIndex(key)
            return if (i < 0 || c.isNull(i)) "" else c.getString(i)
        }
        val i = c.getColumnIndex(DocumentsContract.Document.COLUMN_FLAGS)
        return Node(field(DocumentsContract.Document.COLUMN_DOCUMENT_ID),
            field(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
            field(DocumentsContract.Document.COLUMN_MIME_TYPE),
            if (i < 0 || c.isNull(i)) 0 else c.getInt(i))
    }
    private fun children(tree: Uri, parentId: String): List<Node> {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId)
        return resolver.query(uri, columns, null, null, null)?.use { c ->
            val entries = ArrayList<Node>()
            while (c.moveToNext()) {
                if (entries.size >= 2000) throw DocumentsFailure("DIRECTORY_TOO_LARGE")
                entries.add(current(c))
            }
            entries
        } ?: throw DocumentsFailure("PROVIDER_UNAVAILABLE")
    }
    private fun child(tree: Uri, id: String, name: String): Node? {
        val found = children(tree, id).filter { it.name.equals(name, ignoreCase = true) }
        if (found.size > 1) throw DocumentsFailure("FILE_CONFLICT")
        return found.singleOrNull()
    }
    private fun folder(tree: Uri, parent: Node, name: String, create: Boolean): Node {
        val existing = child(tree, parent.id, name)
        if (existing != null) {
            if (existing.mime != DocumentsContract.Document.MIME_TYPE_DIR)
                throw DocumentsFailure("FILE_CONFLICT")
            return existing
        }
        if (!create) throw DocumentsFailure("WORKSPACE_MISSING")
        if (parent.flags and DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE == 0)
            throw DocumentsFailure("READ_ONLY")
        val uri = DocumentsContract.createDocument(resolver, documentUri(tree, parent.id),
            DocumentsContract.Document.MIME_TYPE_DIR, name)
            ?: throw DocumentsFailure("PROVIDER_UNAVAILABLE")
        return node(tree, DocumentsContract.getDocumentId(uri))
            ?: throw DocumentsFailure("PROVIDER_UNAVAILABLE")
    }
    private fun createFile(tree: Uri, parent: Node, name: String, mime: String = "text/plain"): Node {
        if (!Regex("[a-zA-Z0-9._-]{1,120}").matches(name) ||
            name.contains("..") || name.startsWith(".")) {
            throw DocumentsFailure("UNSAFE_NAME")
        }
        if (parent.flags and DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE == 0)
            throw DocumentsFailure("READ_ONLY")
        val uri = DocumentsContract.createDocument(resolver,
            documentUri(tree, parent.id), mime, name)
            ?: throw DocumentsFailure("PROVIDER_UNAVAILABLE")
        val created = node(tree, DocumentsContract.getDocumentId(uri))
            ?: throw DocumentsFailure("PROVIDER_UNAVAILABLE")
        if (created.name != name) throw DocumentsFailure("UNEXPECTED_FILE_NAME")
        return created
    }
    private fun read(tree: Uri, id: String,
                     limit: Int = ContentContract.MAX_BODY_BYTES): ByteArray {
        val input = resolver.openInputStream(documentUri(tree, id))
            ?: throw DocumentsFailure("PROVIDER_UNAVAILABLE")
        return input.use { stream ->
            val buffer = ByteArray(8192)
            val output = ByteArrayOutputStream()
            while (true) {
                val n = stream.read(buffer)
                if (n < 0) break
                if (n > 0) {
                    if (output.size() + n > limit)
                        throw DocumentsFailure("CONTENT_TOO_LARGE_OR_INVALID")
                    output.write(buffer, 0, n)
                }
            }
            output.toByteArray()
        }
    }

    // S01 file-first standalone note APIs, reconciled onto the latest S00 WorkspaceFilePort.
    @Synchronized fun listPortableNoteCatalog(
        cursor: String?, limit: Int
    ): Map<String, Any?> {
        val scope = access(false)
        val directory = children(scope.tree, scope.notes.id)
        val page = try {
            OpenNoteCatalogPolicy.page(directory.map { it.name }, cursor, limit)
        } catch (error: IllegalArgumentException) {
            throw DocumentsFailure(
                if (error.message == "CATALOG_CHANGED") "CATALOG_CHANGED"
                else "CATALOG_INVALID"
            )
        }
        val entries = page.ids.map { id ->
            val head = candidateHead(scope, id, directory)
                ?: throw DocumentsFailure("COMMIT_CHAIN_CONFLICT")
            val source = directory.singleOrNull {
                it.name == head.entry.candidateName
            } ?: throw DocumentsFailure("COMMIT_CANDIDATE_MISSING")
            val bytes = read(scope.tree, source.id, maxPortableBytes)
            val fullHash = sha(bytes)
            if (fullHash != head.entry.candidateSha256) {
                throw DocumentsFailure("COMMIT_CANDIDATE_CHANGED")
            }
            val text = try {
                Charsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString()
            } catch (_: Exception) { throw DocumentsFailure("INVALID_UTF8") }
            val note = try { OpenNotePortableReader.parse(text) }
                catch (_: Exception) { throw DocumentsFailure("INVALID_PORTABLE_NOTE") }
            if (note.id != id ||
                note.revision != head.entry.sourceRevision ||
                note.bodyHash != head.entry.bodySha256) {
                throw DocumentsFailure("COMMIT_CANDIDATE_CHANGED")
            }
            // A candidate commit can only be listed as verified when its
            // exact portable attestation is present and readable.
            val attestation = OpenNoteAttestation.Record(
                id, note.revision, source.name, fullHash, note.bodyHash)
            val expected = OpenNoteAttestation.fileName(attestation)
            val prefix = "note-$id-attest-r${note.revision}-"
            val proofs = directory.filter { it.name.startsWith(prefix) }
            if (proofs.size != 1 || proofs.single().name != expected) {
                throw DocumentsFailure("ATTESTATION_REQUIRED")
            }
            val proof = try {
                OpenNoteAttestation.decode(
                    read(scope.tree, proofs.single().id, 4096).toString(Charsets.UTF_8))
            } catch (_: Exception) { throw DocumentsFailure("ATTESTATION_CONFLICT") }
            if (proof != attestation) throw DocumentsFailure("ATTESTATION_CONFLICT")
            mapOf<String, Any?>(
                "itemId" to id,
                "title" to note.title,
                "revision" to note.revision,
                "bodyFormat" to note.bodyFormat,
                "updatedAt" to note.metadata["updatedAt"],
                "archived" to (note.metadata["archivedAt"] != null),
                "tags" to note.metadata["tags"],
                "generation" to head.entry.generation,
                "authority" to "none"
            )
        }
        return mapOf(
            "state" to "candidate_catalog_only",
            "items" to entries, "total" to page.total,
            "hasMore" to (page.nextCursor != null),
            "nextCursor" to page.nextCursor,
            "snapshotDigest" to page.snapshotDigest,
            "authority" to "none"
        )
    }


    /** Resolve the immutable file-primary head without Room or local prefs. */
    private fun primaryHead(
        scope: Scope, id: String, entries: List<Node>
    ): OpenNotePrimaryChain.Head? {
        val matching = entries.filter { OpenNotePrimaryChain.isMarkerLike(it.name, id) }
        if (matching.size > OpenNotePrimaryChain.MAX_REVISIONS ||
            matching.any { OpenNotePrimaryChain.noteIdFromMarker(it.name) != id }) {
            throw DocumentsFailure("PRIMARY_CHAIN_CONFLICT")
        }
        val records = matching.map { file ->
            val raw = read(scope.tree, file.id, 4096)
            val text = try {
                Charsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(raw)).toString()
            } catch (_: Exception) { throw DocumentsFailure("PRIMARY_CHAIN_CONFLICT") }
            OpenNotePrimaryChain.File(file.name, text)
        }
        return try { OpenNotePrimaryChain.resolve(id, records) }
            catch (_: IllegalArgumentException) { throw DocumentsFailure("PRIMARY_CHAIN_CONFLICT") }
    }

    /** Full validation before presenting a file as an active primary note. */
    private fun primarySnapshot(
        scope: Scope, id: String, directory: List<Node>
    ): Pair<OpenNotePrimaryChain.Head, OpenNotePortableReader.Snapshot> {
        val head = primaryHead(scope, id, directory)
            ?: throw DocumentsFailure("PRIMARY_NOTE_MISSING")
        val source = directory.singleOrNull { it.name == head.record.markdownName }
            ?: throw DocumentsFailure("PRIMARY_FILE_MISSING")
        val raw = read(scope.tree, source.id, maxPortableBytes)
        if (sha(raw) != head.record.markdownSha256) {
            throw DocumentsFailure("PRIMARY_FILE_CONFLICT")
        }
        val text = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(raw)).toString()
        } catch (_: Exception) { throw DocumentsFailure("INVALID_UTF8") }
        val parsed = try { OpenNotePortableReader.parse(text) }
            catch (_: Exception) { throw DocumentsFailure("INVALID_PORTABLE_NOTE") }
        if (parsed.id != id || parsed.revision != head.record.noteRevision ||
            parsed.bodyHash != head.record.bodySha256) {
            throw DocumentsFailure("PRIMARY_FILE_CONFLICT")
        }
        return head to parsed
    }

    /** Recover a file-first note from Documents/OmniFlow/Notes without Room. */
    @Synchronized fun readPrimaryNote(itemId: String): Map<String, Any?> {
        val id = ContentContract.uuid(itemId)
        val scope = access(false)
        val (head, note) = primarySnapshot(scope, id, children(scope.tree, scope.notes.id))
        return mapOf<String, Any?>(
            "state" to "file_primary", "authority" to "file",
            "itemId" to id, "revision" to note.revision,
            "commitSha256" to head.sha256, "title" to note.title,
            "body" to note.body, "bodyFormat" to note.bodyFormat,
            "metadata" to note.metadata
        )
    }

    /**
     * Bounded, on-demand primary file catalog, separate from legacy B05 Room
     * and the candidate-only migration catalog. No background SAF traversal.
     */
    @Synchronized fun listPrimaryNotes(cursor: String?, limit: Int): Map<String, Any?> {
        val scope = access(false)
        val directory = children(scope.tree, scope.notes.id)
        val page = try {
            OpenNoteCatalogPolicy.page(directory.map { it.name }, cursor, limit, primary = true)
        } catch (e: IllegalArgumentException) {
            throw DocumentsFailure(if (e.message == "CATALOG_CHANGED") "CATALOG_CHANGED"
                else "CATALOG_INVALID")
        }
        val summaries = page.ids.map { id ->
            val (head, note) = primarySnapshot(scope, id, directory)
            mapOf<String, Any?>(
                "itemId" to id, "title" to note.title, "revision" to note.revision,
                "commitSha256" to head.sha256,
                "updatedAt" to note.metadata["updatedAt"],
                "archived" to (note.metadata["archivedAt"] != null),
                "tags" to note.metadata["tags"], "authority" to "file"
            )
        }
        return mapOf<String, Any?>(
            "state" to "file_primary_catalog", "authority" to "file",
            "items" to summaries, "total" to page.total,
            "hasMore" to (page.nextCursor != null),
            "nextCursor" to page.nextCursor,
            "snapshotDigest" to page.snapshotDigest
        )
    }

    /**
     * Create a brand-new file-authoritative Markdown note. The caller MUST
     * retain itemId and createdAt for retries, including after UI timeout.
     * Old B05 records remain untouched and are never silently adopted.
     *
     * Publication: pending intent -> immutable Markdown -> SHA/read-back ->
     * immutable primary commit marker -> chain rescan -> local receipt. A
     * partial file is never overwritten. All stages fail closed.
     */
    @Synchronized fun createPrimaryNote(
        itemId: String, createdAt: Long, title: String, body: String,
        tags: List<String>
    ): Map<String, Any?> = synchronized(primaryNoteLock) {
        val id = ContentContract.uuid(itemId)
        if (createdAt < 0) throw DocumentsFailure("INVALID_TIME")
        if (tags.size > ContentContract.MAX_TAGS) throw DocumentsFailure("INVALID_TAGS")
        val validated = try {
            ContentContract.validate(ContentDraft(
                kind = ContentKind.NOTE, title = title, body = body,
                bodyState = BodyState.USER_AUTHORED,
                coverage = BodyCoverage.FULL, tags = tags,
                bodyFormat = "markdown"
            ))
        } catch (e: ContentRejected) { throw DocumentsFailure(e.code) }
        val metadata = mapOf<String, Any?>(
            "kind" to "note", "bodyFormat" to "markdown",
            "createdAt" to createdAt, "updatedAt" to createdAt,
            "archivedAt" to null, "readAt" to null,
            "favorite" to false, "inboxPending" to false,
            "sourceLabel" to "", "originUrl" to null,
            "tags" to validated.tags.map { it.display },
            "sources" to emptyList<Any>(), "relations" to emptyList<Any>()
        )
        val markdown = OpenNoteMarkdown.renderV2(
            id, 1L, validated.title, validated.body, metadata)
        val payload = bytes(markdown, maxPortableBytes)
        val digest = sha(payload)
        val commit = OpenNotePrimaryChain.next(id, null, digest, validated.bodyHash)
        val serialized = OpenNotePrimaryChain.encode(commit)
        val scope = access(true)
        val directory = children(scope.tree, scope.notes.id)
        val pendingKey = "primary_note_pending:$id"
        val existingIntent = prefs.getString(pendingKey, null)
        if (existingIntent != null && existingIntent != serialized) {
            throw DocumentsFailure("PRIMARY_PENDING_CONFLICT")
        }
        val existingHead = primaryHead(scope, id, directory)
        if (existingHead != null) {
            if (existingHead.record.generation != 1L ||
                existingHead.record.markdownSha256 != digest ||
                existingHead.record.bodySha256 != validated.bodyHash) {
                throw DocumentsFailure("PRIMARY_NOTE_ALREADY_EXISTS")
            }
            // The existing source must still be an intact, canonical file.
            primarySnapshot(scope, id, directory)
            if (!prefs.edit().putString("primary_note:$id", existingHead.sha256)
                    .remove(pendingKey).commit()) {
                throw DocumentsFailure("STATE_NOT_SAVED")
            }
            return@synchronized mapOf<String, Any?>(
                "state" to "file_primary", "authority" to "file",
                "itemId" to id, "revision" to 1L,
                "commitSha256" to existingHead.sha256, "unchanged" to true)
        }
        // Do not adopt a legacy B05 note or a foreign orphan with same identity.
        if (directory.any {
            it.name.startsWith("note-$id-") &&
                it.name != commit.markdownName && it.name != OpenNotePrimaryChain.markerName(commit)
        }) throw DocumentsFailure("PRIMARY_ID_COLLISION")
        if (existingIntent == null &&
            !prefs.edit().putString(pendingKey, serialized).commit()) {
            throw DocumentsFailure("STATE_NOT_SAVED")
        }
        val old = child(scope.tree, scope.notes.id, commit.markdownName)
        val source = old ?: createFile(scope.tree, scope.notes, commit.markdownName)
        if (old == null) {
            try {
                resolver.openOutputStream(documentUri(scope.tree, source.id), "wt")?.use {
                    it.write(payload)
                    it.flush()
                } ?: throw DocumentsFailure("PROVIDER_UNAVAILABLE")
            } catch (e: DocumentsFailure) { throw e }
            catch (_: SecurityException) { throw DocumentsFailure("PERMISSION_REVOKED") }
            catch (_: Exception) { throw DocumentsFailure("WRITE_UNCERTAIN") }
        }
        if (!read(scope.tree, source.id, maxPortableBytes).contentEquals(payload)) {
            throw DocumentsFailure("PRIMARY_FILE_CONFLICT")
        }
        val marker = child(scope.tree, scope.notes.id, OpenNotePrimaryChain.markerName(commit))
        val markerNode = marker ?: createFile(
            scope.tree, scope.notes, OpenNotePrimaryChain.markerName(commit))
        if (marker == null) {
            try {
                resolver.openOutputStream(documentUri(scope.tree, markerNode.id), "wt")?.use {
                    it.write(serialized.toByteArray(Charsets.UTF_8))
                    it.flush()
                } ?: throw DocumentsFailure("PROVIDER_UNAVAILABLE")
            } catch (e: DocumentsFailure) { throw e }
            catch (_: SecurityException) { throw DocumentsFailure("PERMISSION_REVOKED") }
            catch (_: Exception) { throw DocumentsFailure("WRITE_UNCERTAIN") }
        }
        if (read(scope.tree, markerNode.id, 4096).toString(Charsets.UTF_8) != serialized) {
            throw DocumentsFailure("PRIMARY_MARKER_CONFLICT")
        }
        val verified = primaryHead(scope, id, children(scope.tree, scope.notes.id))
            ?: throw DocumentsFailure("PRIMARY_CHAIN_CONFLICT")
        if (verified.sha256 != OpenNotePrimaryChain.digest(commit)) {
            throw DocumentsFailure("PRIMARY_CHAIN_CONFLICT")
        }
        // Re-open current bytes after publishing the marker; an external
        // writer racing our save must not turn a corrupt file into success.
        val (finalHead, _) = primarySnapshot(
            scope, id, children(scope.tree, scope.notes.id))
        if (finalHead.sha256 != verified.sha256) {
            throw DocumentsFailure("PRIMARY_CHAIN_CONFLICT")
        }
        if (!prefs.edit().putString("primary_note:$id", verified.sha256)
                .remove(pendingKey).commit()) {
            throw DocumentsFailure("STATE_NOT_SAVED")
        }
        return@synchronized mapOf<String, Any?>(
            "state" to "file_primary", "authority" to "file",
            "itemId" to id, "revision" to 1L,
            "commitSha256" to verified.sha256, "unchanged" to (old != null))
    }


    /**
     * Update/archive an existing file-primary note, never an old B05 record.
     * Expected full commit SHA protects against stale UI saves, while immutable
     * per-revision filenames prevent overwriting externally edited Markdown.
     */
    @Synchronized fun updatePrimaryNote(
        itemId: String, expectedRevision: Long, expectedCommitSha256: String,
        updatedAt: Long, title: String, body: String, tags: List<String>,
        archived: Boolean?
    ): Map<String, Any?> = synchronized(primaryNoteLock) {
        val id = ContentContract.uuid(itemId)
        if (tags.size > ContentContract.MAX_TAGS) throw DocumentsFailure("INVALID_TAGS")
        val validated = try {
            ContentContract.validate(ContentDraft(
                kind = ContentKind.NOTE, title = title, body = body,
                bodyState = BodyState.USER_AUTHORED,
                coverage = BodyCoverage.FULL, tags = tags,
                bodyFormat = "markdown"
            ))
        } catch (e: ContentRejected) { throw DocumentsFailure(e.code) }
        val scope = access(true)
        val directory = children(scope.tree, scope.notes.id)
        val (head, note) = primarySnapshot(scope, id, directory)
        val desiredTags = validated.tags.map { it.display }
        // Repeating the exact request after an uncertain commit is safe: the
        // new head must directly reference the caller's old full commit SHA.
        if (head.record.noteRevision == expectedRevision + 1 &&
            head.record.parentSha256 == expectedCommitSha256 &&
            note.metadata["updatedAt"] == updatedAt &&
            note.title == validated.title && note.body == validated.body &&
            (note.metadata["tags"] as? List<*>) == desiredTags &&
            (archived == null ||
                (note.metadata["archivedAt"] != null) == archived)) {
            val pendingKey = "primary_note_pending:$id"
            val pending = prefs.getString(pendingKey, null)
            if (pending != null && pending != OpenNotePrimaryChain.encode(head.record)) {
                throw DocumentsFailure("PRIMARY_PENDING_CONFLICT")
            }
            if (!prefs.edit().putString("primary_note:$id", head.sha256)
                    .remove(pendingKey).commit()) {
                throw DocumentsFailure("STATE_NOT_SAVED")
            }
            return@synchronized mapOf<String, Any?>(
                "state" to "file_primary", "authority" to "file",
                "itemId" to id, "revision" to head.record.noteRevision,
                "commitSha256" to head.sha256, "unchanged" to true)
        }
        if (expectedRevision != head.record.noteRevision ||
            expectedCommitSha256 != head.sha256) {
            throw DocumentsFailure("PRIMARY_REVISION_CONFLICT")
        }
        val oldTime = note.metadata["updatedAt"] as? Long
            ?: throw DocumentsFailure("INVALID_PORTABLE_NOTE")
        if (updatedAt <= oldTime) throw DocumentsFailure("INVALID_UPDATED_TIME")
        val nowArchived = note.metadata["archivedAt"] != null
        val nextArchived = archived ?: nowArchived
        if (note.title == validated.title &&
            note.body == validated.body &&
            (note.metadata["tags"] as? List<*>) == desiredTags &&
            nextArchived == nowArchived) {
            return@synchronized mapOf<String, Any?>(
                "state" to "file_primary", "authority" to "file",
                "itemId" to id, "revision" to head.record.noteRevision,
                "commitSha256" to head.sha256, "unchanged" to true)
        }
        val metadata = note.metadata.toMutableMap()
        metadata["updatedAt"] = updatedAt
        metadata["tags"] = desiredTags
        if (archived != null) {
            metadata["archivedAt"] = if (archived) updatedAt else null
        }
        val markdown = try {
            OpenNoteMarkdown.renderV2(id, expectedRevision + 1,
                validated.title, validated.body, metadata)
        } catch (_: Exception) { throw DocumentsFailure("INVALID_METADATA") }
        val bytes = bytes(markdown, maxPortableBytes)
        val digest = sha(bytes)
        val next = try {
            OpenNotePrimaryChain.next(id, head, digest, validated.bodyHash)
        } catch (_: IllegalArgumentException) {
            throw DocumentsFailure("PRIMARY_HISTORY_LIMIT")
        }
        val serialized = OpenNotePrimaryChain.encode(next)
        val pendingKey = "primary_note_pending:$id"
        val pending = prefs.getString(pendingKey, null)
        if (pending != null && pending != serialized) {
            throw DocumentsFailure("PRIMARY_PENDING_CONFLICT")
        }
        if (pending == null && !prefs.edit().putString(pendingKey, serialized).commit()) {
            throw DocumentsFailure("STATE_NOT_SAVED")
        }
        val old = child(scope.tree, scope.notes.id, next.markdownName)
        val file = old ?: createFile(scope.tree, scope.notes, next.markdownName)
        if (old == null) {
            try {
                resolver.openOutputStream(documentUri(scope.tree, file.id), "wt")?.use {
                    it.write(bytes)
                    it.flush()
                } ?: throw DocumentsFailure("PROVIDER_UNAVAILABLE")
            } catch (e: DocumentsFailure) { throw e }
            catch (_: SecurityException) { throw DocumentsFailure("PERMISSION_REVOKED") }
            catch (_: Exception) { throw DocumentsFailure("WRITE_UNCERTAIN") }
        }
        if (!read(scope.tree, file.id, maxPortableBytes).contentEquals(bytes)) {
            throw DocumentsFailure("PRIMARY_FILE_CONFLICT")
        }
        val name = OpenNotePrimaryChain.markerName(next)
        val existingMarker = child(scope.tree, scope.notes.id, name)
        val marker = existingMarker ?: createFile(scope.tree, scope.notes, name)
        if (existingMarker == null) {
            try {
                resolver.openOutputStream(documentUri(scope.tree, marker.id), "wt")?.use {
                    it.write(serialized.toByteArray(Charsets.UTF_8))
                    it.flush()
                } ?: throw DocumentsFailure("PROVIDER_UNAVAILABLE")
            } catch (e: DocumentsFailure) { throw e }
            catch (_: SecurityException) { throw DocumentsFailure("PERMISSION_REVOKED") }
            catch (_: Exception) { throw DocumentsFailure("WRITE_UNCERTAIN") }
        }
        if (read(scope.tree, marker.id, 4096).toString(Charsets.UTF_8) != serialized) {
            throw DocumentsFailure("PRIMARY_MARKER_CONFLICT")
        }
        val verified = primaryHead(scope, id, children(scope.tree, scope.notes.id))
            ?: throw DocumentsFailure("PRIMARY_CHAIN_CONFLICT")
        if (verified.sha256 != OpenNotePrimaryChain.digest(next)) {
            throw DocumentsFailure("PRIMARY_CHAIN_CONFLICT")
        }
        val (finalHead, _) = primarySnapshot(
            scope, id, children(scope.tree, scope.notes.id))
        if (finalHead.sha256 != verified.sha256) {
            throw DocumentsFailure("PRIMARY_CHAIN_CONFLICT")
        }
        if (!prefs.edit().putString("primary_note:$id", verified.sha256)
                .remove(pendingKey).commit()) {
            throw DocumentsFailure("STATE_NOT_SAVED")
        }
        return@synchronized mapOf<String, Any?>(
            "state" to "file_primary", "authority" to "file",
            "itemId" to id, "revision" to verified.record.noteRevision,
            "commitSha256" to verified.sha256, "unchanged" to (old != null))
    }
}
