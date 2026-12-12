package dev.omniflow.notes

import dev.omniflow.omniflow.content.*
import dev.omniflow.omniflow.content.OpenNotePrimaryChain as Chain
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.util.UUID

/** The UI always names the content it saw. Never update from a list position. */
internal data class NoteRef(val id: String, val head: String, val trashed: Boolean)
internal data class Draft(val title: String = "", val body: String = "", val tags: String = "")
internal data class Note(
    val ref: NoteRef,
    val revision: Long,
    val title: String,
    val body: String,
    val tags: List<String>,
    val created: Long,
    val updated: Long,
    val pinned: Boolean,
    val archivedAt: Long?,
    val origin: Origin? = null,
) {
    val archived get() = archivedAt != null
    fun draft() = Draft(title, body, tags.joinToString("，"))
}
internal enum class Scope(val caption: String) {
    ACTIVE("全部"), PINNED("已固定"), ARCHIVED("归档"), TRASH("回收站")
}
internal data class Row(
    val ref: NoteRef, val title: String, val summary: String, val tags: List<String>,
    val updated: Long, val pinned: Boolean, val archived: Boolean, val imported: Boolean = false
) {
    fun inScope(scope: Scope) = when (scope) {
        Scope.ACTIVE -> !ref.trashed && !archived
        Scope.PINNED -> !ref.trashed && !archived && pinned
        Scope.ARCHIVED -> !ref.trashed && archived
        Scope.TRASH -> ref.trashed
    }
}
internal data class Catalog(val rows: List<Row>, val unreadable: Int)
internal class Conflict : IOException("Notes revision changed")
internal enum class Change { PIN, ARCHIVE }
internal fun interface Publisher { fun move(source: File, target: File) }

/**
 * App-private Notes/Fresh, with one immutable Markdown + primary-marker chain per ID.
 * The commit marker is written last. Soft deletion only renames the containing directory.
 * All public operations are serialized across windows of this single-process app.
 */
internal class NoteStore(
    private val root: File,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val publisher: Publisher = atomicRename
) {
    companion object {
        private val lock = Any()
        private val atomicRename = Publisher { from, to ->
            if (to.exists() || !from.renameTo(to)) throw IOException("Cannot publish note")
        }
        private const val MARKER_BYTES = 4096
        private const val MARKDOWN_BYTES = ContentContract.MAX_BODY_BYTES + 128 * 1024
        private const val EDITOR_LIMIT = 30000
    }

    private data class Verified(val note: Note, val head: Chain.Head)
    private fun area(trashed: Boolean) = File(root, if (trashed) "Trash" else "Fresh")
    private fun location(id: String, trash: Boolean): File {
        require(id == ContentContract.uuid(id))
        return File(area(trash), id)
    }
    private fun ensureDir(dir: File) {
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Workspace unavailable")
    }
    private fun children(dir: File): List<File> {
        if (!dir.exists()) return emptyList()
        return dir.listFiles()?.toList() ?: throw IOException("Cannot list workspace")
    }
    private fun readText(file: File, max: Int): String {
        val length = file.length()
        if (!file.isFile || length !in 1..max.toLong()) throw IOException("Invalid note file")
        val bytes = ByteArray(length.toInt())
        file.inputStream().use { input ->
            var offset = 0
            while (offset < bytes.size) {
                val count = input.read(bytes, offset, bytes.size - offset)
                if (count <= 0) throw IOException("Short read")
                offset += count
            }
            if (input.read() != -1) throw IOException("File changed")
        }
        return Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
    }

    private fun publish(file: File, value: String, max: Int) {
        // An interrupted write can leave an unreferenced payload. Reuse only identical bytes.
        if (file.exists()) {
            if (readText(file, max) != value) throw Conflict()
            return
        }
        val bytes = value.toByteArray(Charsets.UTF_8)
        if (bytes.size > max) throw IOException("Payload too large")
        val temp = File.createTempFile(".stage-", ".part", file.parentFile)
        try {
            FileOutputStream(temp).use {
                it.write(bytes)
                it.fd.sync()
            }
            if (readText(temp, max) != value) throw IOException("Write verification failed")
            publisher.move(temp, file)
        } finally {
            // Only our temporary file can be removed. Never purge committed user data.
            if (temp.exists()) temp.delete()
        }
    }

    private fun verify(dir: File, id: String, trashed: Boolean): Verified {
        require(ContentContract.uuid(id) == id)
        val markers = children(dir).filter { Chain.isMarkerLike(it.name, id) }
        require(markers.size in 1..Chain.MAX_REVISIONS)
        val head = Chain.resolve(id, markers.map { Chain.File(it.name, readText(it, MARKER_BYTES)) })
            ?: throw IOException("Missing head")
        val record = head.record
        val raw = readText(File(dir, record.markdownName), MARKDOWN_BYTES)
        require(ContentContract.sha256(raw) == record.markdownSha256)
        val snapshot = OpenNotePortableReader.parse(raw)
        require(snapshot.id == id && snapshot.revision == record.noteRevision &&
            snapshot.bodyHash == record.bodySha256)
        val meta = snapshot.metadata
        val sources = meta.getValue("sources") as List<*>
        val origin = if (sources.isEmpty()) {
            require(snapshot.bodyFormat == "markdown" && meta["sourceLabel"] == "")
            null
        } else {
            val source = sources.single() as Map<*,*>
            require(snapshot.bodyFormat == "plain" && source["owner"] == "browser" &&
                source["originalUrl"] == null && meta["originUrl"] == null &&
                source["sourceRevision"] == BrowserClip.SCHEMA && source["capturedAt"] == meta["createdAt"])
            Origin(source["sourceKey"] as String,meta["sourceLabel"] as String).also {
                require(it.noteId == id)
            }
        }
        val note = Note(
            NoteRef(id, head.sha256, trashed), snapshot.revision,
            snapshot.title, snapshot.body, (meta.getValue("tags") as List<*>).map { it as String },
            meta.getValue("createdAt") as Long, meta.getValue("updatedAt") as Long,
            meta.getValue("favorite") as Boolean, meta["archivedAt"] as Long?, origin
        )
        return Verified(note, head)
    }

    private fun requireCurrent(ref: NoteRef): Verified {
        val path = location(ref.id, ref.trashed)
        if (!path.isDirectory || location(ref.id, !ref.trashed).exists()) throw Conflict()
        val item = verify(path, ref.id, ref.trashed)
        if (item.note.ref != ref) throw Conflict()
        return item
    }

    fun read(ref: NoteRef): Note = synchronized(lock) { requireCurrent(ref).note }

    private fun commit(dir: File, id: String, previous: Verified?, draft: Draft,
                       pinned: Boolean, archivedAt: Long?, initialClip: BrowserClip? = null): Note {
        require(draft.body.length <= EDITOR_LIMIT) { "EDITOR_TOO_LARGE" }
        val prev = previous?.note
        val origin = prev?.origin ?: initialClip?.origin
        val format = if (origin == null) "markdown" else "plain"
        // Preserve checked file content verbatim on import and flag-only changes.
        // User edits always use the ordinary content contract.
        val title: String
        val body: String
        val tagNames: List<String>
        if (initialClip != null) {
            require(prev == null && initialClip.origin.noteId == id)
            title = initialClip.title
            body = initialClip.text
            tagNames = emptyList()
        } else if (prev != null && draft == prev.draft()) {
            title = prev.title
            body = prev.body
            tagNames = prev.tags
        } else {
            val tags = draft.tags.split(',', '，').map { it.trim() }.filter { it.isNotEmpty() }
            val validated = ContentContract.validate(ContentDraft(
                kind = ContentKind.NOTE, title = draft.title, body = draft.body,
                bodyState = BodyState.USER_AUTHORED, coverage = BodyCoverage.FULL,
                bodyFormat = format, tags = tags
            ))
            title = validated.title
            body = validated.body
            tagNames = validated.tags.map { it.display }
        }
        if (prev != null && title == prev.title && body == prev.body &&
            tagNames == prev.tags && prev.pinned == pinned && prev.archivedAt == archivedAt) return prev

        val revision = (prev?.revision ?: 0L) + 1
        val now = maxOf(0L, clock(), (prev?.updated ?: -1L) + 1L)
        val created = prev?.created ?: now
        val sources = if (origin == null) emptyList() else listOf(mapOf(
            "owner" to "browser", "sourceKey" to origin.key, "sourceRevision" to BrowserClip.SCHEMA,
            "capturedAt" to created, "originalUrl" to null
        ))
        val metadata = mapOf<String, Any?>(
            "kind" to "note", "bodyFormat" to format, "createdAt" to created,
            "updatedAt" to now, "archivedAt" to archivedAt, "readAt" to null,
            "favorite" to pinned, "inboxPending" to false, "sourceLabel" to origin?.label.orEmpty(),
            "originUrl" to null, "tags" to tagNames, "sources" to sources,
            "relations" to emptyList<Any>()
        )
        val markdown = OpenNoteMarkdown.renderV2(id, revision, title, body, metadata)
        val record = Chain.next(id, previous?.head, ContentContract.sha256(markdown), ContentContract.sha256(body))
        val payload = File(dir, record.markdownName)
        publish(payload, markdown, MARKDOWN_BYTES)
        val reread = readText(payload, MARKDOWN_BYTES)
        if (reread != markdown || OpenNotePortableReader.parse(reread).bodyHash != record.bodySha256)
            throw IOException("Payload verification failed")
        val marker = Chain.encode(record)
        val markerName = Chain.markerName(record)
        Chain.decode(Chain.File(markerName, marker))
        publish(File(dir, markerName), marker, MARKER_BYTES)
        val reopened = verify(dir, id, false)
        if (reopened.head.record != record) throw Conflict()
        return reopened.note
    }

    fun create(draft: Draft): Note = synchronized(lock) {
        createNew(UUID.randomUUID().toString(),draft,null)
    }

    /** Read-only. Always check both locations, including after an edit, rename or soft delete. */
    fun original(clip: BrowserClip): Note? = synchronized(lock) {
        val id = clip.origin.noteId
        val live = location(id,false)
        val deleted = location(id,true)
        if (!live.exists() && !deleted.exists()) return@synchronized null
        try {
            require(live.exists() != deleted.exists())
            val inTrash = deleted.exists()
            val n = verify(if (inTrash) deleted else live,id,inTrash).note
            require(n.origin?.key == clip.origin.key)
            n
        } catch (_: Exception) {
            // Never import another copy when we cannot verify the matching file.
            throw ClipFailure(ClipIssue.DAMAGED)
        }
    }

    fun importClip(clip: BrowserClip): Note = synchronized(lock) {
        // Recheck inside the same critical section as publication, never rely only on preview.
        original(clip)?.let { throw AlreadyImported(it) }
        createNew(clip.origin.noteId,Draft(clip.title,clip.text),clip)
    }

    private fun createNew(id: String, draft: Draft, initialClip: BrowserClip?): Note {
        ensureDir(area(false))
        val target = location(id, false)
        if (target.exists() || location(id, true).exists()) throw Conflict()
        val stage = File(area(false), ".creating-" + UUID.randomUUID())
        if (!stage.mkdir()) throw IOException("Cannot stage a new note")
        return try {
            val note = commit(stage, id, null, draft, false, null, initialClip)
            publisher.move(stage, target)
            requireCurrent(note.ref).note
        } finally {
            // Only this private, randomly named unpublished directory can be removed.
            // If rename succeeded, the staging path no longer exists.
            if (stage.exists()) stage.deleteRecursively()
        }
    }

    fun update(ref: NoteRef, draft: Draft): Note = synchronized(lock) {
        val current = requireCurrent(ref)
        if (ref.trashed || current.note.archived) throw Conflict()
        commit(location(ref.id, false), ref.id, current, draft, current.note.pinned, null)
    }

    fun change(ref: NoteRef, change: Change): Note = synchronized(lock) {
        val verified = requireCurrent(ref)
        val note = verified.note
        if (ref.trashed || (change == Change.PIN && note.archived)) throw Conflict()
        val pin = if (change == Change.PIN) !note.pinned else note.pinned
        val archive = if (change != Change.ARCHIVE) note.archivedAt
            else if (note.archived) null else maxOf(note.updated, clock())
        commit(location(ref.id, false), ref.id, verified, note.draft(), pin, archive)
    }

    fun moveToTrash(ref: NoteRef): Note = relocate(ref, true)
    fun restore(ref: NoteRef): Note = relocate(ref, false)
    private fun relocate(ref: NoteRef, toTrash: Boolean): Note = synchronized(lock) {
        if (ref.trashed == toTrash) throw Conflict()
        val current = requireCurrent(ref).note
        ensureDir(area(toTrash))
        val target = location(ref.id, toTrash)
        publisher.move(location(ref.id, ref.trashed), target)
        val restored = current.copy(ref = ref.copy(trashed = toTrash))
        requireCurrent(restored.ref).note
    }

    /** U+0130 and some other letters expand when lowercased, shifting search offsets. */
    private fun snippet(original: String, tokens: List<String>): String {
        if (tokens.isEmpty() || original.length == original.lowercase(java.util.Locale.ROOT).length)
            return PrimaryNoteSearchPolicy.snippet(original,tokens)
        val at = tokens.asSequence().map { original.indexOf(it,ignoreCase=true) }
            .firstOrNull { it >= 0 } ?: 0
        val start = maxOf(0,at-40)
        val end = minOf(original.length,start + PrimaryNoteSearchPolicy.MAX_SNIPPET_CHARS)
        return original.substring(start,end).replace('\r',' ').replace('\n',' ').replace('\t',' ').trim()
    }

    /** Sequential verification on a worker, retaining only summaries after each read. */
    fun catalog(query: String = ""): Catalog = synchronized(lock) {
        val tokens = if (query.isBlank()) emptyList() else PrimaryNoteSearchPolicy.terms(query)
        val rows = mutableListOf<Row>()
        var errors = 0
        for (trash in listOf(false, true)) {
            for (dir in children(area(trash))) {
                if (dir.name.startsWith(".creating-")) continue
                try {
                    if (location(dir.name, !trash).exists()) throw Conflict()
                    val n = verify(dir, dir.name, trash).note
                    if (tokens.isNotEmpty() && !PrimaryNoteSearchPolicy.matches(n.title, n.body, n.tags, tokens)) continue
                    val text = snippet(n.body, tokens)
                        .trimStart { it.isLowSurrogate() }.trimEnd { it.isHighSurrogate() }
                    rows.add(Row(n.ref, n.title, text, n.tags, n.updated, n.pinned, n.archived, n.origin != null))
                } catch (_: Exception) {
                    // Keep the damaged entry untouched. Partial results carry a visible warning.
                    errors++
                }
            }
        }
        Catalog(rows.sortedWith(compareByDescending<Row> { it.pinned }
            .thenByDescending { it.updated }.thenBy { it.ref.id }), errors)
    }
}
