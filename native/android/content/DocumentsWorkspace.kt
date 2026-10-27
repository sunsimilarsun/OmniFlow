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
        if (prefs.getString("treeUri", null) == null) {
            return mapOf("state" to "unconfigured", "exportedCount" to count, "pendingCount" to pending)
        }
        return try {
            val scope = access(false)
            val writable = resolver.persistedUriPermissions.any {
                it.uri == scope.tree && it.isWritePermission
            } && scope.notes.flags and DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE != 0
            mapOf("state" to if (writable) "available" else "read_only",
                "location" to (scope.root.name + "/Notes"),
                "exportedCount" to count, "pendingCount" to pending)
        } catch (e: DocumentsFailure) {
            mapOf("state" to e.code.lowercase(Locale.ROOT),
                "exportedCount" to count, "pendingCount" to pending)
        } catch (_: Exception) {
            mapOf("state" to "provider_unavailable",
                "exportedCount" to count, "pendingCount" to pending)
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
            prefs.all.keys.any { it.startsWith("note:") || it.startsWith("migration:") }) {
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

    /**
     * Stage a portable Markdown migration candidate without replacing Room or
     * modifying any previously exported user document.
     *
     * The filename includes the original revision and the rendered file hash;
     * a repeated request checks bytes instead of overwriting. This is NOT a
     * source-of-truth cutover. An explicit migration verifier must promote it.
     */
    @Synchronized fun stageNoteMigration(
        itemId: String, revision: Long, title: String, body: String
    ): Map<String, Any?> {
        val id = ContentContract.uuid(itemId)
        ContentContract.requireUnicode(title)
        ContentContract.requireUnicode(body)
        val text = try { OpenNoteMarkdown.render(id, revision, title, body) }
            catch (_: IllegalArgumentException) { throw DocumentsFailure("INVALID_INPUT") }
        val content = bytes(text)
        val hash = sha(content)
        val name = OpenNoteMarkdown.candidateName(id, revision, hash)
        val scope = access(true)
        // Never overwrite another file, even one with the same name.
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
        if (sha(read(scope.tree, file.id)) != hash) {
            throw DocumentsFailure(if (existing == null) "WRITE_UNCERTAIN" else "FILE_CONFLICT")
        }
        val record = JSONObject().put("tree", scope.tree.toString())
            .put("workspaceId", scope.root.id).put("documentId", file.id)
            .put("name", name).put("sha256", hash).put("revision", revision)
            .put("state", "candidate_only")
        if (!prefs.edit().putString("migration:$id", record.toString()).commit()) {
            throw DocumentsFailure("STATE_NOT_SAVED")
        }
        return mapOf("state" to "candidate_only", "name" to name,
            "sha256" to hash, "revision" to revision,
            "unchanged" to (existing != null))
    }

    /** Reconcile a staged candidate after process death or an external edit.
     * No promotion, overwrite, deletion, or Room mutation occurs here. */
    @Synchronized fun inspectNoteMigration(itemId: String): Map<String, Any?> {
        val id = ContentContract.uuid(itemId)
        val serialized = prefs.getString("migration:$id", null)
            ?: return mapOf("state" to "not_staged", "itemId" to id)
        val record = try { JSONObject(serialized) }
            catch (_: Exception) { throw DocumentsFailure("INVALID_PROJECTION") }
        val scope = access(false)
        if (record.optString("tree") != scope.tree.toString() ||
            record.optString("workspaceId") != scope.root.id) {
            throw DocumentsFailure("MIGRATION_REQUIRED")
        }
        val expected = record.optString("sha256")
        val name = record.optString("name")
        val version = record.optLong("revision")
        if (!Regex("[0-9a-f]{64}").matches(expected) ||
            version <= 0 || name != OpenNoteMarkdown.candidateName(id, version, expected)) {
            throw DocumentsFailure("INVALID_PROJECTION")
        }
        val matches = children(scope.tree, scope.notes.id)
            .filter { it.id == record.optString("documentId") }
        if (matches.size != 1 || matches[0].name != name) {
            return mapOf("state" to "missing", "itemId" to id,
                "name" to name, "revision" to version)
        }
        val file = matches.single()
        val observed = sha(read(scope.tree, file.id))
        return mapOf("state" to if (observed == expected) "verified" else "conflict",
            "itemId" to id, "name" to name, "revision" to version,
            "expectedSha256" to expected, "actualSha256" to observed)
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
    private fun bytes(value: String): ByteArray {
        ContentContract.requireUnicode(value)
        val result = value.toByteArray(Charsets.UTF_8)
        if (result.size > 2 * 1024 * 1024 || value.any { it == '\u0000' }) {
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
    private fun read(tree: Uri, id: String): ByteArray {
        val input = resolver.openInputStream(documentUri(tree, id))
            ?: throw DocumentsFailure("PROVIDER_UNAVAILABLE")
        return input.use { stream ->
            val buffer = ByteArray(8192)
            val output = ByteArrayOutputStream()
            while (true) {
                val n = stream.read(buffer)
                if (n < 0) break
                if (n > 0) {
                    if (output.size() + n > 2 * 1024 * 1024)
                        throw DocumentsFailure("CONTENT_TOO_LARGE_OR_INVALID")
                    output.write(buffer, 0, n)
                }
            }
            output.toByteArray()
        }
    }
}
