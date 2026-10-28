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

    /** Inspect an untracked note candidate without adopting or deleting it. */
    @Synchronized fun inspectNoteOrphan(
        itemId: String, candidateName: String
    ): Map<String, Any?> {
        val id = ContentContract.uuid(itemId)
        val parsed = OpenNoteMigrationPolicy.parseName(candidateName)
        if (parsed == null || parsed.id != id) throw DocumentsFailure("INVALID_ORPHAN")
        val scope = access(false)
        val all = children(scope.tree, scope.notes.id)
        val files = all.filter { it.name == candidateName }
        if (files.size != 1) throw DocumentsFailure(
            if (files.isEmpty()) "ORPHAN_MISSING" else "ORPHAN_AMBIGUOUS")
        val tracked = listOfNotNull(
            migrationProjection("migration:", id),
            migrationProjection("migration_pending:", id)
        ).onEach { migrationScope(it, scope) }.map { it.optString("name") }.toSet()
        if (candidateName in tracked) throw DocumentsFailure("ORPHAN_IS_TRACKED")
        val head = try { candidateHead(scope, id, all) }
            catch (_: DocumentsFailure) { null }
        if (head?.entry?.candidateName == candidateName)
            throw DocumentsFailure("ORPHAN_IS_REFERENCED")
        val raw = read(scope.tree, files.single().id, maxPortableBytes)
        val digest = sha(raw)
        return mapOf(
            "state" to "untracked_candidate",
            "itemId" to id, "candidateName" to candidateName,
            "sourceRevision" to parsed.revision,
            "observedSha256" to digest,
            "filenameHashMatchesBytes" to (digest.take(12) == parsed.digestPrefix),
            "byteLength" to raw.size,
            "allowedActions" to listOf("inspect", "preserve_copy"),
            "authority" to "none", "sourceRevisionChecked" to false
        )
    }

    /** Explicit SAF copy of the exact observed untracked Markdown candidate. */
    @Synchronized fun preserveNoteOrphan(
        itemId: String, candidateName: String,
        expectedSha256: String, userConfirmed: Boolean
    ): Map<String, Any?> = synchronized(candidateCommitLock) {
        val id = ContentContract.uuid(itemId)
        try { WorkspaceOrphanRecovery.validateCopyRequest(
            candidateName, expectedSha256, userConfirmed) }
        catch (e: IllegalArgumentException) {
            throw DocumentsFailure(e.message ?: "INVALID_RECOVERY_REQUEST")
        }
        val before = inspectNoteOrphan(id, candidateName)
        if (before["observedSha256"] != expectedSha256)
            throw DocumentsFailure("RECOVERY_SOURCE_CHANGED")
        val scope = access(true)
        val original = children(scope.tree, scope.notes.id)
            .singleOrNull { it.name == candidateName }
            ?: throw DocumentsFailure("ORPHAN_MISSING")
        val bytes = read(scope.tree, original.id, maxPortableBytes)
        if (sha(bytes) != expectedSha256) throw DocumentsFailure("RECOVERY_SOURCE_CHANGED")
        val base = noteArchiveBase(scope, id, true)
            ?: throw DocumentsFailure("NOTE_ARCHIVE_UNAVAILABLE")
        val recovery = folder(scope.tree, base, "Recovery", true)
        val copyName = WorkspaceOrphanRecovery.preservedName(expectedSha256)
        val prior = child(scope.tree, recovery.id, copyName)
        val copy = prior ?: createFile(scope.tree, recovery, copyName)
        if (prior == null) {
            if (read(scope.tree, copy.id, maxPortableBytes).isNotEmpty())
                throw DocumentsFailure("UNSAFE_CREATE_COLLISION")
            try {
                resolver.openOutputStream(documentUri(scope.tree, copy.id), "wt")?.use {
                    it.write(bytes)
                    it.flush()
                } ?: throw DocumentsFailure("PROVIDER_UNAVAILABLE")
            } catch (e: DocumentsFailure) { throw e }
            catch (_: SecurityException) { throw DocumentsFailure("PERMISSION_REVOKED") }
            catch (_: Exception) { throw DocumentsFailure("WRITE_UNCERTAIN") }
        }
        val checked = child(scope.tree, recovery.id, copyName)
            ?: throw DocumentsFailure("RECOVERY_COPY_MISSING")
        if (checked.id != copy.id ||
            sha(read(scope.tree, copy.id, maxPortableBytes)) != expectedSha256 ||
            sha(read(scope.tree, original.id, maxPortableBytes)) != expectedSha256) {
            throw DocumentsFailure("RECOVERY_READBACK_MISMATCH")
        }
        return@synchronized mapOf(
            "state" to "preserved_copy", "itemId" to id,
            "candidateName" to candidateName, "copyName" to copyName,
            "copySha256" to expectedSha256,
            "originalPreserved" to true, "originalReferenceAdopted" to false,
            "authority" to "none", "conflictResolved" to false,
            "providerCasGuaranteed" to false,
            "unchanged" to (prior != null)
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

    /** Note candidate chain reuses the SAME non-destructive segment policy. */
    private fun noteArchiveBase(scope: Scope, id: String, create: Boolean): Node? {
        var current = scope.root
        for (part in listOf(".omniflow", "NoteCandidates", id.take(2), id)) {
            val existing = child(scope.tree, current.id, part)
            if (existing == null && !create) return null
            current = if (existing == null) folder(scope.tree, current, part, true)
                else {
                    if (existing.name != part ||
                        existing.mime != DocumentsContract.Document.MIME_TYPE_DIR)
                        throw DocumentsFailure("NOTE_ARCHIVE_FOLDER_CONFLICT")
                    existing
                }
        }
        return current
    }

    private fun noteArchiveAnchor(
        id: String, parent: OpenNoteCommitChain.Head,
        index: Int
    ): WorkspaceHistorySegments.Anchor {
        if (parent.entry.generation !=
            WorkspaceHistorySegments.previousGeneration(index))
            throw DocumentsFailure("COMMIT_ARCHIVE_PARENT_CONFLICT")
        return WorkspaceHistorySegments.Anchor(
            "notes", id, "Notes/note-" + id + ".md", index,
            parent.entry.generation, parent.sha256,
            parent.entry.sourceRevision
        )
    }

    private fun noteArchiveSegment(
        scope: Scope, id: String, index: Int, create: Boolean,
        parent: OpenNoteCommitChain.Head? = null
    ): Node? {
        if (index !in 1..WorkspaceHistorySegments.MAX_SEGMENTS)
            throw DocumentsFailure("COMMIT_HISTORY_LIMIT")
        val base = noteArchiveBase(scope, id, create) ?: return null
        var current = base
        for (part in listOf("History", WorkspaceHistorySegments.pageName(index),
            WorkspaceHistorySegments.segmentName(index))) {
            val existing = child(scope.tree, current.id, part)
            if (existing == null && !create) return null
            current = if (existing == null) folder(scope.tree, current, part, true)
                else {
                    if (existing.name != part ||
                        existing.mime != DocumentsContract.Document.MIME_TYPE_DIR)
                        throw DocumentsFailure("NOTE_ARCHIVE_FOLDER_CONFLICT")
                    existing
                }
        }
        if (create) {
            val linked = parent ?: throw DocumentsFailure(
                "COMMIT_ARCHIVE_PARENT_CONFLICT")
            writeArchiveAnchor(scope.tree, current, noteArchiveAnchor(id, linked, index))
        }
        return current
    }

    /** SAF-only candidate history across original Notes and hashed archives. */
    private fun candidateHead(
        scope: Scope, id: String, directory: List<Node>,
        maxSegmentInclusive: Int? = null
    ): OpenNoteCommitChain.Head? {
        val markers = directory.filter { OpenNoteCommitChain.isPossibleName(it.name, id) }
        if (markers.size > OpenNoteCommitChain.MAX_COMMITS)
            throw DocumentsFailure("COMMIT_HISTORY_LIMIT")
        if (markers.any { !OpenNoteCommitChain.matchesName(it.name, id) })
            throw DocumentsFailure("COMMIT_CHAIN_CONFLICT")
        fun readMarkers(files: List<Node>): List<OpenNoteCommitChain.FileRecord> =
            files.map { file ->
                val bytes = read(scope.tree, file.id, 4096)
                val text = try {
                    Charsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(bytes)).toString()
                } catch (_: Exception) { throw DocumentsFailure("COMMIT_CHAIN_CONFLICT") }
                OpenNoteCommitChain.FileRecord(file.name, text)
            }
        var prior = try { OpenNoteCommitChain.resolve(id, readMarkers(markers)) }
            catch (_: IllegalArgumentException) {
                throw DocumentsFailure("COMMIT_CHAIN_CONFLICT")
            }
        val base = noteArchiveBase(scope, id, false)
        val paths = if (base == null) emptyList()
            else workspaceHistoryFolders(scope.tree, base).filter {
                maxSegmentInclusive == null || it.first <= maxSegmentInclusive
            }
        for ((index, folder) in paths) {
            val entries = children(scope.tree, folder.id)
            val anchors = entries.filter { it.name.startsWith("anchor-") }
            val expected = if (prior == null) null
                else noteArchiveAnchor(id, prior, index)
            try {
                require(expected != null && anchors.size == 1) {
                    "COMMIT_ARCHIVE_ANCHOR_CONFLICT"
                }
                val file = anchors.single()
                val body = read(scope.tree, file.id, 4096).toString(Charsets.UTF_8)
                require(WorkspaceHistorySegments.decode(
                    WorkspaceHistorySegments.AnchorFile(file.name, body)
                ) == expected) { "COMMIT_ARCHIVE_ANCHOR_CONFLICT" }
            } catch (_: IllegalArgumentException) {
                throw DocumentsFailure("COMMIT_ARCHIVE_ANCHOR_CONFLICT")
            }
            val nextMarkers = entries.filter {
                OpenNoteCommitChain.isPossibleName(it.name, id)
            }
            if (nextMarkers.size > OpenNoteCommitChain.MAX_COMMITS ||
                nextMarkers.any { !OpenNoteCommitChain.matchesName(it.name, id) })
                throw DocumentsFailure("COMMIT_CHAIN_CONFLICT")
            if (nextMarkers.isEmpty() && index != paths.last().first)
                throw DocumentsFailure("COMMIT_ARCHIVE_GAP")
            prior = try {
                OpenNoteCommitChain.resolveOverflow(id, index, prior,
                    readMarkers(nextMarkers))
            } catch (_: IllegalArgumentException) {
                throw DocumentsFailure("COMMIT_ARCHIVE_CHAIN_CONFLICT")
            }
        }
        return prior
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
        val segmentIndex = WorkspaceHistorySegments.segment(next.generation)
        val markerDir = if (segmentIndex == 0) scope.notes
            else noteArchiveSegment(scope, id, segmentIndex, false)
                ?: noteArchiveSegment(scope, id, segmentIndex, true, previous)
                ?: throw DocumentsFailure("COMMIT_ARCHIVE_SEGMENT_MISSING")
        val old = child(scope.tree, markerDir.id, filename)
        val file = old ?: createFile(scope.tree, markerDir, filename)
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

    /** Segment zero is the unmodified legacy directory. New epochs are lazy. */
    private fun workspaceSegmentFolder(
        tree: Uri, ledger: Node, target: WorkspaceFileLedger.Target,
        index: Int, create: Boolean,
        parent: WorkspaceFileLedger.Head? = null
    ): Node? {
        if (index == 0) return ledger
        if (index !in 1..WorkspaceHistorySegments.MAX_SEGMENTS)
            throw DocumentsFailure("HISTORY_LIMIT")
        if (create && (parent == null ||
            parent.entry.generation != WorkspaceHistorySegments.previousGeneration(index))) {
            throw DocumentsFailure("ARCHIVE_PARENT_CONFLICT")
        }
        var node = ledger
        for (part in listOf("History",
            WorkspaceHistorySegments.pageName(index),
            WorkspaceHistorySegments.segmentName(index))) {
            val old = child(tree, node.id, part)
            if (old == null && !create) return null
            node = if (old == null) folder(tree, node, part, true) else {
                if (old.name != part ||
                    old.mime != DocumentsContract.Document.MIME_TYPE_DIR)
                    throw DocumentsFailure("ARCHIVE_FOLDER_CONFLICT")
                old
            }
        }
        if (create) workspaceEnsureAnchor(tree, node, target, parent!!)
        return node
    }

    /** List strictly consecutive overflow directories, not unrelated SAF nodes. */
    private fun workspaceHistoryFolders(
        tree: Uri, ledger: Node
    ): List<Pair<Int, Node>> {
        val top = child(tree, ledger.id, "History") ?: return emptyList()
        if (top.mime != DocumentsContract.Document.MIME_TYPE_DIR ||
            top.name != "History") throw DocumentsFailure("ARCHIVE_FOLDER_CONFLICT")
        val found = ArrayList<Pair<Int, Node>>()
        val pages = children(tree, top.id)
        for (page in pages) {
            val pageId = WorkspaceHistorySegments.parsePage(page.name)
                ?: throw DocumentsFailure("ARCHIVE_PAGE_CONFLICT")
            if (page.mime != DocumentsContract.Document.MIME_TYPE_DIR ||
                page.name != "page-" + pageId.toString().padStart(5, '0'))
                throw DocumentsFailure("ARCHIVE_PAGE_CONFLICT")
            for (segment in children(tree, page.id)) {
                val index = WorkspaceHistorySegments.parseSegment(segment.name, pageId)
                    ?: throw DocumentsFailure("ARCHIVE_SEGMENT_CONFLICT")
                if (segment.mime != DocumentsContract.Document.MIME_TYPE_DIR ||
                    segment.name != WorkspaceHistorySegments.segmentName(index))
                    throw DocumentsFailure("ARCHIVE_SEGMENT_CONFLICT")
                found.add(index to segment)
                if (found.size > WorkspaceHistorySegments.MAX_SEGMENTS)
                    throw DocumentsFailure("HISTORY_LIMIT")
            }
        }
        found.sortBy { it.first }
        for (i in found.indices) {
            if (found[i].first != i + 1) throw DocumentsFailure("ARCHIVE_SEGMENT_GAP")
        }
        return found
    }

    /** Shared create-only anchor writer for generic and legacy note chains. */
    private fun writeArchiveAnchor(
        tree: Uri, segment: Node, expected: WorkspaceHistorySegments.Anchor
    ) {
        val name = WorkspaceHistorySegments.anchorName(expected)
        val before = children(tree, segment.id).filter {
            it.name.startsWith("anchor-")
        }
        if (before.size > 1 || before.any { it.name != name })
            throw DocumentsFailure("ARCHIVE_ANCHOR_CONFLICT")
        val existing = before.singleOrNull()
        val payload = WorkspaceHistorySegments.encode(expected)
            .toByteArray(Charsets.UTF_8)
        if (existing == null) {
            val file = createFile(tree, segment, name)
            if (read(tree, file.id, 4096).isNotEmpty())
                throw DocumentsFailure("UNSAFE_CREATE_COLLISION")
            try {
                resolver.openOutputStream(documentUri(tree, file.id), "wt")?.use {
                    it.write(payload)
                    it.flush()
                } ?: throw DocumentsFailure("PROVIDER_UNAVAILABLE")
            } catch (e: DocumentsFailure) { throw e }
            catch (_: SecurityException) { throw DocumentsFailure("PERMISSION_REVOKED") }
            catch (_: Exception) { throw DocumentsFailure("WRITE_UNCERTAIN") }
        }
        val found = children(tree, segment.id).filter {
            it.name.startsWith("anchor-")
        }
        if (found.size != 1 || found.single().name != name ||
            !read(tree, found.single().id, 4096).contentEquals(payload)) {
            throw DocumentsFailure("ARCHIVE_ANCHOR_CONFLICT")
        }
    }

    private fun workspaceEnsureAnchor(
        tree: Uri, segment: Node, target: WorkspaceFileLedger.Target,
        parent: WorkspaceFileLedger.Head
    ) {
        val expected = try { WorkspaceHistorySegments.fromParent(target, parent) }
            catch (_: IllegalArgumentException) {
                throw DocumentsFailure("ARCHIVE_PARENT_CONFLICT")
            }
        writeArchiveAnchor(tree, segment, expected)
        val anchor = child(tree, segment.id,
            WorkspaceHistorySegments.anchorName(expected))
            ?: throw DocumentsFailure("ARCHIVE_ANCHOR_CONFLICT")
        try {
            WorkspaceHistorySegments.verifyAnchor(target, parent, expected.segment,
                listOf(WorkspaceHistorySegments.AnchorFile(anchor.name,
                    read(tree, anchor.id, 4096).toString(Charsets.UTF_8))))
        } catch (_: IllegalArgumentException) {
            throw DocumentsFailure("ARCHIVE_ANCHOR_CONFLICT")
        }
    }

    private data class WorkspaceHistoryInventory(
        val head: WorkspaceFileLedger.Head?,
        val heads: List<WorkspaceFileLedger.Head>,
        val stages: List<WorkspaceOrphanRecovery.Stage>,
        val markerCount: Int,
        val segmentCount: Int
    )

    /**
     * SAF-only reconstruction. Each directory is capped at 256 markers; even
     * after private preferences are lost, all segments and hash links are
     * read in order and never selected using modification timestamps.
     */
    private fun workspaceHistoryInventory(
        tree: Uri, ledger: Node?, target: WorkspaceFileLedger.Target,
        maxSegmentInclusive: Int? = null
    ): WorkspaceHistoryInventory {
        if (ledger == null) return WorkspaceHistoryInventory(null,
            emptyList(), emptyList(), 0, 0)
        val paths = listOf(0 to ledger) + workspaceHistoryFolders(tree, ledger)
            .filter { maxSegmentInclusive == null ||
                it.first <= maxSegmentInclusive }
        val heads = ArrayList<WorkspaceFileLedger.Head>()
        val stages = ArrayList<WorkspaceOrphanRecovery.Stage>()
        var previous: WorkspaceFileLedger.Head? = null
        var markerCount = 0
        for ((index, folder) in paths) {
            val all = children(tree, folder.id)
            val named = all.filter { WorkspaceFileLedger.isPossibleMarker(it.name) }
            if (named.size > WorkspaceHistorySegments.PER_SEGMENT)
                throw DocumentsFailure("HISTORY_LIMIT")
            val records = named.map { file ->
                val raw = read(tree, file.id, 4096)
                val body = try {
                    Charsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(raw)).toString()
                } catch (_: Exception) { throw DocumentsFailure("HEAD_CHAIN_CONFLICT") }
                WorkspaceFileLedger.FileRecord(file.name, body)
            }
            try {
                if (index == 0) {
                    previous = WorkspaceFileLedger.resolve(target, records)
                } else {
                    val anchor = all.filter { it.name.startsWith("anchor-") }
                        .map { file ->
                            val raw = read(tree, file.id, 4096)
                            WorkspaceHistorySegments.AnchorFile(file.name,
                                raw.toString(Charsets.UTF_8))
                        }
                    WorkspaceHistorySegments.verifyAnchor(target, previous,
                        index, anchor)
                    val newest = WorkspaceHistorySegments.resolveOverflow(
                        target, index, previous, records)
                    if (named.isEmpty() && index != paths.last().first)
                        throw DocumentsFailure("ARCHIVE_SEGMENT_GAP")
                    previous = newest
                }
                heads.addAll(records.map(WorkspaceFileLedger::decode))
            } catch (e: DocumentsFailure) { throw e }
            catch (_: IllegalArgumentException) {
                throw DocumentsFailure("HEAD_CHAIN_CONFLICT")
            }
            markerCount += named.size
            stages.addAll(all.filter { WorkspaceFileLedger.isStageFile(it.name) }
                .map { WorkspaceOrphanRecovery.Stage(index, it.name, it.id) })
        }
        return WorkspaceHistoryInventory(previous, heads, stages,
            markerCount, paths.size - 1)
    }

    private fun workspaceTargetSegment(
        target: WorkspaceFileLedger.Target,
        head: WorkspaceFileLedger.Head?
    ): Int {
        if (head != null && target.sourceRevision <= head.entry.sourceRevision) {
            if (target.sourceRevision != head.entry.sourceRevision ||
                target.sourceHash != head.entry.sourceHash ||
                target.formatVersion != head.entry.formatVersion)
                throw DocumentsFailure("STALE_HEAD")
            return WorkspaceHistorySegments.segment(head.entry.generation)
        }
        return try { WorkspaceHistorySegments.nextSegmentIndex(head) }
            catch (_: IllegalArgumentException) { throw DocumentsFailure("HISTORY_LIMIT") }
    }

    private fun workspaceHead(
        tree: Uri, directory: Node?, target: WorkspaceFileLedger.Target
    ): WorkspaceFileLedger.Head? =
        workspaceHistoryInventory(tree, directory, target).head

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
        val ledger = workspaceLedgerFolder(tree, root, target, true)
            ?: throw DocumentsFailure("LEDGER_UNAVAILABLE")
        val oldHead = workspaceHead(tree, ledger, target)
        val segmentIndex = workspaceTargetSegment(target, oldHead)
        val directory = workspaceSegmentFolder(tree, ledger, target,
            segmentIndex, false) ?: workspaceSegmentFolder(tree, ledger,
                target, segmentIndex, true, oldHead)
            ?: throw DocumentsFailure("ARCHIVE_SEGMENT_MISSING")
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
        val ledger = workspaceLedgerFolder(tree, root, target, false)
            ?: throw DocumentsFailure("STAGE_MISSING")
        val before = workspaceHead(tree, ledger, target)
        val segmentIndex = workspaceTargetSegment(target, before)
        val directory = workspaceSegmentFolder(tree, ledger, target,
            segmentIndex, false) ?: throw DocumentsFailure("STAGE_MISSING")
        val data = workspaceStageBytes(tree, directory, target, contentSha256)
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
                "state" to "observed_head", "unchanged" to (existingMarker != null))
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
        val ledger = workspaceLedgerFolder(tree, root, target, false)
        var code: String? = null
        val history = try { workspaceHistoryInventory(tree, ledger, target) }
            catch (e: DocumentsFailure) {
                code = e.code
                null
            }
        val head = history?.head
        val stages = history?.stages ?: emptyList()
        val pending = prefs.contains(workspacePendingKey(target)) ||
            prefs.contains(workspacePublishKey(target))
        if (code == null && stages.any {
            WorkspaceOrphanRecovery.stageHash(it.name) == null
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
        val stableHash = stable?.let {
            sha(read(tree, it.id, WorkspaceFileLedger.MAX_BYTES))
        }
        if (code == null && head != null) {
            if (stableHash == null) code = "STABLE_MISSING"
            else if (head.entry.contentSha256 != stableHash)
                code = "STABLE_CHANGED_CONFLICT"
            else {
                try {
                    val actualTarget = target.copy(
                        sourceRevision = head.entry.sourceRevision,
                        sourceHash = head.entry.sourceHash,
                        formatVersion = head.entry.formatVersion
                    )
                    val index = WorkspaceHistorySegments.segment(
                        head.entry.generation)
                    val dir = ledger?.let { workspaceSegmentFolder(
                        tree, it, target, index, false) }
                        ?: throw DocumentsFailure("STAGE_MISSING")
                    workspaceStageBytes(tree, dir, actualTarget,
                        head.entry.contentSha256)
                } catch (e: DocumentsFailure) { code = e.code }
            }
        } else if (code == null && stable != null) {
            code = "UNTRACKED_STABLE_FILE"
        }

        val sample = if (history == null) emptyList()
            else WorkspaceOrphanRecovery.classify(target,
                stages.take(32), history.heads, pending)
        val orphanSample = sample.filter {
            it.kind != WorkspaceOrphanRecovery.Kind.REFERENCED
        }
        val state = when {
            code != null -> "conflict"
            pending -> "partial"
            head != null -> "staged"
            stages.isNotEmpty() -> "staged"
            else -> "legacy_authority"
        }
        return WorkspaceFileLedger.receipt(target, state,
            stableHash ?: head?.entry?.contentSha256, head, code) +
            mapOf("stableFilePresent" to (stable != null),
                "stableObservedSha256" to stableHash,
                "pendingRecovery" to pending,
                "stageCount" to stages.size,
                "headCount" to (history?.markerCount ?: 0),
                "archiveSegments" to (history?.segmentCount ?: 0),
                "archiveMode" to if ((history?.segmentCount ?: 0) > 0)
                    "append_only_anchored" else "legacy_flat",
                "stageNames" to stages.take(32).map { it.name },
                "headNames" to (history?.heads ?: emptyList()).takeLast(32)
                    .map { it.fileName },
                "orphanPreview" to orphanSample.take(16).map { it.wire() },
                "orphanCountAtLeast" to orphanSample.size,
                "truncated" to (stages.size > 32 ||
                    (history?.markerCount ?: 0) > 32),
                "headCurrentSourceRevision" to head?.entry?.sourceRevision,
                "fileObservationMatchesHead" to (head != null &&
                    stableHash == head.entry.contentSha256 && code == null),
                "authorityState" to state,
                "authorityActivated" to false)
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
        val ledger = workspaceLedgerFolder(tree, root, target, false)
            ?: throw DocumentsFailure("STAGE_MISSING")
        val reportHead = workspaceHead(tree, ledger, target)
            ?: throw DocumentsFailure("HEAD_MISSING")
        val index = WorkspaceHistorySegments.segment(reportHead.entry.generation)
        val dir = workspaceSegmentFolder(tree, ledger, target, index, false)
            ?: throw DocumentsFailure("STAGE_MISSING")
        if (!workspaceStageBytes(tree, dir, target, hash).contentEquals(bytes))
            throw DocumentsFailure("STAGE_CHANGED")
        return report + mapOf("content" to bytes, "state" to "observed_bytes",
            "authorityState" to "staged")
    }

    /**
     * A crash after creating a new segment folder but before writing its
     * anchor leaves a visible orphan. With explicit confirmation and the
     * preceding full segment's exact hash, repair by CREATE ONLY. No marker
     * or data file is removed; existing anchors are never overwritten.
     */
    @Synchronized override fun workspaceRepairArchiveAnchor(
        target: WorkspaceFileLedger.Target, segment: Int,
        expectedParentSha256: String, userConfirmed: Boolean
    ): Map<String, Any?> = synchronized(workspaceLedgerLock) {
        if (!userConfirmed) throw DocumentsFailure("CONFIRMATION_REQUIRED")
        try { target.validate() }
        catch (_: IllegalArgumentException) { throw DocumentsFailure("INVALID_TARGET") }
        if (segment !in 1..WorkspaceHistorySegments.MAX_SEGMENTS ||
            !Regex("[0-9a-f]{64}").matches(expectedParentSha256))
            throw DocumentsFailure("INVALID_ARCHIVE_REPAIR")
        val (tree, root) = workspaceRoot(true)
        val ledger = workspaceLedgerFolder(tree, root, target, false)
            ?: throw DocumentsFailure("LEDGER_UNAVAILABLE")
        val prefix = workspaceHistoryInventory(tree, ledger, target,
            segment - 1)
        val preceding = prefix.head
            ?: throw DocumentsFailure("ARCHIVE_PARENT_MISSING")
        if (preceding.entry.generation !=
                WorkspaceHistorySegments.previousGeneration(segment) ||
            preceding.sha256 != expectedParentSha256)
            throw DocumentsFailure("ARCHIVE_PARENT_CONFLICT")
        val dir = workspaceSegmentFolder(tree, ledger, target, segment, false)
            ?: throw DocumentsFailure("ARCHIVE_SEGMENT_MISSING")
        val observed = children(tree, dir.id)
        if (observed.any {
            WorkspaceFileLedger.isPossibleMarker(it.name) ||
                !(WorkspaceFileLedger.isStageFile(it.name) ||
                  it.name.startsWith("anchor-"))
        }) throw DocumentsFailure("ARCHIVE_REPAIR_REQUIRES_REVIEW")
        workspaceEnsureAnchor(tree, dir, target, preceding)
        val repaired = workspaceHistoryInventory(tree, ledger, target)
        return@synchronized mapOf(
            "state" to "archive_anchor_verified",
            "module" to target.module, "nativeId" to target.nativeId,
            "logicalPath" to target.logicalPath,
            "segment" to segment,
            "parentSha256" to preceding.sha256,
            "lastObservedGeneration" to repaired.head?.entry?.generation,
            "originalsPreserved" to true,
            "authorityState" to "staged",
            "authorityActivated" to false,
            "providerCasGuaranteed" to false
        )
    }

    /**
     * Read-only, paginated conflict/orphan inventory. No deletion/adoption.
     * A corrupt history still exposes untrusted artifacts for preservation,
     * but never offers an automatic observed-head replay.
     */
    @Synchronized override fun workspaceInspectRecovery(
        target: WorkspaceFileLedger.Target, offset: Int
    ): Map<String, Any?> {
        try { target.validate() }
        catch (_: IllegalArgumentException) { throw DocumentsFailure("INVALID_TARGET") }
        if (offset !in 0..100000) throw DocumentsFailure("INVALID_CURSOR")
        val (tree, root) = workspaceRoot(false)
        val ledger = workspaceLedgerFolder(tree, root, target, false)
            ?: return mapOf("state" to "none", "authority" to "none",
                "entries" to emptyList<Any>(), "nextOffset" to null)
        var conflict: String? = null
        val history = try { workspaceHistoryInventory(tree, ledger, target) }
            catch (e: DocumentsFailure) {
                conflict = e.code
                null
            }
        val stages = if (history != null) history.stages else {
            (listOf(0 to ledger) + workspaceHistoryFolders(tree, ledger))
                .flatMap { (index, dir) ->
                    children(tree, dir.id)
                        .filter {
                            WorkspaceFileLedger.isStageFile(it.name) ||
                                WorkspaceFileLedger.isPossibleMarker(it.name) ||
                                it.name.startsWith("anchor-")
                        }
                        .map { WorkspaceOrphanRecovery.Stage(index, it.name, it.id) }
                }
        }
        val pending = prefs.contains(workspacePendingKey(target)) ||
            prefs.contains(workspacePublishKey(target))
        val page = stages.sortedWith(compareBy<WorkspaceOrphanRecovery.Stage> {
            it.segment }.thenBy { it.name }).drop(offset).take(16)
        val classifications = WorkspaceOrphanRecovery.classify(target,
            page, history?.heads ?: emptyList(), pending)
        // Hash only the selected page's observed bytes. Filename hashes are
        // untrusted until this read; partial files remain visible, not deleted.
        val observed = page.associate { stage ->
            val digest = try {
                sha(read(tree, stage.documentId, WorkspaceFileLedger.MAX_BYTES))
            } catch (_: Exception) { null }
            (stage.segment to stage.name) to digest
        }
        return mapOf(
            "state" to if (conflict != null) "conflict"
                else if (pending) "pending_recovery"
                else if (classifications.any {
                    it.kind != WorkspaceOrphanRecovery.Kind.REFERENCED
                }) "needs_review" else "observed",
            "module" to target.module, "nativeId" to target.nativeId,
            "logicalPath" to target.logicalPath,
            "authority" to "none",
            "errorCode" to conflict,
            "entries" to classifications.map { entry ->
                val actual = observed[entry.segment to entry.name]
                val same = actual != null &&
                    actual == entry.expectedSha256
                val allowed = when {
                    actual == null -> listOf("inspect")
                    conflict != null || !same ->
                        listOf("inspect", "preserve_copy")
                    else -> entry.actions
                }
                entry.wire() + mapOf(
                    "observedSha256" to actual,
                    "nameDigestMatchesBytes" to same,
                    "allowedActions" to allowed
                )
            },
            "nextOffset" to if (offset + page.size < stages.size)
                offset + page.size else null,
            "observedCount" to stages.size,
            "pendingRecovery" to pending,
            "deletionAllowed" to false,
            "autoAdoptAllowed" to false,
            "sourceRevisionChecked" to false,
            "providerCasGuaranteed" to false
        )
    }

    /**
     * Explicit user-confirmed byte-for-byte preservation of one candidate or
     * externally edited stable file into a separate per-entity Recovery folder.
     * The source is NEVER renamed, deleted, overwritten or auto-promoted.
     */
    @Synchronized override fun workspacePreserveOrphan(
        target: WorkspaceFileLedger.Target, segment: Int, artifactName: String,
        expectedSha256: String, userConfirmed: Boolean
    ): Map<String, Any?> = synchronized(workspaceLedgerLock) {
        try {
            target.validate()
            WorkspaceOrphanRecovery.validateCopyRequest(
                artifactName, expectedSha256, userConfirmed)
        } catch (e: IllegalArgumentException) {
            throw DocumentsFailure(e.message ?: "INVALID_RECOVERY_REQUEST")
        }
        val (tree, root) = workspaceRoot(true)
        val ledger = workspaceLedgerFolder(tree, root, target, false)
            ?: throw DocumentsFailure("LEDGER_UNAVAILABLE")
        val selected: Node = if (segment == -1) {
            if (artifactName != target.logicalPath.substringAfterLast("/"))
                throw DocumentsFailure("INVALID_RECOVERY_TARGET")
            val parent = workspaceStableParent(tree, root, target, false)
                ?: throw DocumentsFailure("STABLE_MISSING")
            child(tree, parent.id, artifactName)
                ?: throw DocumentsFailure("STABLE_MISSING")
        } else {
            if (!WorkspaceFileLedger.isStageFile(artifactName) &&
                !WorkspaceFileLedger.isPossibleMarker(artifactName) &&
                !artifactName.startsWith("anchor-"))
                throw DocumentsFailure("INVALID_RECOVERY_TARGET")
            val folder = workspaceSegmentFolder(tree, ledger, target,
                segment, false) ?: throw DocumentsFailure("RECOVERY_FILE_MISSING")
            val candidates = children(tree, folder.id).filter {
                it.name == artifactName
            }
            if (candidates.size != 1) throw DocumentsFailure(
                if (candidates.isEmpty()) "RECOVERY_FILE_MISSING"
                else "RECOVERY_FILE_AMBIGUOUS")
            candidates.single()
        }
        val bytes = read(tree, selected.id, WorkspaceFileLedger.MAX_BYTES)
        if (sha(bytes) != expectedSha256)
            throw DocumentsFailure("RECOVERY_SOURCE_CHANGED")
        val recovery = folder(tree, ledger, "Recovery", true)
        val copyName = WorkspaceOrphanRecovery.preservedName(expectedSha256)
        val existing = child(tree, recovery.id, copyName)
        val saved = existing ?: createFile(tree, recovery, copyName)
        if (existing == null) {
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
        val rechecked = child(tree, recovery.id, copyName)
            ?: throw DocumentsFailure("RECOVERY_COPY_MISSING")
        if (rechecked.id != saved.id ||
            sha(read(tree, saved.id, WorkspaceFileLedger.MAX_BYTES)) != expectedSha256 ||
            sha(read(tree, selected.id, WorkspaceFileLedger.MAX_BYTES)) != expectedSha256) {
            throw DocumentsFailure("RECOVERY_READBACK_MISMATCH")
        }
        return@synchronized WorkspaceOrphanRecovery.preservationReceipt(
            target, expectedSha256, artifactName, existing != null) +
            mapOf("copyName" to copyName, "candidateSegment" to segment,
                "copyReadbackVerified" to true,
                "originalChangedDuringCopy" to false)
    }

    /**
     * Re-stage a specific orphan only if its full bytes and original source
     * revision/hash are still the *caller's* current expected source. This
     * never commits observed head and never establishes file authority.
     */
    @Synchronized override fun workspaceRetryOrphanStage(
        target: WorkspaceFileLedger.Target, segment: Int,
        artifactName: String, expectedSha256: String,
        userConfirmed: Boolean
    ): Map<String, Any?> = synchronized(workspaceLedgerLock) {
        try {
            target.validate()
            WorkspaceOrphanRecovery.validateCopyRequest(
                artifactName, expectedSha256, userConfirmed)
        } catch (e: IllegalArgumentException) {
            throw DocumentsFailure(e.message ?: "INVALID_RECOVERY_REQUEST")
        }
        if (segment < 0 || WorkspaceOrphanRecovery.stageRevision(artifactName)
            != target.sourceRevision ||
            WorkspaceOrphanRecovery.stageHash(artifactName) != expectedSha256)
            throw DocumentsFailure("ORPHAN_SOURCE_NOT_CURRENT")
        val (tree, root) = workspaceRoot(true)
        val ledger = workspaceLedgerFolder(tree, root, target, false)
            ?: throw DocumentsFailure("LEDGER_UNAVAILABLE")
        val head = workspaceHead(tree, ledger, target)
        val expectedSegment = workspaceTargetSegment(target, head)
        if (expectedSegment != segment)
            throw DocumentsFailure("ORPHAN_NOT_CURRENT_SEGMENT")
        val folder = workspaceSegmentFolder(tree, ledger, target, segment,
            false) ?: throw DocumentsFailure("RECOVERY_FILE_MISSING")
        val file = child(tree, folder.id, artifactName)
            ?: throw DocumentsFailure("RECOVERY_FILE_MISSING")
        val bytes = read(tree, file.id, WorkspaceFileLedger.MAX_BYTES)
        if (sha(bytes) != expectedSha256)
            throw DocumentsFailure("RECOVERY_SOURCE_CHANGED")
        val staged = workspaceStageImmutable(target, bytes)
        return@synchronized staged + mapOf(
            "state" to "orphan_restaged",
            "authorityState" to "staged",
            "sourceRevisionChecked" to false,
            "requiresSourceRecheckBeforeCommit" to true,
            "originalPreserved" to true,
            "authorityActivated" to false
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
