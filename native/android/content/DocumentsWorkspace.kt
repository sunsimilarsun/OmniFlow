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
        if (prefs.getString("treeUri", null) == null) {
            return mapOf("state" to "unconfigured", "exportedCount" to count, "pendingCount" to pending, "migrationCandidates" to migration,
                "migrationPending" to migrationPending,
                "candidateCommitPending" to commitPending)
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
                "candidateCommitPending" to commitPending)
        } catch (e: DocumentsFailure) {
            mapOf("state" to e.code.lowercase(Locale.ROOT),
                "exportedCount" to count, "pendingCount" to pending, "migrationCandidates" to migration,
                "migrationPending" to migrationPending,
                "candidateCommitPending" to commitPending)
        } catch (_: Exception) {
            mapOf("state" to "provider_unavailable",
                "exportedCount" to count, "pendingCount" to pending, "migrationCandidates" to migration,
                "migrationPending" to migrationPending,
                "candidateCommitPending" to commitPending)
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
                it.startsWith("external_snapshot_pending:") ||
                it.startsWith("workspace_pending:") ||
                it.startsWith("workspace_publish_pending:") ||
                it.startsWith("workspace_seen:") }) {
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
        if (priorSnapshots.size >= 16 &&
            priorSnapshots.none { it.name == name }) {
            throw DocumentsFailure("SNAPSHOT_HISTORY_LIMIT")
        }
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
    @Synchronized fun inspectExternalNoteSnapshots(itemId: String): Map<String, Any?> {
        val id = ContentContract.uuid(itemId)
        val scope = access(false)
        val directory = children(scope.tree, scope.notes.id)
        val prefix = OpenStableFileRecoveryPolicy.snapshotPrefix(id)
        val found = directory.filter { it.name.startsWith(prefix) }
            .sortedBy { it.name }
        val pendingRaw = prefs.getString("external_snapshot_pending:$id", null)
        if (found.size > 16) {
            return mapOf("state" to "partial", "authority" to "none",
                "itemId" to id, "snapshotCount" to found.size,
                "pendingRecovery" to (pendingRaw != null), "truncated" to true)
        }
        val mismatchedName = found.any {
            OpenStableFileRecoveryPolicy.snapshotHash(id, it.name) == null
        }
        val duplicate = found.map { it.name.lowercase(Locale.ROOT) }.toSet().size != found.size
        val entries = if (mismatchedName || duplicate) emptyList<Map<String, Any?>>()
            else found.map { file ->
                val expected = OpenStableFileRecoveryPolicy.snapshotHash(id, file.name)
                    ?: throw DocumentsFailure("SNAPSHOT_NAME_CONFLICT")
                val actual = sha(read(scope.tree, file.id))
                mapOf<String, Any?>("name" to file.name,
                    "expectedSha256" to expected, "observedSha256" to actual,
                    "state" to if (actual == expected) "verified_snapshot"
                        else "conflict")
            }
        val pendingName = if (pendingRaw == null) null else try {
            JSONObject(pendingRaw).getString("snapshotName")
        } catch (_: Exception) { "" }
        val corruptPending = pendingRaw != null &&
            (pendingName.isNullOrBlank() ||
                OpenStableFileRecoveryPolicy.snapshotHash(id, pendingName) == null)
        val pendingMissing = pendingName != null && !corruptPending &&
            found.none { it.name == pendingName }
        val invalid = mismatchedName || duplicate || corruptPending ||
            entries.any { it["state"] == "conflict" }
        val state = when {
            invalid -> "conflict"
            pendingMissing -> "pending_missing"
            pendingRaw != null -> "pending_recovery"
            found.isEmpty() -> "no_snapshots"
            else -> "snapshots_only"
        }
        return mapOf<String, Any?>(
            "state" to state, "itemId" to id, "authority" to "none",
            "snapshotCount" to found.size, "truncated" to false,
            "pendingRecovery" to (pendingRaw != null),
            "snapshots" to entries
        )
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
            "contractVersion" to WorkspaceRecoveryContractV1.CONTRACT_VERSION,
            "historyEpochFormat" to "omniflow.workspace-epoch-seal.v1",
            "maxEpochs" to WorkspaceHistoryEpoch.MAX_EPOCHS,
            "headsPerEpoch" to WorkspaceHistoryEpoch.SEGMENT_SIZE,
            "recoveryActions" to listOf("INSPECT", "PRESERVE_COPY",
                "ACK_VERIFIED_PENDING", "SEAL_FULL_EPOCH", "AUDIT_SEALED_EPOCH"),
            "authorityActivationSupported" to false,
            "state" to if (!grant.isWritePermission) "read_only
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

    private data class WorkspaceEpochView(
        val activeDirectory: Node,
        val activeEpoch: Int,
        val head: WorkspaceFileLedger.Head?,
        val headDirectory: Node?,
        val previousSealSha256: String?
    )

    private fun workspaceMarkerRecords(
        tree: Uri, folder: Node
    ): List<WorkspaceFileLedger.FileRecord> {
        val markers = children(tree, folder.id).filter {
            WorkspaceFileLedger.isPossibleMarker(it.name)
        }
        if (markers.size > WorkspaceFileLedger.MAX_VERSIONS)
            throw DocumentsFailure("HISTORY_LIMIT")
        return markers.map { node ->
            val raw = read(tree, node.id, 4096)
            val text = try {
                Charsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(raw)).toString()
            } catch (_: Exception) { throw DocumentsFailure("HEAD_CHAIN_CONFLICT") }
            WorkspaceFileLedger.FileRecord(node.name, text)
        }
    }

    private fun workspaceReadCanonicalEpochFile(
        tree: Uri, directory: Node, name: String
    ): String {
        val node = child(tree, directory.id, name)
            ?: throw DocumentsFailure("EPOCH_INCOMPLETE")
        val raw = read(tree, node.id, 4096)
        return try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(raw)).toString()
        } catch (_: Exception) { throw DocumentsFailure("INVALID_EPOCH_RECORD") }
    }

    private fun workspaceEpochView(
        tree: Uri, directory: Node, target: WorkspaceFileLedger.Target,
        allowMissingFinalAnchorForConfirmedRetry: Boolean = false
    ): WorkspaceEpochView {
        var active = directory
        var epoch = 1
        var head = try {
            WorkspaceFileLedger.resolve(target, workspaceMarkerRecords(tree, directory))
        } catch (_: IllegalArgumentException) {
            throw DocumentsFailure("HEAD_CHAIN_CONFLICT")
        }
        var headDirectory: Node? = if (head == null) null else directory
        var previousSeal: String? = null
        val epochs = child(tree, directory.id, WorkspaceHistoryEpoch.EPOCHS_FOLDER)
        if (epochs != null) {
            if (epochs.mime != DocumentsContract.Document.MIME_TYPE_DIR)
                throw DocumentsFailure("EPOCH_FOLDER_CONFLICT")
            val listed = children(tree, epochs.id)
            val numbers = listed.map { WorkspaceHistoryEpoch.parseFolder(it.name)
                ?: throw DocumentsFailure("UNKNOWN_EPOCH_ARTIFACT") }
            if (numbers.distinct().size != numbers.size ||
                numbers.sorted() != (2..(numbers.maxOrNull() ?: 1)).toList())
                throw DocumentsFailure("EPOCH_GAP_OR_DUPLICATE")
            for (nextEpoch in numbers.sorted()) {
                val priorHead = head ?: throw DocumentsFailure("EPOCH_INCOMPLETE")
                val oldMarkers = workspaceMarkerRecords(tree, active)
                val oldStages = children(tree, active.id).filter {
                    WorkspaceFileLedger.isStageFile(it.name)
                }.map { it.name }
                val seal = try {
                    WorkspaceHistoryEpoch.decodeSeal(
                        workspaceReadCanonicalEpochFile(tree, active,
                            WorkspaceHistoryEpoch.SEAL_NAME))
                } catch (_: Exception) { throw DocumentsFailure("INVALID_EPOCH_SEAL") }
                val valid = try {
                    seal.epoch == epoch &&
                        seal.endHeadSha256 == priorHead.sha256 &&
                        WorkspaceHistoryEpoch.verifySeal(
                            target, seal, oldMarkers, oldStages, previousSeal)
                } catch (_: Exception) { false }
                if (!valid) throw DocumentsFailure("EPOCH_SEAL_CONFLICT")
                val nextFolder = child(tree, epochs.id,
                    WorkspaceHistoryEpoch.folderName(nextEpoch))
                    ?: throw DocumentsFailure("EPOCH_INCOMPLETE")
                if (nextFolder.mime != DocumentsContract.Document.MIME_TYPE_DIR)
                    throw DocumentsFailure("EPOCH_FOLDER_CONFLICT")
                if (allowMissingFinalAnchorForConfirmedRetry &&
                    nextEpoch == numbers.maxOrNull() &&
                    child(tree, nextFolder.id, WorkspaceHistoryEpoch.ANCHOR_NAME) == null &&
                    children(tree, nextFolder.id).isEmpty()) {
                    // Rollover crashed after creating the empty next directory.
                    // User-confirmed archive retry may create its missing anchor;
                    // ordinary readers STILL fail closed on this incomplete epoch.
                    return WorkspaceEpochView(active, epoch, head,
                        headDirectory, previousSeal)
                }
                val anchor = try {
                    WorkspaceHistoryEpoch.decodeAnchor(
                        workspaceReadCanonicalEpochFile(tree, nextFolder,
                            WorkspaceHistoryEpoch.ANCHOR_NAME))
                } catch (_: Exception) { throw DocumentsFailure("EPOCH_ANCHOR_CONFLICT") }
                if (anchor != WorkspaceHistoryEpoch.anchor(target, seal))
                    throw DocumentsFailure("EPOCH_ANCHOR_CONFLICT")
                val records = workspaceMarkerRecords(tree, nextFolder)
                head = try { WorkspaceFileLedger.resolve(target, records, priorHead) }
                    catch (_: IllegalArgumentException) {
                        throw DocumentsFailure("HEAD_CHAIN_CONFLICT")
                    }
                if (records.isNotEmpty()) headDirectory = nextFolder
                active = nextFolder
                epoch = nextEpoch
                previousSeal = WorkspaceHistoryEpoch.sealHash(seal)
            }
        }
        return WorkspaceEpochView(active, epoch, head, headDirectory, previousSeal)
    }

    private fun workspaceHead(
        tree: Uri, directory: Node?, target: WorkspaceFileLedger.Target
    ): WorkspaceFileLedger.Head? =
        if (directory == null) null else workspaceEpochView(tree, directory, target).head

    private fun workspaceHeadStageBytes(
        tree: Uri, directory: Node, head: WorkspaceFileLedger.Head
    ): ByteArray {
        val stages = children(tree, directory.id).filter {
            it.name == head.entry.stageName
        }
        if (stages.size != 1) throw DocumentsFailure("STAGE_MISSING_OR_AMBIGUOUS")
        val bytes = read(tree, stages.single().id, WorkspaceFileLedger.MAX_BYTES)
        if (sha(bytes) != head.entry.contentSha256)
            throw DocumentsFailure("STAGE_CHANGED")
        return bytes
    }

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
        val rootDirectory = workspaceLedgerFolder(tree, root, target, true)
            ?: throw DocumentsFailure("LEDGER_UNAVAILABLE")
        val epochView = workspaceEpochView(tree, rootDirectory, target)
        val directory = epochView.activeDirectory
        if (epochView.head != null &&
            epochView.head.entry.generation ==
                epochView.activeEpoch.toLong() * WorkspaceHistoryEpoch.SEGMENT_SIZE &&
            epochView.head.entry.sourceRevision < target.sourceRevision)
            throw DocumentsFailure("ARCHIVE_REQUIRED")
        if (epochView.head != null &&
            target.sourceRevision < epochView.head.entry.sourceRevision)
            throw DocumentsFailure("STALE_SOURCE_REVISION")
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
        return@synchronized WorkspaceFileLedger.receipt(target, "staged", digest, null) +
            mapOf("state" to "staged", "stageName" to name,
                "unchanged" to (old != null), "pendingRecovery" to true)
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
        try { target.validate(); WorkspaceFileLedger.stageName(target, contentSha256) }
        catch (_: IllegalArgumentException) { throw DocumentsFailure("INVALID_TARGET") }
        if (expectedParentSha256 != null &&
            !Regex("[0-9a-f]{64}").matches(expectedParentSha256))
            throw DocumentsFailure("INVALID_PARENT")
        val (tree, root) = workspaceRoot(true)
        val rootDirectory = workspaceLedgerFolder(tree, root, target, false)
            ?: throw DocumentsFailure("STAGE_MISSING")
        val epochView = workspaceEpochView(tree, rootDirectory, target)
        val directory = epochView.activeDirectory
        val before = epochView.head
        if (before != null &&
            before.entry.generation ==
                epochView.activeEpoch.toLong() * WorkspaceHistoryEpoch.SEGMENT_SIZE &&
            before.entry.sourceRevision < target.sourceRevision)
            throw DocumentsFailure("ARCHIVE_REQUIRED")
        val data = if (before != null &&
            before.entry.sourceRevision == target.sourceRevision &&
            epochView.headDirectory != null &&
            epochView.headDirectory.id != directory.id)
            workspaceHeadStageBytes(tree, epochView.headDirectory, before)
        else workspaceStageBytes(tree, directory, target, contentSha256)
        val stageIntent = listOf(target.module, target.idHash, target.logicalPath,
            target.sourceRevision.toString(), target.sourceHash,
            target.formatVersion, contentSha256).joinToString("|")
        val pendingStage = prefs.getString(workspacePendingKey(target), null)
        if (pendingStage != null && pendingStage != stageIntent)
            throw DocumentsFailure("PENDING_RECOVERY")
        val existingStableParent = workspaceStableParent(tree, root, target, false)
        val leaf = target.logicalPath.substringAfterLast("/")
        val initialStable = existingStableParent?.let { child(tree, it.id, leaf) }
        if (before != null && before.entry.sourceRevision == target.sourceRevision) {
            if (before.entry.sourceHash != target.sourceHash ||
                before.entry.contentSha256 != contentSha256 ||
                before.entry.formatVersion != target.formatVersion ||
                before.entry.parentCommitSha256 != expectedParentSha256)
                throw DocumentsFailure("HEAD_REVISION_CONFLICT")
            if (initialStable == null ||
                sha(read(tree, initialStable.id, WorkspaceFileLedger.MAX_BYTES)) != contentSha256)
                throw DocumentsFailure("STABLE_CHANGED_CONFLICT")
            val originalDirectory = epochView.headDirectory
                ?: throw DocumentsFailure("STAGE_MISSING")
            if (!workspaceHeadStageBytes(tree, originalDirectory, before)
                .contentEquals(data)) throw DocumentsFailure("STAGE_CHANGED")
            if (!prefs.edit().putBoolean(workspaceSeenKey(target), true)
                    .remove(workspacePendingKey(target))
                    .remove(workspacePublishKey(target)).commit())
                throw DocumentsFailure("STATE_NOT_SAVED")
            return@synchronized WorkspaceFileLedger.receipt(target, "staged",
                contentSha256, before) + mapOf("state" to "observed_head",
                "unchanged" to true)
        }
        if (before?.sha256 != expectedParentSha256)
            throw DocumentsFailure("STALE_HEAD")
        val next = try { WorkspaceFileLedger.next(target, before, contentSha256) }
            catch (_: IllegalArgumentException) { throw DocumentsFailure("STALE_HEAD") }
        val serialized = WorkspaceFileLedger.encode(next)
        val pendingKey = workspacePublishKey(target)
        val priorIntent = prefs.getString(pendingKey, null)
        if (priorIntent != null && priorIntent != serialized)
            throw DocumentsFailure("HEAD_PENDING_CONFLICT")
        // Never adopt arbitrary existing stable content when there is no
        // previous portable head / matching durable app publication intent.
        if (before == null && initialStable != null && priorIntent == null)
            throw DocumentsFailure("UNTRACKED_STABLE_FILE")
        if (before != null && initialStable == null)
            throw DocumentsFailure("STABLE_MISSING")
        if (priorIntent == null &&
            !prefs.edit().putString(pendingKey, serialized).commit())
            throw DocumentsFailure("STATE_NOT_SAVED")
        val stable = if (initialStable == null) {
            if (before != null) throw DocumentsFailure("STABLE_MISSING")
            val parent = workspaceStableParent(tree, root, target, true)
                ?: throw DocumentsFailure("STABLE_DIRECTORY_MISSING")
            // Creation is only attempted when the expected name is absent.
            val found = child(tree, parent.id, leaf)
            if (found != null) throw DocumentsFailure("UNTRACKED_STABLE_FILE")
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
            if (checked.id != created.id) throw DocumentsFailure("STABLE_CHANGED_CONFLICT")
            checked
        } else initialStable
        if (sha(read(tree, stable.id, WorkspaceFileLedger.MAX_BYTES)) != contentSha256)
            throw DocumentsFailure("STABLE_CHANGED_CONFLICT")
        val markerName = WorkspaceFileLedger.headName(next)
        val existingMarker = child(tree, directory.id, markerName)
        val marker = existingMarker ?: createFile(tree, directory, markerName)
        if (existingMarker == null) {
            if (read(tree, marker.id, 4096).isNotEmpty())
                throw DocumentsFailure("UNSAFE_CREATE_COLLISION")
            try {
                resolver.openOutputStream(documentUri(tree, marker.id), "wt")?.use {
                    it.write(serialized.toByteArray(Charsets.UTF_8))
                    it.flush()
                } ?: throw DocumentsFailure("PROVIDER_UNAVAILABLE")
            } catch (e: DocumentsFailure) { throw e }
            catch (_: SecurityException) { throw DocumentsFailure("PERMISSION_REVOKED") }
            catch (_: Exception) { throw DocumentsFailure("WRITE_UNCERTAIN") }
        }
        if (!read(tree, marker.id, 4096)
            .contentEquals(serialized.toByteArray(Charsets.UTF_8)))
            throw DocumentsFailure("HEAD_MARKER_CONFLICT")
        val confirmedHead = workspaceHead(tree, rootDirectory, target)
            ?: throw DocumentsFailure("HEAD_MISSING")
        if (confirmedHead.sha256 != WorkspaceFileLedger.headSha256(next))
            throw DocumentsFailure("HEAD_CHAIN_CONFLICT")
        if (sha(read(tree, stable.id, WorkspaceFileLedger.MAX_BYTES)) != contentSha256)
            throw DocumentsFailure("STABLE_CHANGED_DURING_COMMIT")
        if (sha(workspaceStageBytes(tree, directory, target, contentSha256))
            != contentSha256) throw DocumentsFailure("STAGE_CHANGED")
        if (!prefs.edit().putBoolean(workspaceSeenKey(target), true)
                .remove(workspacePendingKey(target))
                .remove(pendingKey).commit()) throw DocumentsFailure("STATE_NOT_SAVED")
        return@synchronized WorkspaceFileLedger.receipt(target, "staged",
            contentSha256, confirmedHead) + mapOf(
                "state" to "observed_head", "unchanged" to (existingMarker != null))
    }

    /**
     * Explicit, non-destructive 256-head epoch rollover.
     * Every original stage and head stays in its old folder; seals/anchors
     * are new, create-only SAF documents. A failed half-rollover is retryable
     * after inspection, but is NEVER interpreted as successful cutover.
     */
    @Synchronized override fun workspaceArchiveHistory(
        target: WorkspaceFileLedger.Target,
        expectedHeadSha256: String, confirmed: Boolean
    ): Map<String, Any?> = synchronized(workspaceLedgerLock) {
        if (!confirmed) throw DocumentsFailure("CONFIRMATION_REQUIRED")
        try { target.validate() } catch (_: Exception) {
            throw DocumentsFailure("INVALID_TARGET")
        }
        if (!Regex("[a-f0-9]{64}").matches(expectedHeadSha256))
            throw DocumentsFailure("INVALID_PARENT")
        val (tree, root) = workspaceRoot(true)
        val rootDirectory = workspaceLedgerFolder(tree, root, target, false)
            ?: throw DocumentsFailure("HISTORY_MISSING")
        val state = workspaceEpochView(tree, rootDirectory, target,
            allowMissingFinalAnchorForConfirmedRetry = true)
        val head = state.head ?: throw DocumentsFailure("HISTORY_MISSING")
        if (state.activeEpoch >= WorkspaceHistoryEpoch.MAX_EPOCHS)
            throw DocumentsFailure("EPOCH_LIMIT")
        if (head.sha256 != expectedHeadSha256)
            throw DocumentsFailure("STALE_HEAD")
        if (state.activeEpoch > 1 &&
            head.entry.generation ==
                (state.activeEpoch - 1L) * WorkspaceHistoryEpoch.SEGMENT_SIZE &&
            workspaceMarkerRecords(tree, state.activeDirectory).isEmpty()) {
            // A fully valid anchor to an empty epoch was already written.
            // Repeating the identical user-confirmed rollover is read-only.
            return@synchronized WorkspaceFileLedger.receipt(target, "staged",
                head.entry.contentSha256, head) + mapOf(
                    "state" to "epoch_archived", "unchanged" to true,
                    "sealedEpoch" to (state.activeEpoch - 1),
                    "activeEpoch" to state.activeEpoch,
                    "immutableOriginalsRetained" to true,
                    "authorityActivated" to false)
        }
        if (head.entry.generation !=
            state.activeEpoch.toLong() * WorkspaceHistoryEpoch.SEGMENT_SIZE)
            throw DocumentsFailure("EPOCH_NOT_FULL")
        if (prefs.contains(workspacePendingKey(target)) ||
            prefs.contains(workspacePublishKey(target)))
            throw DocumentsFailure("PENDING_RECOVERY")
        val parent = workspaceStableParent(tree, root, target, false)
            ?: throw DocumentsFailure("STABLE_MISSING")
        val stable = child(tree, parent.id,
            target.logicalPath.substringAfterLast("/"))
            ?: throw DocumentsFailure("STABLE_MISSING")
        if (sha(read(tree, stable.id, WorkspaceFileLedger.MAX_BYTES)) !=
            head.entry.contentSha256) throw DocumentsFailure("STABLE_CHANGED_CONFLICT")

        val old = state.activeDirectory
        val records = workspaceMarkerRecords(tree, old)
        val all = children(tree, old.id)
        val stages = all.filter { WorkspaceFileLedger.isStageFile(it.name) }
        val names = stages.map { it.name }
        val seal = try {
            WorkspaceHistoryEpoch.makeSeal(
                target, state.activeEpoch, records, names, state.previousSealSha256)
        } catch (_: Exception) { throw DocumentsFailure("EPOCH_ORPHAN_OR_CONFLICT") }
        // Validate EVERY historical body BEFORE sealing. The filename hash
        // alone is not evidence that an external editor left bytes unchanged.
        for (item in stages) {
            val expected = Regex("data-r[1-9][0-9]*-([a-f0-9]{64})\\.blob")
                .matchEntire(item.name)?.groupValues?.get(1)
                ?: throw DocumentsFailure("STAGE_NAME_CONFLICT")
            if (sha(read(tree, item.id, WorkspaceFileLedger.MAX_BYTES)) != expected)
                throw DocumentsFailure("ARCHIVE_STAGE_CHANGED")
        }
        val sealBytes = WorkspaceHistoryEpoch.encode(seal).toByteArray(Charsets.UTF_8)
        fun createImmutable(parentNode: Node, name: String, bytes: ByteArray) {
            val oldFile = child(tree, parentNode.id, name)
            val candidate = oldFile ?: createFile(tree, parentNode, name)
            if (oldFile == null) {
                if (read(tree, candidate.id, 4096).isNotEmpty())
                    throw DocumentsFailure("UNSAFE_CREATE_COLLISION")
                try {
                    resolver.openOutputStream(documentUri(tree, candidate.id), "wt")
                        ?.use { it.write(bytes); it.flush() }
                        ?: throw DocumentsFailure("PROVIDER_UNAVAILABLE")
                } catch (_: SecurityException) {
                    throw DocumentsFailure("PERMISSION_REVOKED")
                } catch (_: Exception) {
                    throw DocumentsFailure("WRITE_UNCERTAIN")
                }
            }
            if (!read(tree, candidate.id, 4096).contentEquals(bytes))
                throw DocumentsFailure("ARCHIVE_RECORD_CONFLICT")
        }

        createImmutable(old, WorkspaceHistoryEpoch.SEAL_NAME, sealBytes)
        val epochs = folder(tree, rootDirectory, WorkspaceHistoryEpoch.EPOCHS_FOLDER, true)
        val next = folder(tree, epochs,
            WorkspaceHistoryEpoch.folderName(state.activeEpoch + 1), true)
        val anchorRecord = WorkspaceHistoryEpoch.encode(
            WorkspaceHistoryEpoch.anchor(target, seal)).toByteArray(Charsets.UTF_8)
        createImmutable(next, WorkspaceHistoryEpoch.ANCHOR_NAME, anchorRecord)
        val rechecked = workspaceEpochView(tree, rootDirectory, target)
        if (rechecked.activeEpoch != state.activeEpoch + 1 ||
            rechecked.head?.sha256 != head.sha256)
            throw DocumentsFailure("EPOCH_ROLLOVER_CONFLICT")
        if (sha(read(tree, stable.id, WorkspaceFileLedger.MAX_BYTES)) !=
            head.entry.contentSha256)
            throw DocumentsFailure("STABLE_CHANGED_DURING_ARCHIVE")
        if (!prefs.edit().putBoolean(workspaceSeenKey(target), true).commit())
            throw DocumentsFailure("STATE_NOT_SAVED")
        return@synchronized WorkspaceFileLedger.receipt(target, "staged",
            head.entry.contentSha256, head) + mapOf(
                "state" to "epoch_archived", "sealedEpoch" to state.activeEpoch,
                "activeEpoch" to rechecked.activeEpoch,
                "immutableOriginalsRetained" to true,
                "sealedHeadSha256" to head.sha256,
                "archiveSealSha256" to WorkspaceHistoryEpoch.sealHash(seal),
                "providerCasGuaranteed" to false,
                "authorityActivated" to false)
    }

    /**
     * Recovery status always comes from SAF artifacts, NOT the private pending
     * map. Never select highest mtime or silently skip malformed head files.
     */
    @Synchronized override fun workspaceListSnapshot(
        target: WorkspaceFileLedger.Target
    ): Map<String, Any?> {
        try { target.validate() }
        catch (_: IllegalArgumentException) { throw DocumentsFailure("INVALID_TARGET") }
        val (tree, root) = workspaceRoot(false)
        val rootDirectory = workspaceLedgerFolder(tree, root, target, false)
        var epochView: WorkspaceEpochView? = null
        var code: String? = null
        try {
            if (rootDirectory != null)
                epochView = workspaceEpochView(tree, rootDirectory, target)
        } catch (e: DocumentsFailure) { code = e.code }
        val directory = epochView?.activeDirectory ?: rootDirectory
        val files = if (directory == null) emptyList() else children(tree, directory.id)
        val stageNames = files.filter { WorkspaceFileLedger.isStageFile(it.name) }
            .map { it.name }.sorted()
        val markerNames = files.filter { WorkspaceFileLedger.isPossibleMarker(it.name) }
            .map { it.name }.sorted()
        val pending = prefs.contains(workspacePendingKey(target)) ||
            prefs.contains(workspacePublishKey(target))
        val head = epochView?.head
        if (code == null && stageNames.size > WorkspaceFileLedger.MAX_VERSIONS)
            code = "HISTORY_LIMIT"
        if (code == null && stageNames.any {
            !Regex("data-r[1-9][0-9]*-[0-9a-f]{64}\\.blob").matches(it)
        }) code = "STAGE_NAME_CONFLICT"
        val markerRecords = if (code == null && directory != null) {
            try { workspaceMarkerRecords(tree, directory) }
            catch (e: DocumentsFailure) {
                code = e.code
                emptyList()
            }
        } else emptyList()
        val referenced = markerRecords.mapNotNull {
            runCatching { WorkspaceFileLedger.decode(it).entry.stageName }.getOrNull()
        }.toSet()
        val orphanStages = stageNames.filter { it !in referenced }
        if (code == null && orphanStages.isNotEmpty() && !pending)
            code = "ORPHAN_STAGE_PRESENT"
        if (code == null && head != null &&
            head.entry.sourceRevision == target.sourceRevision &&
            (head.entry.sourceHash != target.sourceHash ||
                head.entry.formatVersion != target.formatVersion))
            code = "SOURCE_IDENTITY_CONFLICT"

        var stableHash: String? = null
        val parent = workspaceStableParent(tree, root, target, false)
        val stable = parent?.let {
            child(tree, it.id, target.logicalPath.substringAfterLast("/"))
        }
        if (stable != null)
            stableHash = sha(read(tree, stable.id, WorkspaceFileLedger.MAX_BYTES))
        if (code == null && head != null) {
            if (stableHash == null) code = "STABLE_MISSING"
            else if (head.entry.contentSha256 != stableHash)
                code = "STABLE_CHANGED_CONFLICT"
            else {
                try {
                    val headDirectory = epochView?.headDirectory
                        ?: throw DocumentsFailure("STAGE_MISSING")
                    workspaceHeadStageBytes(tree, headDirectory, head)
                } catch (e: DocumentsFailure) { code = e.code }
            }
        } else if (code == null && stable != null) {
            code = "UNTRACKED_STABLE_FILE"
        }
        val state = when {
            code != null -> "conflict"
            pending -> "partial"
            head != null -> "staged"
            stageNames.isNotEmpty() -> "staged"
            else -> "legacy_authority"
        }
        return WorkspaceFileLedger.receipt(target, state,
            stableHash ?: head?.entry?.contentSha256, head, code) +
            mapOf("stableFilePresent" to (stable != null),
                "stableObservedSha256" to stableHash,
                "pendingRecovery" to pending,
                "activeEpoch" to (epochView?.activeEpoch ?: 1),
                "sealedEpochs" to ((epochView?.activeEpoch ?: 1) - 1),
                "historicalFilesRetained" to true,
                "archiveBytesReverified" to false,
                "stageCount" to stageNames.size,
                "headCount" to markerNames.size,
                "orphanStageCount" to orphanStages.size,
                "orphanStageNames" to orphanStages.take(32),
                "stageNames" to stageNames.take(32),
                "headNames" to markerNames.take(32),
                "truncated" to (stageNames.size > 32 || markerNames.size > 32),
                "headCurrentSourceRevision" to head?.entry?.sourceRevision,
                "fileObservationMatchesHead" to (head != null &&
                    stableHash == head.entry.contentSha256 && code == null))
    }

    @Synchronized override fun workspaceReconcile(
        target: WorkspaceFileLedger.Target
    ): Map<String, Any?> = try {
        workspaceListSnapshot(target)
    } catch (e: DocumentsFailure) {
        val state = when (e.code) {
            "PERMISSION_REVOKED", "UNCONFIGURED", "READ_ONLY" -> "permission_lost"
            "WORKSPACE_MISSING" -> "missing"
            "DIRECTORY_TOO_LARGE", "HISTORY_LIMIT" -> "partial"
            else -> "conflict"
        }
        WorkspaceFileLedger.receipt(target, state, null, null, e.code)
    } catch (_: SecurityException) {
        WorkspaceFileLedger.receipt(target, "permission_lost", null, null,
            "PERMISSION_REVOKED")
    }

    /** Full explicit SAF re-audit of one completed sealed epoch. No writes. */
    @Synchronized override fun workspaceAuditSealedEpoch(
        target: WorkspaceFileLedger.Target, epoch: Int
    ): Map<String, Any?> {
        try { target.validate() } catch (_: Exception) {
            throw DocumentsFailure("INVALID_TARGET")
        }
        val (tree, root) = workspaceRoot(false)
        val base = workspaceLedgerFolder(tree, root, target, false)
            ?: throw DocumentsFailure("HISTORY_MISSING")
        val view = workspaceEpochView(tree, base, target)
        if (epoch !in 1 until view.activeEpoch)
            throw DocumentsFailure("EPOCH_NOT_SEALED")
        val directory = workspaceRecoveryDirectory(tree, base, epoch)
        val markers = workspaceMarkerRecords(tree, directory)
        val stages = children(tree, directory.id).filter {
            WorkspaceFileLedger.isStageFile(it.name)
        }
        val previousSeal = if (epoch == 1) null else {
            val prior = workspaceRecoveryDirectory(tree, base, epoch - 1)
            val old = try { WorkspaceHistoryEpoch.decodeSeal(
                workspaceReadCanonicalEpochFile(
                    tree, prior, WorkspaceHistoryEpoch.SEAL_NAME))
            } catch (_: Exception) { throw DocumentsFailure("INVALID_EPOCH_SEAL") }
            WorkspaceHistoryEpoch.sealHash(old)
        }
        val seal = try {
            WorkspaceHistoryEpoch.decodeSeal(workspaceReadCanonicalEpochFile(
                tree, directory, WorkspaceHistoryEpoch.SEAL_NAME))
        } catch (_: Exception) { throw DocumentsFailure("INVALID_EPOCH_SEAL") }
        val valid = try {
            seal.epoch == epoch && WorkspaceHistoryEpoch.verifySeal(
                target, seal, markers, stages.map { it.name }, previousSeal)
        } catch (_: Exception) { false }
        if (!valid) throw DocumentsFailure("EPOCH_SEAL_CONFLICT")
        // Observe EVERY original file independently. Never hide a bad one
        // behind a previously generated seal or cached hash manifest.
        for (item in stages) {
            val digest = Regex("data-r[1-9][0-9]*-([a-f0-9]{64})\\.blob")
                .matchEntire(item.name)?.groupValues?.get(1)
                ?: throw DocumentsFailure("STAGE_NAME_CONFLICT")
            if (sha(read(tree, item.id, WorkspaceFileLedger.MAX_BYTES)) != digest)
                throw DocumentsFailure("ARCHIVE_STAGE_CHANGED")
        }
        return mapOf("contractVersion" to WorkspaceRecoveryContractV1.CONTRACT_VERSION,
            "state" to "sealed_epoch_bytes_verified",
            "module" to target.module, "nativeId" to target.nativeId,
            "sealedEpoch" to epoch, "lastGeneration" to seal.endGeneration,
            "lastHeadSha256" to seal.endHeadSha256,
            "archiveSealSha256" to WorkspaceHistoryEpoch.sealHash(seal),
            "verifiedHeadCount" to markers.size,
            "verifiedStageCount" to stages.size,
            "originalsRetained" to true, "archiveBytesReverified" to true,
            "authorityActivated" to false, "providerCasGuaranteed" to false)
    }

    /** Bounded, read-only evidence inventory; still useful with broken heads. */
    private fun workspaceRecoveryDirectory(
        tree: Uri, base: Node, epoch: Int
    ): Node {
        if (epoch !in 1..WorkspaceHistoryEpoch.MAX_EPOCHS)
            throw DocumentsFailure("INVALID_EPOCH")
        if (epoch == 1) return base
        val epochs = child(tree, base.id, WorkspaceHistoryEpoch.EPOCHS_FOLDER)
            ?: throw DocumentsFailure("EPOCH_MISSING")
        val node = child(tree, epochs.id, WorkspaceHistoryEpoch.folderName(epoch))
            ?: throw DocumentsFailure("EPOCH_MISSING")
        if (node.mime != DocumentsContract.Document.MIME_TYPE_DIR)
            throw DocumentsFailure("EPOCH_FOLDER_CONFLICT")
        return node
    }

    @Synchronized override fun workspaceInspectRecovery(
        target: WorkspaceFileLedger.Target, epoch: Int,
        offset: Int
    ): Map<String, Any?> {
        try { target.validate() } catch (_: Exception) {
            throw DocumentsFailure("INVALID_TARGET")
        }
        if (offset < 0 || offset > 2000) throw DocumentsFailure("INVALID_CURSOR")
        val (tree, root) = workspaceRoot(false)
        val base = workspaceLedgerFolder(tree, root, target, false)
            ?: throw DocumentsFailure("LEDGER_UNAVAILABLE")
        val directory = workspaceRecoveryDirectory(tree, base, epoch)
        val contents = children(tree, directory.id)
        val inventory = WorkspaceRecoveryContractV1.inventoryHash(
            contents.map { it.name to it.id })
        val headNames = contents.filter { WorkspaceFileLedger.isPossibleMarker(it.name) }
        val records = headNames.mapNotNull { file ->
            val payload = try { read(tree, file.id, 4096).toString(Charsets.UTF_8) }
                catch (_: Exception) { return@mapNotNull null }
            runCatching { WorkspaceFileLedger.decode(
                WorkspaceFileLedger.FileRecord(file.name, payload)) }.getOrNull()
        }
        val referenced = records.map { it.entry.stageName }.toSet()
        val possibleStages = contents.filter { WorkspaceFileLedger.isStageFile(it.name) }
        val issues = ArrayList<Map<String, Any?>>()
        for (file in possibleStages) {
            if (file.name !in referenced) issues.add(mapOf(
                "kind" to "STAGE_BLOB", "name" to file.name,
                "reason" to "ORPHAN_OR_UNCOMMITTED",
                "action" to "PRESERVE_COPY"))
        }
        for (file in headNames) {
            if (records.none { it.fileName == file.name }) issues.add(mapOf(
                "kind" to "HEAD_MARKER", "name" to file.name,
                "reason" to "INVALID_OR_PARTIAL_HEAD",
                "action" to "PRESERVE_COPY"))
        }
        if (records.size != headNames.size ||
            records.map { it.entry.generation }.distinct().size != records.size) {
            issues.add(mapOf(
                "kind" to "HEAD_CHAIN", "name" to "",
                "reason" to "CONFLICTED_HEAD_SET",
                "action" to "INSPECT_ONLY"))
        }
        if (epoch == 1) {
            val stableParent = workspaceStableParent(tree, root, target, false)
            val stable = stableParent?.let {
                child(tree, it.id, target.logicalPath.substringAfterLast("/"))
            }
            if (stable != null) {
                val actual = runCatching {
                    sha(read(tree, stable.id, WorkspaceFileLedger.MAX_BYTES))
                }.getOrNull()
                val tracked = runCatching {
                    workspaceEpochView(tree, base, target).head
                }.getOrNull()
                if (actual != null && tracked?.entry?.contentSha256 != actual) {
                    issues.add(mapOf(
                        "kind" to "STABLE_FILE",
                        "name" to target.logicalPath,
                        "reason" to "EXTERNAL_EDIT_OR_UNTRACKED_STABLE",
                        "action" to "PRESERVE_COPY",
                        "observedSha256" to actual,
                        "canPreserve" to true))
                }
            }
        }
        val baseReported = issues.sortedWith(compareBy({ it["kind"] as? String ?: "" },
            { it["name"] as? String ?: "" }))
        val page = baseReported.drop(offset)
            .take(WorkspaceRecoveryContractV1.INSPECT_PAGE_LIMIT).map { issue ->
                val file = inventory.singleOrNull { it.name == issue["name"] }
                if (file == null) issue
                else {
                    val observed = runCatching {
                        sha(read(tree, file.id, WorkspaceFileLedger.MAX_BYTES))
                    }.getOrNull()
                    issue + mapOf("observedSha256" to observed,
                        "canPreserve" to (observed != null))
                }
            }
        return mapOf("contractVersion" to WorkspaceRecoveryContractV1.CONTRACT_VERSION,
            "module" to target.module, "nativeId" to target.nativeId,
            "logicalPath" to target.logicalPath, "epoch" to epoch,
            "inventorySha256" to inventory,
            "items" to page, "totalIssues" to issues.size,
            "nextOffset" to if (offset + page.size < baseReported.size)
                offset + page.size else null,
            "providerCasGuaranteed" to false,
            "authorityActivated" to false,
            "actionRequiresConfirmation" to true,
            "originalsRetained" to true)
    }

    /**
     * User-confirmed immutable forensic copy. Never moves, truncates or
     * adopts the selected source. The expected SAF inventory AND content
     * digest are rechecked, including after the new copy is created.
     */
    @Synchronized override fun workspacePreserveRecoveryEvidence(
        target: WorkspaceFileLedger.Target, epoch: Int,
        sourceKind: String, sourceName: String?,
        expectedInventorySha256: String, expectedSourceSha256: String,
        confirmed: Boolean
    ): Map<String, Any?> = synchronized(workspaceLedgerLock) {
        if (!confirmed) throw DocumentsFailure("CONFIRMATION_REQUIRED")
        try { target.validate() } catch (_: Exception) {
            throw DocumentsFailure("INVALID_TARGET")
        }
        val kind = try { WorkspaceRecoveryContractV1.SourceKind.valueOf(sourceKind) }
            catch (_: Exception) { throw DocumentsFailure("UNSAFE_RECOVERY_ACTION") }
        if (!WorkspaceRecoveryContractV1.allowedSource(kind, sourceName) ||
            !WorkspaceRecoveryContractV1.validExpectedSha(expectedInventorySha256) ||
            !WorkspaceRecoveryContractV1.validExpectedSha(expectedSourceSha256))
            throw DocumentsFailure("INVALID_RECOVERY_REQUEST")
        val (tree, root) = workspaceRoot(true)
        val base = workspaceLedgerFolder(tree, root, target, false)
            ?: throw DocumentsFailure("LEDGER_UNAVAILABLE")
        val directory = workspaceRecoveryDirectory(tree, base, epoch)
        val inventory = children(tree, directory.id)
        if (WorkspaceRecoveryContractV1.inventoryHash(
            inventory.map { it.name to it.id }) != expectedInventorySha256)
            throw DocumentsFailure("RECOVERY_INVENTORY_STALE")

        val original = when (kind) {
            WorkspaceRecoveryContractV1.SourceKind.STABLE_FILE -> {
                val parent = workspaceStableParent(tree, root, target, false)
                    ?: throw DocumentsFailure("STABLE_MISSING")
                child(tree, parent.id, target.logicalPath.substringAfterLast("/"))
                    ?: throw DocumentsFailure("STABLE_MISSING")
            }
            else -> inventory.singleOrNull { it.name == sourceName }
                ?: throw DocumentsFailure("ORPHAN_NOT_FOUND")
        }
        if (kind == WorkspaceRecoveryContractV1.SourceKind.STAGE_BLOB) {
            val valid = inventory.filter {
                WorkspaceFileLedger.isPossibleMarker(it.name)
            }.mapNotNull { file ->
                runCatching { WorkspaceFileLedger.decode(
                    WorkspaceFileLedger.FileRecord(file.name,
                        read(tree, file.id, 4096).toString(Charsets.UTF_8))
                ) }.getOrNull()
            }.map { it.entry.stageName }
            if (sourceName in valid) throw DocumentsFailure("STAGE_STILL_REFERENCED")
        }
        val raw = read(tree, original.id, WorkspaceFileLedger.MAX_BYTES)
        if (sha(raw) != expectedSourceSha256)
            throw DocumentsFailure("RECOVERY_SOURCE_CHANGED")
        if (kind == WorkspaceRecoveryContractV1.SourceKind.STABLE_FILE) {
            val observed = runCatching { workspaceEpochView(tree, base, target).head }
                .getOrNull()
            if (observed != null && observed.entry.contentSha256 == expectedSourceSha256)
                throw DocumentsFailure("NO_EXTERNAL_CONFLICT")
        }
        val originalName = if (kind ==
            WorkspaceRecoveryContractV1.SourceKind.STABLE_FILE)
            target.logicalPath else requireNotNull(sourceName)
        val fileName = try {
            WorkspaceRecoveryContractV1.evidenceName(kind, originalName,
                expectedSourceSha256)
        } catch (_: Exception) { throw DocumentsFailure("UNSAFE_RECOVERY_ACTION") }
        val evidenceFolder = folder(tree, base, "Recovery", true)
        val old = child(tree, evidenceFolder.id, fileName)
        val saved = old ?: createFile(tree, evidenceFolder, fileName)
        if (old == null) {
            if (read(tree, saved.id, WorkspaceFileLedger.MAX_BYTES).isNotEmpty())
                throw DocumentsFailure("UNSAFE_CREATE_COLLISION")
            try {
                resolver.openOutputStream(documentUri(tree, saved.id), "wt")?.use {
                    it.write(raw); it.flush()
                } ?: throw DocumentsFailure("PROVIDER_UNAVAILABLE")
            } catch (_: SecurityException) {
                throw DocumentsFailure("PERMISSION_REVOKED")
            } catch (_: Exception) { throw DocumentsFailure("WRITE_UNCERTAIN") }
        }
        if (sha(read(tree, saved.id, WorkspaceFileLedger.MAX_BYTES)) !=
            expectedSourceSha256) throw DocumentsFailure("EVIDENCE_COPY_CONFLICT")
        if (sha(read(tree, original.id, WorkspaceFileLedger.MAX_BYTES)) !=
            expectedSourceSha256) throw DocumentsFailure("RECOVERY_SOURCE_CHANGED")
        return@synchronized mapOf(
            "state" to "evidence_preserved", "name" to fileName,
            "logicalEvidenceDirectory" to "Records/" + target.module +
                "/" + target.idHash.take(2) + "/" + target.idHash + "/Recovery",
            "originalRetained" to true, "sha256" to expectedSourceSha256,
            "authorityActivated" to false, "providerCasGuaranteed" to false,
            "unchanged" to (old != null))
    }

    /**
     * Clears ONLY a private interrupted intent whose exact observed HEAD,
     * SOURCE, STAGE and stable file agree. Never changes SAF or old DB bytes.
     */
    @Synchronized override fun workspaceAcknowledgeResolvedPending(
        target: WorkspaceFileLedger.Target,
        expectedHeadSha256: String, confirmed: Boolean
    ): Map<String, Any?> = synchronized(workspaceLedgerLock) {
        if (!confirmed) throw DocumentsFailure("CONFIRMATION_REQUIRED")
        val first = workspaceListSnapshot(target)
        if (!WorkspaceRecoveryContractV1.mayAcknowledgePending(first,
                expectedHeadSha256, target.sourceRevision))
            throw DocumentsFailure("PENDING_NOT_VERIFIED")
        val (tree, root) = workspaceRoot(false)
        val base = workspaceLedgerFolder(tree, root, target, false)
            ?: throw DocumentsFailure("LEDGER_UNAVAILABLE")
        val head = workspaceEpochView(tree, base, target).head
            ?: throw DocumentsFailure("HEAD_MISSING")
        if (head.sha256 != expectedHeadSha256 ||
            head.entry.sourceHash != target.sourceHash ||
            head.entry.sourceRevision != target.sourceRevision)
            throw DocumentsFailure("SOURCE_IDENTITY_CONFLICT")
        val stageIntent = listOf(target.module, target.idHash, target.logicalPath,
            target.sourceRevision.toString(), target.sourceHash,
            target.formatVersion, head.entry.contentSha256).joinToString("|")
        val pendingStage = prefs.getString(workspacePendingKey(target), null)
        val pendingHead = prefs.getString(workspacePublishKey(target), null)
        if (pendingStage != null && pendingStage != stageIntent)
            throw DocumentsFailure("PENDING_NOT_VERIFIED")
        if (pendingHead != null && pendingHead != WorkspaceFileLedger.encode(head.entry))
            throw DocumentsFailure("PENDING_NOT_VERIFIED")
        if (pendingHead == null && pendingStage == null)
            throw DocumentsFailure("PENDING_NOT_VERIFIED")
        val checkedAgain = workspaceListSnapshot(target)
        if (!WorkspaceRecoveryContractV1.mayAcknowledgePending(checkedAgain,
                expectedHeadSha256, target.sourceRevision))
            throw DocumentsFailure("RECOVERY_SOURCE_CHANGED")
        if (!prefs.edit().remove(workspacePendingKey(target))
            .remove(workspacePublishKey(target)).commit())
            throw DocumentsFailure("STATE_NOT_SAVED")
        return@synchronized workspaceListSnapshot(target) +
            mapOf("state" to "pending_acknowledged", "originalsRetained" to true,
                "authorityActivated" to false)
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
        val rootDirectory = workspaceLedgerFolder(tree, root, target, false)
            ?: throw DocumentsFailure("STAGE_MISSING")
        val epoch = workspaceEpochView(tree, rootDirectory, target)
        val head = epoch.head ?: throw DocumentsFailure("HEAD_MISSING")
        val dir = epoch.headDirectory ?: throw DocumentsFailure("STAGE_MISSING")
        if (!workspaceHeadStageBytes(tree, dir, head).contentEquals(bytes))
            throw DocumentsFailure("STAGE_CHANGED")
        return report + mapOf("content" to bytes, "state" to "observed_bytes",
            "authorityState" to "staged", "readBackVerified" to true,
            // Reopening one descriptor is not process-restart proof.
            "independentlyReopened" to false, "writerFrozen" to false,
            "authorityActivated" to false)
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
    private fun createFile(tree: Uri, parent: Node, name: String): Node {
        if (!Regex("[a-zA-Z0-9._-]{1,120}").matches(name) ||
            name.contains("..") || name.startsWith(".")) {
            throw DocumentsFailure("UNSAFE_NAME")
        }
        if (parent.flags and DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE == 0)
            throw DocumentsFailure("READ_ONLY")
        val uri = DocumentsContract.createDocument(resolver,
            documentUri(tree, parent.id), "text/plain", name)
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
}
