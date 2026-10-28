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

    /** On-demand archive chain; old directory and every old blob remain untouched. */
    private data class ArchiveCursor(
        val root: Node, val active: Node?, val segment: Long,
        val sealed: WorkspaceHistoryArchive.SealHead?,
    )
    private fun archiveKey(target: WorkspaceFileLedger.Target) =
        "workspace_archive_pending:" + target.module + ":" + target.idHash

    private fun historyRoot(tree: Uri, base: Node, create: Boolean): Node? {
        val old = child(tree, base.id, "History")
        if (old == null && !create) return null
        return if (old != null) {
            if (old.mime != DocumentsContract.Document.MIME_TYPE_DIR)
                throw DocumentsFailure("ARCHIVE_DIRECTORY_CONFLICT")
            old
        } else folder(tree, base, "History", true)
    }

    private fun archiveBatch(
        tree: Uri, base: Node, segment: Long, create: Boolean
    ): Node? {
        val root = historyRoot(tree, base, create) ?: return null
        val name = WorkspaceHistoryArchive.bucket(segment)
        val old = child(tree, root.id, name)
        if (old == null && !create) return null
        return if (old != null) {
            if (old.mime != DocumentsContract.Document.MIME_TYPE_DIR)
                throw DocumentsFailure("ARCHIVE_DIRECTORY_CONFLICT")
            old
        } else folder(tree, root, name, true)
    }

    private fun archiveSegment(
        tree: Uri, base: Node, segment: Long, create: Boolean
    ): Node? {
        if (segment == 1L) return base
        val parent = archiveBatch(tree, base, segment, create) ?: return null
        val name = WorkspaceHistoryArchive.page(segment)
        val old = child(tree, parent.id, name)
        if (old == null && !create) return null
        return if (old != null) {
            if (old.mime != DocumentsContract.Document.MIME_TYPE_DIR)
                throw DocumentsFailure("ARCHIVE_DIRECTORY_CONFLICT")
            old
        } else folder(tree, parent, name, true)
    }

    private fun archiveSeals(
        tree: Uri, base: Node, target: WorkspaceFileLedger.Target
    ): List<WorkspaceHistoryArchive.FileRecord> {
        val history = historyRoot(tree, base, false) ?: return emptyList()
        val batches = children(tree, history.id)
        if (batches.any { !Regex("b[0-9]{8}").matches(it.name) ||
                it.mime != DocumentsContract.Document.MIME_TYPE_DIR })
            throw DocumentsFailure("ARCHIVE_DIRECTORY_CONFLICT")
        val records = mutableListOf<WorkspaceHistoryArchive.FileRecord>()
        for (batch in batches) {
            val files = children(tree, batch.id)
            for (entry in files) {
                if (entry.name.startsWith("seal-")) {
                    val bytes = read(tree, entry.id, 8192)
                    val text = try {
                        Charsets.UTF_8.newDecoder()
                            .onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT)
                            .decode(ByteBuffer.wrap(bytes)).toString()
                    } catch (_: Exception) { throw DocumentsFailure("ARCHIVE_SEAL_CONFLICT") }
                    val record = WorkspaceHistoryArchive.FileRecord(entry.name, text)
                    val parsed = try { WorkspaceHistoryArchive.decode(record) }
                        catch (_: Exception) { throw DocumentsFailure("ARCHIVE_SEAL_CONFLICT") }
                    if (WorkspaceHistoryArchive.bucket(parsed.seal.segment) != batch.name)
                        throw DocumentsFailure("ARCHIVE_LOCATION_CONFLICT")
                    records += record
                } else if (entry.name.startsWith("p")) {
                    if (!Regex("p[0-9]{8}").matches(entry.name) ||
                        entry.mime != DocumentsContract.Document.MIME_TYPE_DIR)
                        throw DocumentsFailure("ARCHIVE_DIRECTORY_CONFLICT")
                } else throw DocumentsFailure("ARCHIVE_DIRECTORY_CONFLICT")
            }
        }
        return records
    }

    private fun archiveCursor(
        tree: Uri, root: Node, target: WorkspaceFileLedger.Target,
        create: Boolean
    ): ArchiveCursor {
        val base = workspaceLedgerFolder(tree, root, target, create)
            ?: throw DocumentsFailure("LEDGER_UNAVAILABLE")
        val seals = archiveSeals(tree, base, target)
        val last = try { WorkspaceHistoryArchive.resolve(target, seals) }
            catch (_: Exception) { throw DocumentsFailure("ARCHIVE_CHAIN_CONFLICT") }
        val segment = WorkspaceHistoryArchive.nextSegment(last)
        // An unexpected future page without its parent seal is recoverable
        // evidence, not permission to silently skip a broken chain.
        val history = historyRoot(tree, base, false)
        if (history != null) {
            for (batch in children(tree, history.id)) {
                for (entry in children(tree, batch.id)) {
                    if (entry.name.matches(Regex("p[0-9]{8}"))) {
                        val index = entry.name.drop(1).toLongOrNull()
                            ?: throw DocumentsFailure("ARCHIVE_LOCATION_CONFLICT")
                        if (index > segment || index < 2 ||
                            WorkspaceHistoryArchive.bucket(index) != batch.name)
                            throw DocumentsFailure("UNSEALED_ARCHIVE_PAGE")
                    }
                }
            }
        }
        return ArchiveCursor(base, archiveSegment(tree, base, segment, create),
            segment, last)
    }

    private fun activeStageFolder(
        tree: Uri, root: Node, target: WorkspaceFileLedger.Target,
        create: Boolean
    ): ArchiveCursor = archiveCursor(tree, root, target, create)

    private fun workspaceHead(
        tree: Uri, directory: Node?, target: WorkspaceFileLedger.Target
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
        return try { WorkspaceFileLedger.resolve(target, records) }
            catch (_: IllegalArgumentException) { throw DocumentsFailure("HEAD_CHAIN_CONFLICT") }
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

    /** Read-only active segment and archive anchors; no primary-file claim. */
    @Synchronized override fun workspaceArchiveInventory(
        target: WorkspaceFileLedger.Target
    ): Map<String, Any?> = synchronized(workspaceLedgerLock) {
        target.validate()
        val (tree, root) = workspaceRoot(false)
        val base = workspaceLedgerFolder(tree, root, target, false)
            ?: return@synchronized mapOf("state" to "no_history",
                "authorityState" to "legacy_authority", "nextSegment" to 1L)
        val cursor = archiveCursor(tree, root, target, false)
        val active = cursor.active?.let { children(tree, it.id) } ?: emptyList()
        return@synchronized mapOf(
            "state" to if (prefs.contains(archiveKey(target))) "archive_pending"
                else "history_available",
            "authorityState" to "legacy_authority",
            "sealedSegments" to (cursor.sealed?.seal?.segment ?: 0L),
            "lastArchivedGeneration" to
                ((cursor.sealed?.seal?.segment ?: 0L) * WorkspaceFileLedger.MAX_VERSIONS),
            "nextSegment" to cursor.segment,
            "unsealedHeadCount" to active.count { WorkspaceFileLedger.isPossibleMarker(it.name) },
            "unsealedStageCount" to active.count { WorkspaceFileLedger.isStageFile(it.name) },
            "lastSealedHeadSha256" to cursor.sealed?.lastHead?.sha256,
            "lastSealSha256" to cursor.sealed?.sha256,
            "archivePendingRecovery" to prefs.contains(archiveKey(target)),
            "filesPreserved" to true, "providerCasGuaranteed" to false)
    }

    /**
     * Explicit verified seal. All 256 marker and staged source files are
     * checked before append; old files and the stable user file are retained.
     */
    @Synchronized override fun workspaceSealHistorySegment(
        target: WorkspaceFileLedger.Target, expectedHeadSha256: String,
        confirmed: Boolean
    ): Map<String, Any?> = synchronized(workspaceLedgerLock) {
        if (!confirmed) throw DocumentsFailure("CONFIRMATION_REQUIRED")
        try { target.validate() }
        catch (_: IllegalArgumentException) { throw DocumentsFailure("INVALID_TARGET") }
        if (!Regex("[0-9a-f]{64}").matches(expectedHeadSha256))
            throw DocumentsFailure("INVALID_EXPECTED_HASH")
        val (tree, root) = workspaceRoot(true)
        val cursor = archiveCursor(tree, root, target, false)
        // Retry after a crash between verified seal append and pending-key clear.
        val lastSeal = cursor.sealed
        if (lastSeal != null && lastSeal.lastHead.sha256 == expectedHeadSha256 &&
            lastSeal.lastHead.entry.sourceRevision == target.sourceRevision &&
            lastSeal.lastHead.entry.sourceHash == target.sourceHash &&
            lastSeal.lastHead.entry.formatVersion == target.formatVersion) {
            val key = archiveKey(target)
            val expectedIntent = listOf(lastSeal.seal.segment.toString(),
                lastSeal.fileName, lastSeal.sha256).joinToString("|")
            val previousIntent = prefs.getString(key, null)
            if (previousIntent != null && previousIntent != expectedIntent)
                throw DocumentsFailure("ARCHIVE_PENDING_CONFLICT")
            val stableParent = workspaceStableParent(tree, root, target, false)
                ?: throw DocumentsFailure("STABLE_MISSING")
            val stableFile = child(tree, stableParent.id,
                target.logicalPath.substringAfterLast("/"))
                ?: throw DocumentsFailure("STABLE_MISSING")
            if (sha(read(tree, stableFile.id, WorkspaceFileLedger.MAX_BYTES)) !=
                lastSeal.lastHead.entry.contentSha256)
                throw DocumentsFailure("STABLE_CHANGED_CONFLICT")
            if (previousIntent != null && !prefs.edit().remove(key).commit())
                throw DocumentsFailure("STATE_NOT_SAVED")
            return@synchronized mapOf(
                "state" to if (previousIntent == null) "already_archived"
                    else "archive_pending_recovered",
                "authorityState" to "legacy_authority",
                "segment" to lastSeal.seal.segment,
                "sealSha256" to lastSeal.sha256,
                "lastHeadSha256" to lastSeal.lastHead.sha256,
                "oldFilesPreserved" to true, "deletedFileCount" to 0,
                "providerCasGuaranteed" to false, "filePrimary" to false)
        }
        val dir = cursor.active ?: throw DocumentsFailure("ARCHIVE_SEGMENT_MISSING")
        if (prefs.contains(workspacePendingKey(target)) ||
            prefs.contains(workspacePublishKey(target)) ||
            prefs.all.keys.any { it.startsWith(
                "workspace_orphan_pending:" + target.module + ":" + target.idHash + ":"
            ) }) throw DocumentsFailure("PENDING_RECOVERY")
        val all = children(tree, dir.id)
        val markers = all.filter { WorkspaceFileLedger.isPossibleMarker(it.name) }
        if (markers.size != WorkspaceHistoryArchive.SEGMENT_SIZE)
            throw DocumentsFailure("ARCHIVE_SEGMENT_INCOMPLETE")
        val records = try {
            markers.map { item ->
                val text = Charsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(read(tree, item.id, 4096))).toString()
                WorkspaceFileLedger.FileRecord(item.name, text)
            }
        } catch (_: Exception) { throw DocumentsFailure("ARCHIVE_HEAD_CORRUPT") }
        val head = try { WorkspaceFileLedger.resolve(target, records) }
            catch (_: IllegalArgumentException) {
                throw DocumentsFailure("ARCHIVE_HEAD_CONFLICT")
            } ?: throw DocumentsFailure("ARCHIVE_SEGMENT_INCOMPLETE")
        if (head.sha256 != expectedHeadSha256 ||
            head.entry.sourceRevision != target.sourceRevision ||
            head.entry.sourceHash != target.sourceHash ||
            head.entry.formatVersion != target.formatVersion)
            throw DocumentsFailure("ARCHIVE_SOURCE_OR_HEAD_CONFLICT")
        val linked = records.map { WorkspaceFileLedger.decode(it).entry.stageName }.toSet()
        if (linked.size != markers.size) throw DocumentsFailure("ARCHIVE_DUPLICATE_STAGE")
        val stages = all.filter { WorkspaceFileLedger.isStageFile(it.name) }
        val reviews = all.filter { it.name.startsWith("review-") }.map { item ->
            try {
                WorkspaceRecoveryPolicy.decode(WorkspaceRecoveryPolicy.ReviewFile(
                    item.name, Charsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(read(tree, item.id, 4096))).toString()))
            } catch (_: Exception) { throw DocumentsFailure("ARCHIVE_REVIEW_CONFLICT") }
        }
        for (file in stages) {
            val bytes = read(tree, file.id, WorkspaceFileLedger.MAX_BYTES)
            val actual = sha(bytes)
            if (file.name in linked) {
                val expected = Regex("data-r[1-9][0-9]*-([0-9a-f]{64})\\.blob")
                    .matchEntire(file.name)?.groupValues?.get(1)
                    ?: throw DocumentsFailure("ARCHIVE_BAD_STAGE")
                if (expected != actual) throw DocumentsFailure("ARCHIVE_STAGE_CORRUPT")
            } else {
                val isReviewed = reviews.any {
                    it.target.module == target.module &&
                    it.target.nativeId == target.nativeId &&
                    it.target.logicalPath == target.logicalPath &&
                    it.stageName == file.name && it.observedHash == actual
                }
                val copy = child(tree, dir.id, "orphan-copy-" + actual + ".blob")
                if (!isReviewed || copy == null ||
                    sha(read(tree, copy.id, WorkspaceFileLedger.MAX_BYTES)) != actual)
                    throw DocumentsFailure("ARCHIVE_UNREVIEWED_ORPHAN")
            }
        }
        if (!linked.all { name -> stages.count { it.name == name } == 1 })
            throw DocumentsFailure("ARCHIVE_MISSING_STAGE")
        val stableParent = workspaceStableParent(tree, root, target, false)
            ?: throw DocumentsFailure("STABLE_MISSING")
        val stable = child(tree, stableParent.id,
            target.logicalPath.substringAfterLast("/"))
            ?: throw DocumentsFailure("STABLE_MISSING")
        if (sha(read(tree, stable.id, WorkspaceFileLedger.MAX_BYTES)) !=
            head.entry.contentSha256) throw DocumentsFailure("STABLE_CHANGED_CONFLICT")
        val seal = try {
            WorkspaceHistoryArchive.seal(target, cursor.segment, records, cursor.sealed)
        } catch (_: IllegalArgumentException) {
            throw DocumentsFailure("ARCHIVE_CHAIN_CONFLICT")
        }
        val text = WorkspaceHistoryArchive.encode(seal)
        val name = WorkspaceHistoryArchive.name(seal)
        val intent = listOf(cursor.segment.toString(), name,
            WorkspaceHistoryArchive.sha256(seal)).joinToString("|")
        val key = archiveKey(target)
        val pending = prefs.getString(key, null)
        if (pending != null && pending != intent)
            throw DocumentsFailure("ARCHIVE_PENDING_CONFLICT")
        if (pending == null && !prefs.edit().putString(key, intent).commit())
            throw DocumentsFailure("STATE_NOT_SAVED")
        val batch = archiveBatch(tree, cursor.root, cursor.segment, true)
            ?: throw DocumentsFailure("ARCHIVE_DIRECTORY_CONFLICT")
        val old = child(tree, batch.id, name)
        val mark = old ?: createFile(tree, batch, name)
        if (old == null) {
            if (read(tree, mark.id, 8192).isNotEmpty())
                throw DocumentsFailure("UNSAFE_CREATE_COLLISION")
            resolver.openOutputStream(documentUri(tree, mark.id), "wt")?.use {
                it.write(text.toByteArray(Charsets.UTF_8)); it.flush()
            } ?: throw DocumentsFailure("PROVIDER_UNAVAILABLE")
        }
        if (!read(tree, mark.id, 8192).contentEquals(text.toByteArray(Charsets.UTF_8)))
            throw DocumentsFailure("ARCHIVE_SEAL_CONFLICT")
        val latest = try {
            WorkspaceHistoryArchive.resolve(target, archiveSeals(tree, cursor.root, target))
        } catch (_: Exception) { throw DocumentsFailure("ARCHIVE_CHAIN_CONFLICT") }
        if (latest == null || latest.sha256 != WorkspaceHistoryArchive.sha256(seal))
            throw DocumentsFailure("ARCHIVE_SEAL_CONFLICT")
        if (sha(read(tree, stable.id, WorkspaceFileLedger.MAX_BYTES)) !=
            head.entry.contentSha256) throw DocumentsFailure("STABLE_CHANGED_DURING_COMMIT")
        if (!prefs.edit().putBoolean(workspaceSeenKey(target), true)
                .remove(key).commit()) throw DocumentsFailure("STATE_NOT_SAVED")
        return@synchronized mapOf(
            "state" to "archived_segment", "authorityState" to "legacy_authority",
            "module" to target.module, "nativeId" to target.nativeId,
            "segment" to cursor.segment,
            "lastArchivedGeneration" to
                cursor.segment * WorkspaceFileLedger.MAX_VERSIONS,
            "sealSha256" to latest.sha256, "lastHeadSha256" to head.sha256,
            "oldFilesPreserved" to true, "deletedFileCount" to 0,
            "providerCasGuaranteed" to false, "filePrimary" to false)
    }

    /** Explicit byte-level audit of one archived segment; never mutates it. */
    @Synchronized override fun workspaceVerifyArchivedSegment(
        target: WorkspaceFileLedger.Target, segment: Long
    ): Map<String, Any?> = synchronized(workspaceLedgerLock) {
        try { target.validate() }
        catch (_: IllegalArgumentException) { throw DocumentsFailure("INVALID_TARGET") }
        if (segment !in 1L..99999999L) throw DocumentsFailure("INVALID_ARCHIVE_SEGMENT")
        val (tree, root) = workspaceRoot(false)
        val base = workspaceLedgerFolder(tree, root, target, false)
            ?: throw DocumentsFailure("ARCHIVE_SEGMENT_MISSING")
        val files = archiveSeals(tree, base, target)
        val indexed = try {
            WorkspaceHistoryArchive.resolve(target, files)
            files.map(WorkspaceHistoryArchive::decode)
        } catch (_: Exception) { throw DocumentsFailure("ARCHIVE_CHAIN_CONFLICT") }
        val selected = indexed.singleOrNull { it.seal.segment == segment }
            ?: throw DocumentsFailure("ARCHIVE_SEGMENT_UNSEALED")
        val previous = indexed.singleOrNull { it.seal.segment == segment - 1L }
        val dir = archiveSegment(tree, base, segment, false)
            ?: throw DocumentsFailure("ARCHIVE_SEGMENT_MISSING")
        val all = children(tree, dir.id)
        val rawMarkers = all.filter { WorkspaceFileLedger.isPossibleMarker(it.name) }
        if (rawMarkers.size != WorkspaceHistoryArchive.SEGMENT_SIZE)
            throw DocumentsFailure("ARCHIVE_SEGMENT_INCOMPLETE")
        val records = try {
            rawMarkers.map { marker ->
                WorkspaceFileLedger.FileRecord(marker.name,
                    Charsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(read(tree, marker.id, 4096))).toString())
            }
        } catch (_: Exception) { throw DocumentsFailure("ARCHIVE_HEAD_CORRUPT") }
        val expectedNames = try {
            records.map { WorkspaceFileLedger.decode(it).entry.stageName }.toSet()
        } catch (_: Exception) { throw DocumentsFailure("ARCHIVE_HEAD_CORRUPT") }
        if (expectedNames.size != WorkspaceHistoryArchive.SEGMENT_SIZE)
            throw DocumentsFailure("ARCHIVE_DUPLICATE_STAGE")
        val stages = all.filter { WorkspaceFileLedger.isStageFile(it.name) }
        if (!expectedNames.all { name -> stages.count { it.name == name } == 1 })
            throw DocumentsFailure("ARCHIVE_MISSING_STAGE")
        for (record in stages.filter { it.name in expectedNames }) {
            val expected = Regex("data-r[1-9][0-9]*-([0-9a-f]{64})\\.blob")
                .matchEntire(record.name)?.groupValues?.get(1)
                ?: throw DocumentsFailure("ARCHIVE_BAD_STAGE")
            if (sha(read(tree, record.id, WorkspaceFileLedger.MAX_BYTES)) != expected)
                throw DocumentsFailure("ARCHIVE_STAGE_CORRUPT")
        }
        val recalculated = try {
            WorkspaceHistoryArchive.seal(target, segment, records, previous)
        } catch (_: Exception) { throw DocumentsFailure("ARCHIVE_CHAIN_CONFLICT") }
        if (WorkspaceHistoryArchive.sha256(recalculated) != selected.sha256)
            throw DocumentsFailure("ARCHIVE_CONTENT_CONFLICT")
        return@synchronized mapOf(
            "state" to "archived_bytes_verified",
            "authorityState" to "legacy_authority",
            "module" to target.module, "nativeId" to target.nativeId,
            "segment" to segment, "headCount" to rawMarkers.size,
            "sealSha256" to selected.sha256, "lastHeadSha256" to selected.lastHead.sha256,
            "sourceRevisionChecked" to false, "providerCasGuaranteed" to false,
            "unchangedBytesOnOneObservation" to true,
            "filePrimary" to false)
    }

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
        if (prefs.contains(archiveKey(target))) throw DocumentsFailure("ARCHIVE_PENDING_RECOVERY")
        val archive = activeStageFolder(tree, root, target, true)
        if (archive.sealed != null &&
            target.sourceRevision <= archive.sealed.lastHead.entry.sourceRevision)
            throw DocumentsFailure("STALE_SOURCE_REVISION")
        val directory = archive.active ?: throw DocumentsFailure("LEDGER_UNAVAILABLE")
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
                "archiveSegment" to archive.segment,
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
        if (prefs.contains(archiveKey(target))) throw DocumentsFailure("ARCHIVE_PENDING_RECOVERY")
        val archive = activeStageFolder(tree, root, target, false)
        val directory = archive.active ?: throw DocumentsFailure("STAGE_MISSING")
        val data = workspaceStageBytes(tree, directory, target, contentSha256)
        val before = workspaceHead(tree, directory, target)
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
                (before.entry.parentCommitSha256 ?:
                    archive.sealed?.lastHead?.sha256) != expectedParentSha256)
                throw DocumentsFailure("HEAD_REVISION_CONFLICT")
            if (initialStable == null ||
                sha(read(tree, initialStable.id, WorkspaceFileLedger.MAX_BYTES)) != contentSha256)
                throw DocumentsFailure("STABLE_CHANGED_CONFLICT")
            if (workspaceStageBytes(tree, directory, target, contentSha256)
                .contentEquals(data).not()) throw DocumentsFailure("STAGE_CHANGED")
            if (!prefs.edit().putBoolean(workspaceSeenKey(target), true)
                    .remove(workspacePendingKey(target))
                    .remove(workspacePublishKey(target)).commit())
                throw DocumentsFailure("STATE_NOT_SAVED")
            return@synchronized WorkspaceFileLedger.receipt(target, "staged",
                contentSha256, before) + mapOf("state" to "observed_head",
                "unchanged" to true)
        }
        val observedParent = before?.sha256 ?: archive.sealed?.lastHead?.sha256
        if (observedParent != expectedParentSha256 ||
            (before == null && archive.sealed != null &&
                target.sourceRevision <= archive.sealed.lastHead.entry.sourceRevision))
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
        if (before == null && archive.sealed == null &&
            initialStable != null && priorIntent == null)
            throw DocumentsFailure("UNTRACKED_STABLE_FILE")
        if ((before != null || archive.sealed != null) && initialStable == null)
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
        val confirmedHead = workspaceHead(tree, directory, target)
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
                "state" to "observed_head",
                "unchanged" to (existingMarker != null),
                "archiveSegment" to archive.segment,
                "globalGeneration" to ((archive.segment - 1L) *
                    WorkspaceFileLedger.MAX_VERSIONS + confirmedHead.entry.generation))
    }

    /**
     * Recovery status always comes from SAF artifacts, NOT the private pending
     * map. Never select highest mtime or silently skip malformed head files.
     */
    @Synchronized override fun workspaceListSnapshot(
        target: WorkspaceFileLedger.Target
    ): Map<String, Any?> = synchronized(workspaceLedgerLock) {
        try { target.validate() }
        catch (_: IllegalArgumentException) { throw DocumentsFailure("INVALID_TARGET") }
        val (tree, root) = workspaceRoot(false)
        val base = workspaceLedgerFolder(tree, root, target, false)
        val cursor = if (base != null) archiveCursor(tree, root, target, false) else null
        val directory = cursor?.active
        val files = directory?.let { children(tree, it.id) } ?: emptyList()
        val stageNames = files.filter { WorkspaceFileLedger.isStageFile(it.name) }
            .map { it.name }.sorted()
        val markerNames = files.filter { WorkspaceFileLedger.isPossibleMarker(it.name) }
            .map { it.name }.sorted()
        val pending = prefs.contains(workspacePendingKey(target)) ||
            prefs.contains(workspacePublishKey(target)) ||
            prefs.contains(archiveKey(target))
        var activeHead: WorkspaceFileLedger.Head? = null
        var code: String? = null
        try { activeHead = workspaceHead(tree, directory, target) }
        catch (e: DocumentsFailure) { code = e.code }
        val archivedHead = cursor?.sealed?.lastHead
        val head = activeHead ?: archivedHead
        val headSegment = if (activeHead != null) cursor?.segment
            else cursor?.sealed?.seal?.segment
        if (code == null && stageNames.size > WorkspaceFileLedger.MAX_VERSIONS)
            code = "HISTORY_LIMIT"
        if (code == null && stageNames.any {
            !Regex("data-r[1-9][0-9]*-[0-9a-f]{64}\\.blob").matches(it)
        }) code = "STAGE_NAME_CONFLICT"
        if (code == null && head != null &&
            head.entry.sourceRevision == target.sourceRevision &&
            (head.entry.sourceHash != target.sourceHash ||
                head.entry.formatVersion != target.formatVersion)) {
            code = "SOURCE_IDENTITY_CONFLICT"
        }
        val parent = workspaceStableParent(tree, root, target, false)
        val stable = parent?.let {
            child(tree, it.id, target.logicalPath.substringAfterLast("/"))
        }
        val stableHash = stable?.let { sha(read(tree, it.id, WorkspaceFileLedger.MAX_BYTES)) }
        if (code == null && head != null) {
            if (stableHash == null) code = "STABLE_MISSING"
            else if (head.entry.contentSha256 != stableHash)
                code = "STABLE_CHANGED_CONFLICT"
            else {
                try {
                    val ledger = base ?: throw DocumentsFailure("STAGE_MISSING")
                    val segment = headSegment ?: throw DocumentsFailure("ARCHIVE_CHAIN_CONFLICT")
                    val dir = archiveSegment(tree, ledger, segment, false)
                        ?: throw DocumentsFailure("STAGE_MISSING")
                    val headTarget = target.copy(
                        sourceRevision = head.entry.sourceRevision,
                        sourceHash = head.entry.sourceHash,
                        formatVersion = head.entry.formatVersion)
                    workspaceStageBytes(tree, dir, headTarget, head.entry.contentSha256)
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
        return@synchronized WorkspaceFileLedger.receipt(target, state,
            stableHash ?: head?.entry?.contentSha256, head, code) +
            mapOf("stableFilePresent" to (stable != null),
                "stableObservedSha256" to stableHash,
                "pendingRecovery" to pending,
                "stageCount" to (stageNames.size +
                    (cursor?.sealed?.seal?.segment ?: 0L) *
                        WorkspaceFileLedger.MAX_VERSIONS),
                "headCount" to (markerNames.size +
                    (cursor?.sealed?.seal?.segment ?: 0L) *
                        WorkspaceFileLedger.MAX_VERSIONS),
                "stageNames" to stageNames.take(32),
                "headNames" to markerNames.take(32),
                "truncated" to (stageNames.size > 32 || markerNames.size > 32),
                "archiveSegment" to (cursor?.segment ?: 1L),
                "headSegment" to headSegment,
                "sealedSegments" to (cursor?.sealed?.seal?.segment ?: 0L),
                "globalGeneration" to (if (head == null || headSegment == null) null
                    else (headSegment - 1) *
                        WorkspaceFileLedger.MAX_VERSIONS + head.entry.generation),
                "lastSealSha256" to cursor?.sealed?.sha256,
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
        val base = workspaceLedgerFolder(tree, root, target, false)
            ?: throw DocumentsFailure("STAGE_MISSING")
        val segment = (report["headSegment"] as? Number)?.toLong()
            ?: throw DocumentsFailure("ARCHIVE_CHAIN_CONFLICT")
        val dir = archiveSegment(tree, base, segment, false)
            ?: throw DocumentsFailure("STAGE_MISSING")
        if (!workspaceStageBytes(tree, dir, target, hash).contentEquals(bytes))
            throw DocumentsFailure("STAGE_CHANGED")
        return report + mapOf("content" to bytes, "state" to "observed_bytes",
            "authorityState" to "staged")
    }

    /**
     * User-opened Recovery Center only. No initial-app/Router/Home traversal.
     * A corrupt head remains a conflict; no orphan is silently adopted.
     */
    private fun workspaceReferencedStages(
        tree: Uri, directory: Node
    ): Set<String> {
        val markers = children(tree, directory.id).filter {
            WorkspaceFileLedger.isPossibleMarker(it.name)
        }
        return try {
            markers.map { entry ->
                val raw = read(tree, entry.id, 4096)
                val source = Charsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(raw)).toString()
                WorkspaceFileLedger.decode(WorkspaceFileLedger.FileRecord(entry.name, source))
                    .entry.stageName
            }.toSet()
        } catch (_: Exception) {
            throw DocumentsFailure("HEAD_CHAIN_CONFLICT")
        }
    }

    @Synchronized override fun workspaceOrphanInventory(
        target: WorkspaceFileLedger.Target, offset: Int
    ): Map<String, Any?> = synchronized(workspaceLedgerLock) {
        try { target.validate() }
        catch (_: IllegalArgumentException) { throw DocumentsFailure("INVALID_TARGET") }
        val (tree, root) = workspaceRoot(false)
        val base = workspaceLedgerFolder(tree, root, target, false)
        val dir = if (base == null) null else
            activeStageFolder(tree, root, target, false).active
        val all = if (dir == null) emptyList() else children(tree, dir.id)
        val stages = all.filter { WorkspaceFileLedger.isStageFile(it.name) }
            .map { it.name }
        val (page, next) = try { WorkspaceRecoveryPolicy.page(stages, offset) }
            catch (_: IllegalArgumentException) { throw DocumentsFailure("INVALID_CURSOR") }
        var conflict: String? = null
        var linked = emptySet<String>()
        if (dir != null) {
            try {
                workspaceHead(tree, dir, target)
                linked = workspaceReferencedStages(tree, dir)
            } catch (e: DocumentsFailure) { conflict = e.code }
        }
        val reviewNames = all.filter { it.name.startsWith("review-") }.map { it.name }
        if (conflict == null && reviewNames.any { name ->
                val n = all.singleOrNull { it.name == name } ?: return@any true
                try {
                    WorkspaceRecoveryPolicy.decode(WorkspaceRecoveryPolicy.ReviewFile(name,
                        Charsets.UTF_8.newDecoder()
                            .onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT)
                            .decode(ByteBuffer.wrap(read(tree, n.id, 4096))).toString()
                    ))
                    false
                } catch (_: Exception) { true }
            }) conflict = "REVIEW_EVIDENCE_CONFLICT"
        return@synchronized mapOf(
            "module" to target.module, "nativeId" to target.nativeId,
            "logicalPath" to target.logicalPath,
            "state" to if (conflict == null) "review_available" else "conflict",
            "errorCode" to conflict, "authorityState" to "legacy_authority",
            "totalStageCount" to stages.size,
            "linkedStageCount" to linked.size,
            "nextOffset" to next, "offset" to offset,
            "stages" to page.map { name ->
                mapOf("name" to name,
                    "state" to if (conflict != null) "blocked_conflict"
                        else if (name in linked) "linked" else "requires_inspection",
                    "actions" to if (conflict != null || name in linked)
                        listOf("inspect") else listOf("inspect", "preserve", "retry_if_matching"))
            },
            "reviewEvidenceCount" to reviewNames.size, "truncated" to (next != null))
    }

    @Synchronized override fun workspaceInspectOrphan(
        target: WorkspaceFileLedger.Target, stageName: String
    ): Map<String, Any?> = synchronized(workspaceLedgerLock) {
        try { target.validate() }
        catch (_: IllegalArgumentException) { throw DocumentsFailure("INVALID_TARGET") }
        if (!stageName.startsWith("data-") || stageName.length > 120)
            throw DocumentsFailure("INVALID_STAGE_NAME")
        val (tree, root) = workspaceRoot(false)
        val dir = activeStageFolder(tree, root, target, false).active
            ?: throw DocumentsFailure("STAGE_MISSING")
        val file = children(tree, dir.id).singleOrNull { it.name == stageName }
            ?: throw DocumentsFailure("STAGE_MISSING")
        val hash = sha(read(tree, file.id, WorkspaceFileLedger.MAX_BYTES))
        val conflicted = try {
            workspaceHead(tree, dir, target); false
        } catch (_: DocumentsFailure) { true }
        val references = if (conflicted) emptySet() else workspaceReferencedStages(tree, dir)
        val pending = prefs.contains(workspacePendingKey(target))
        val observation = WorkspaceRecoveryPolicy.classify(target, stageName, hash,
            references, pending, conflicted)
        val snapshot = workspaceReconcile(target)
        return@synchronized mapOf(
            "state" to observation.kind.name.lowercase(Locale.ROOT),
            "authorityState" to "legacy_authority",
            "stageName" to stageName, "observedSha256" to hash,
            "expectedSha256" to observation.expectedHash,
            "headSha256" to snapshot["headSha256"],
            "stableObservedSha256" to snapshot["stableObservedSha256"],
            "actions" to observation.actions.map { it.name.lowercase(Locale.ROOT) },
            "sourceRevision" to target.sourceRevision,
            "sourceRevisionChecked" to false,
            "providerCasGuaranteed" to false)
    }

    /**
     * Explicit conflict action. RETRY_STAGE only re-verifies a candidate and
     * re-establishes its pending intent; PRESERVE_EVIDENCE copies raw bytes to
     * a new hash-named file and appends a review receipt. Neither updates the
     * stable file, advances the head, adopts an orphan, or removes user data.
     */
    @Synchronized override fun workspaceReviewOrphan(
        target: WorkspaceFileLedger.Target, stageName: String,
        expectedSha256: String, expectedHeadSha256: String?,
        expectedStableSha256: String?, decision: String, confirmed: Boolean
    ): Map<String, Any?> = synchronized(workspaceLedgerLock) {
        if (!confirmed) throw DocumentsFailure("CONFIRMATION_REQUIRED")
        try { target.validate() }
        catch (_: IllegalArgumentException) { throw DocumentsFailure("INVALID_TARGET") }
        if (!Regex("[0-9a-f]{64}").matches(expectedSha256) ||
            (expectedHeadSha256 != null &&
                !Regex("[0-9a-f]{64}").matches(expectedHeadSha256)) ||
            (expectedStableSha256 != null &&
                !Regex("[0-9a-f]{64}").matches(expectedStableSha256)))
            throw DocumentsFailure("INVALID_EXPECTED_HASH")
        val (tree, root) = workspaceRoot(true)
        val dir = activeStageFolder(tree, root, target, false).active
            ?: throw DocumentsFailure("STAGE_MISSING")
        val file = children(tree, dir.id).singleOrNull { it.name == stageName }
            ?: throw DocumentsFailure("STAGE_MISSING")
        val original = read(tree, file.id, WorkspaceFileLedger.MAX_BYTES)
        val currentSha = sha(original)
        if (currentSha != expectedSha256) throw DocumentsFailure("ORPHAN_CHANGED")
        val snapshot = workspaceReconcile(target)
        if (snapshot["headSha256"] != expectedHeadSha256 ||
            snapshot["stableObservedSha256"] != expectedStableSha256)
            throw DocumentsFailure("RECOVERY_SNAPSHOT_CHANGED")
        val conflicted = snapshot["lastErrorCode"] != null &&
            snapshot["lastErrorCode"] != "STABLE_MISSING" &&
            snapshot["lastErrorCode"] != "UNTRACKED_STABLE_FILE"
        val references = try { workspaceReferencedStages(tree, dir) }
            catch (_: DocumentsFailure) { emptySet<String>() }
        val candidate = WorkspaceRecoveryPolicy.classify(target, stageName, currentSha,
            references, prefs.contains(workspacePendingKey(target)), conflicted)
        when (decision) {
            "retry_stage" -> {
                if (WorkspaceRecoveryPolicy.Action.RETRY_STAGE !in candidate.actions)
                    throw DocumentsFailure("RETRY_NOT_ALLOWED")
                // Existing method rereads the exact stage with the original id+revision.
                val result = workspaceStageImmutable(target, original)
                return@synchronized result + mapOf(
                    "recoveryAction" to "retry_stage", "authorityState" to "staged")
            }
            "preserve_evidence" -> {
                val review = try {
                    WorkspaceRecoveryPolicy.review(target, candidate,
                        expectedHeadSha256, expectedStableSha256, true)
                } catch (_: IllegalArgumentException) {
                    throw DocumentsFailure("REVIEW_NOT_ALLOWED")
                }
                val copyName = "orphan-copy-" + currentSha + ".blob"
                val key = "workspace_orphan_pending:" + target.module + ":" +
                    target.idHash + ":" + currentSha
                val intent = listOf(stageName, currentSha, copyName).joinToString("|")
                val pending = prefs.getString(key, null)
                if (pending != null && pending != intent)
                    throw DocumentsFailure("ORPHAN_PENDING_CONFLICT")
                if (pending == null && !prefs.edit().putString(key, intent).commit())
                    throw DocumentsFailure("STATE_NOT_SAVED")
                val oldCopy = child(tree, dir.id, copyName)
                val copy = oldCopy ?: createFile(tree, dir, copyName)
                if (oldCopy == null) {
                    if (read(tree, copy.id, WorkspaceFileLedger.MAX_BYTES).isNotEmpty())
                        throw DocumentsFailure("UNSAFE_CREATE_COLLISION")
                    try {
                        resolver.openOutputStream(documentUri(tree, copy.id), "wt")?.use {
                            it.write(original); it.flush()
                        } ?: throw DocumentsFailure("PROVIDER_UNAVAILABLE")
                    } catch (_: SecurityException) { throw DocumentsFailure("PERMISSION_REVOKED") }
                }
                if (sha(read(tree, copy.id, WorkspaceFileLedger.MAX_BYTES)) != currentSha ||
                    sha(read(tree, file.id, WorkspaceFileLedger.MAX_BYTES)) != currentSha)
                    throw DocumentsFailure("ORPHAN_COPY_CONFLICT")
                val body = WorkspaceRecoveryPolicy.encode(review)
                val receiptName = WorkspaceRecoveryPolicy.name(review)
                val oldMarker = child(tree, dir.id, receiptName)
                val mark = oldMarker ?: createFile(tree, dir, receiptName)
                if (oldMarker == null) {
                    if (read(tree, mark.id, 4096).isNotEmpty())
                        throw DocumentsFailure("UNSAFE_CREATE_COLLISION")
                    resolver.openOutputStream(documentUri(tree, mark.id), "wt")?.use {
                        it.write(body.toByteArray(Charsets.UTF_8)); it.flush()
                    } ?: throw DocumentsFailure("PROVIDER_UNAVAILABLE")
                }
                if (!read(tree, mark.id, 4096)
                    .contentEquals(body.toByteArray(Charsets.UTF_8)))
                    throw DocumentsFailure("REVIEW_EVIDENCE_CONFLICT")
                if (!prefs.edit().remove(key).commit()) throw DocumentsFailure("STATE_NOT_SAVED")
                return@synchronized mapOf(
                    "state" to "preserved_for_review", "authorityState" to "legacy_authority",
                    "stageName" to stageName, "evidenceName" to copyName,
                    "reviewName" to receiptName, "sha256" to currentSha,
                    "headAdvanced" to false, "filePrimary" to false,
                    "providerCasGuaranteed" to false)
            }
            else -> throw DocumentsFailure("UNSUPPORTED_RECOVERY_ACTION")
        }
    }

    /**
     * Replays an *exact* durable publication intent after user confirmation.
     * Existing S00 commit logic verifies stable, staged and marker hashes,
     * and refuses a changed source, changed head or external edit.
     */
    @Synchronized override fun workspaceResumePendingHead(
        target: WorkspaceFileLedger.Target, expectedContentSha256: String,
        expectedParentSha256: String?, confirmed: Boolean
    ): Map<String, Any?> = synchronized(workspaceLedgerLock) {
        if (!confirmed) throw DocumentsFailure("CONFIRMATION_REQUIRED")
        val pending = prefs.getString(workspacePublishKey(target), null)
            ?: throw DocumentsFailure("NO_PENDING_HEAD")
        val encoded = try {
            val obj = JSONObject(pending)
            val observed = WorkspaceFileLedger.Entry(
                obj.getString("module"), obj.getString("nativeId"),
                obj.getString("logicalPath"), obj.getString("formatVersion"),
                obj.getLong("generation"), obj.getLong("sourceRevision"),
                obj.getString("sourceHash"), obj.getString("stageName"),
                obj.getString("contentSha256"),
                if (obj.isNull("parentCommitSha256")) null
                    else obj.getString("parentCommitSha256"))
            WorkspaceFileLedger.encode(observed)
        } catch (_: Exception) { throw DocumentsFailure("PENDING_CORRUPT") }
        if (pending != encoded || !pending.contains(expectedContentSha256) ||
            expectedContentSha256 !in listOf(
                try { JSONObject(encoded).getString("contentSha256") }
                catch (_: Exception) { "" }) ||
            (try { JSONObject(encoded).optString("parentCommitSha256").takeIf {
                it.isNotEmpty() && it != "null"
            } } catch (_: Exception) { null }) != expectedParentSha256)
            throw DocumentsFailure("PENDING_INTENT_MISMATCH")
        val result = workspaceCommitObservedHead(target,
            expectedContentSha256, expectedParentSha256, true)
        return@synchronized result + mapOf("recoveryAction" to "resume_pending_head",
            "authorityState" to "staged")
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
