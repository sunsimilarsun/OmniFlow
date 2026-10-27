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
internal class DocumentsWorkspace(private val context: Context) {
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
        if (prefs.getString("treeUri", null) == null) {
            return mapOf("state" to "unconfigured", "exportedCount" to count, "pendingCount" to pending, "migrationCandidates" to migration,
                "migrationPending" to migrationPending)
        }
        return try {
            val scope = access(false)
            val writable = resolver.persistedUriPermissions.any {
                it.uri == scope.tree && it.isWritePermission
            } && scope.notes.flags and DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE != 0
            mapOf("state" to if (writable) "available" else "read_only",
                "location" to (scope.root.name + "/Notes"),
                "exportedCount" to count, "pendingCount" to pending, "migrationCandidates" to migration,
                "migrationPending" to migrationPending)
        } catch (e: DocumentsFailure) {
            mapOf("state" to e.code.lowercase(Locale.ROOT),
                "exportedCount" to count, "pendingCount" to pending, "migrationCandidates" to migration,
                "migrationPending" to migrationPending)
        } catch (_: Exception) {
            mapOf("state" to "provider_unavailable",
                "exportedCount" to count, "pendingCount" to pending, "migrationCandidates" to migration,
                "migrationPending" to migrationPending)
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
                it.startsWith("migration:") || it.startsWith("migration_pending:") }) {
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

    /** On error, pending:itemId remains in private preferences for explicit retry. */
    @Synchronized fun publishNote(
        itemId: String, revision: Long, format: String, body: String
    ): Map<String, Any?> {
        val id = ContentContract.uuid(itemId)
        val ext = extension(format)
        val content = bytes(body)
        if (revision < 1) throw DocumentsFailure("INVALID_REVISION")
        if (!prefs.edit().putLong("pending:$id", revision).commit()) {
            throw DocumentsFailure("STATE_NOT_SAVED")
        }
        val scope = access(true)
        val old = projection(id)
        val name = OpenFileRevisionPolicy.noteFilename(id, format)
        val digest = sha(content)
        val file: Node
        if (old == null) {
            if (child(scope.tree, scope.notes.id, name) != null) {
                throw DocumentsFailure("FILE_CONFLICT")
            }
            file = createFile(scope.tree, scope.notes, name)
        } else {
            if (old.optString("tree") != scope.tree.toString() ||
                old.optString("workspaceId") != scope.root.id) {
                throw DocumentsFailure("MIGRATION_REQUIRED")
            }
            file = children(scope.tree, scope.notes.id)
                .singleOrNull { it.id == old.optString("documentId") }
                ?: throw DocumentsFailure("FILE_MISSING")
            // One shared policy for future file-authoritative adapters and the
            // existing explicit export path. SAF write itself is still best-effort.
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
                    prefs.edit().remove("pending:$id").commit()
                    return receipt(name, digest, revision, true)
                }
                OpenFileRevisionPolicy.Verdict.WRITE_NEW_VERSION -> Unit
                else -> throw DocumentsFailure(verdict.name)
            }
            if (file.flags and DocumentsContract.Document.FLAG_SUPPORTS_WRITE == 0) {
                throw DocumentsFailure("READ_ONLY")
            }
        }
        // SAF cannot provide atomic CAS across an external editor's concurrent writes.
        // Preflight hash protects ordinary updates; verification catches many failures.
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
        val revisions = directory.mapNotNull { file ->
            val parsed = OpenNoteMigrationPolicy.parseName(file.name)
            if (parsed?.id == id) parsed to file else null
        }
        if (revisions.isEmpty()) return mapOf("state" to "not_found", "itemId" to id)
        val highest = revisions.maxOf { it.first.revision }
        val latest = revisions.filter { it.first.revision == highest }
        var snapshot: OpenNotePortableReader.Snapshot? = null
        var acceptedName: String? = null
        var acceptedSha256: String? = null
        for ((name, file) in latest) {
            val raw = read(scope.tree, file.id, maxPortableBytes)
            val digest = sha(raw)
            if (!digest.startsWith(name.digestPrefix)) {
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
