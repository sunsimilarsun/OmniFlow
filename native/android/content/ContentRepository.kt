package dev.omniflow.omniflow.content

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.text.BreakIterator
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Callable

/**
 * Sole content write coordinator. Methods are synchronous BY DESIGN and must run on
 * ContentBridge's dedicated executor, never on the Android/Flutter UI thread.
 * Receipts and changes are committed together by Room's single SQLite transaction.
 */
internal class ContentRepository(private val database: ContentDatabase) {
    private val dao = database.contentDao()
    private val commandKey = Regex("[A-Za-z0-9][A-Za-z0-9._:-]{7,127}")
    private val relationType = Regex("[a-z][a-z0-9_]{0,31}")
    private val cursorShape = Regex("[0-9]{1,19}:[1-9][0-9]{0,18}")

    private fun bad(): Nothing = throw ContentRejected("INVALID_INPUT")
    private fun string(args: Map<String, Any?>, field: String): String =
        (args[field] as? String) ?: bad()
    private fun optionalString(args: Map<String, Any?>, field: String): String? =
        when (val value = args[field]) {
            null -> null
            is String -> value
            else -> bad()
        }
    private fun number(args: Map<String, Any?>, field: String): Long =
        when (val value = args[field]) {
            is Int -> value.toLong()
            is Long -> value
            else -> bad()
        }
    private fun optionalBoolean(args: Map<String, Any?>, field: String): Boolean? =
        when (val value = args[field]) {
            null -> null
            is Boolean -> value
            else -> bad()
        }

    private fun enumKind(value: String): ContentKind =
        try { ContentKind.valueOf(value.uppercase(Locale.ROOT)) }
        catch (_: IllegalArgumentException) { bad() }
    private fun enumState(value: String): BodyState =
        try { BodyState.valueOf(value.uppercase(Locale.ROOT)) }
        catch (_: IllegalArgumentException) { bad() }
    private fun enumCoverage(value: String): BodyCoverage =
        try { BodyCoverage.valueOf(value.uppercase(Locale.ROOT)) }
        catch (_: IllegalArgumentException) { bad() }

    private fun draft(args: Map<String, Any?>): ContentDraft {
        val input = args["content"] as? Map<*, *> ?: bad()
        val values = named(input)
        val tags = when (val raw = values["tags"]) {
            null -> emptyList()
            is List<*> -> raw.map { it as? String ?: bad() }
            else -> bad()
        }
        return ContentDraft(
            kind = enumKind(string(values, "kind")),
            title = string(values, "title"),
            body = optionalString(values, "body") ?: "",
            bodyState = enumState(string(values, "bodyState")),
            coverage = enumCoverage(string(values, "bodyCoverage")),
            originUrl = optionalString(values, "originUrl"),
            sourceLabel = optionalString(values, "sourceLabel") ?: "",
            tags = tags,
            bodyFormat = optionalString(values, "bodyFormat") ?: "plain"
        )
    }

    private data class SourceInput(
        val owner: String, val key: String,
        val revision: String?
    )
    private fun source(args: Map<String, Any?>): SourceInput? {
        val raw = args["source"] ?: return null
        val map = named(raw as? Map<*, *> ?: bad())
        val owner = string(map, "owner")
        val key = string(map, "sourceKey")
        ContentContract.sourceFingerprint(owner, key) // validate original tuple; never only the hash
        val rev = optionalString(map, "sourceRevision")
        if (rev != null) {
            ContentContract.requireUnicode(rev)
            if (rev.length > 256 || rev.any { it.isISOControl() }) bad()
        }
        return SourceInput(owner, key, rev)
    }
    private data class RelationInput(val to: String, val type: String)
    private fun relationTarget(args: Map<String, Any?>): RelationInput {
        val to = ContentContract.uuid(string(args, "toItemId"))
        val type = string(args, "relationType")
        if (!relationType.matches(type)) bad()
        return RelationInput(to, type)
    }
    private fun relations(args: Map<String, Any?>): List<RelationInput> =
        when (val raw = args["relations"]) {
            null -> emptyList()
            is List<*> -> {
                if (raw.size > 64) bad()
                raw.map {
                    val value = named(it as? Map<*, *> ?: bad())
                    relationTarget(value)
                }.distinct()
            }
            else -> bad()
        }

    private fun next(revision: Long): Long {
        if (revision == Long.MAX_VALUE) throw ContentRejected("REVISION_EXHAUSTED")
        return revision + 1
    }
    private fun now(): Long = System.currentTimeMillis().coerceAtLeast(0)

    private fun rowToRecord(row: ContentItemEntity): ContentRecord {
        val draft = ContentDraft(enumKind(row.kind), row.title, row.body,
            enumState(row.bodyState), enumCoverage(row.bodyCoverage),
            row.originUrl, row.sourceLabel, dao.tags(row.itemId).map { it.displayName },
            row.bodyFormat)
        val validated = ContentContract.validate(draft)
        if (validated.bodyHash != row.bodyHash || validated.bodyFormat != row.bodyFormat)
            throw ContentRejected("DATABASE_INTEGRITY")
        return ContentRecord(row.itemId, row.revision, row.createdAt, row.updatedAt,
            validated, row.readAt, row.favorite, row.inboxPending, row.archivedAt, row.deletedAt)
    }

    private fun requireItem(id: String): ContentItemEntity {
        val row = dao.item(ContentContract.uuid(id)) ?: throw ContentRejected("ITEM_NOT_FOUND")
        if (row.deletedAt != null) throw ContentRejected("ITEM_DELETED")
        return row
    }

    private fun requireRevision(row: ContentItemEntity, expected: Long) {
        if (row.revision != expected) throw ContentRejected("REVISION_CONFLICT")
    }

    private fun replaceTags(itemId: String, tags: List<ContentTagName>) {
        dao.clearTags(itemId)
        tags.forEachIndexed { index, tag ->
            val existing = dao.tag(tag.normalized)
            val tagId = if (existing != null) existing.tagId else {
                dao.insertTag(TagEntity(UUID.randomUUID().toString(), tag.display, tag.normalized))
                dao.tag(tag.normalized)?.tagId ?: throw ContentRejected("DATABASE_INTEGRITY")
            }
            dao.insertContentTag(ContentTagEntity(itemId, tagId, index))
        }
    }

    private fun insertSource(itemId: String, input: SourceInput, originUrl: String?) {
        dao.insertSource(SourceLinkEntity(input.owner, input.key, itemId,
            now(), input.revision, originUrl))
    }

    private fun searchableFields(row: ContentItemEntity): List<String> = buildList {
        add(row.title)
        add(row.body)
        add(row.sourceLabel)
        row.originUrl?.let(::add)
        addAll(dao.tags(row.itemId).map { it.displayName })
        for (source in dao.sources(row.itemId)) {
            add(source.owner)
            add(source.sourceKey)
            source.originalUrl?.let(::add)
        }
    }


    // Derived search state only. Each FTS row and its revision marker commit
    // atomically, separately from the durable user-content/receipt transaction.
    private fun indexItem(itemId: String) {
        val row = dao.item(itemId)?.takeIf { it.deletedAt == null && it.archivedAt == null } ?: return
        val tokens = try {
            val sources = buildList {
                add(row.sourceLabel)
                row.originUrl?.let(::add)
                addAll(dao.tags(row.itemId).map { it.displayName })
                for (source in dao.sources(row.itemId)) {
                    add(source.owner)
                    add(source.sourceKey)
                    source.originalUrl?.let(::add)
                }
            }.joinToString("\n")
            ContentFtsEntity(
                row.localId,
                CjkTokenCodec.index(row.title),
                CjkTokenCodec.index(row.body),
                CjkTokenCodec.index(sources)
            )
        } catch (_: ContentRejected) {
            markIndexFailed(row)
            return
        }
        try {
            database.runInTransaction(Callable {
                // A Router share can update the content concurrently with Flutter.
                // Never mark tokens from an older revision as current.
                if (dao.item(itemId)?.revision == row.revision) {
                    dao.upsertFts(tokens)
                    dao.upsertIndexState(ContentIndexStateEntity(
                        row.itemId, row.revision, CjkTokenCodec.VERSION, "indexed"
                    ))
                }
            })
        } catch (_: Exception) {
            markIndexFailed(row)
        }
    }

    private fun markIndexFailed(row: ContentItemEntity) {
        database.runInTransaction(Callable {
            if (dao.item(row.itemId)?.revision == row.revision) {
                dao.deleteFts(row.localId)
                dao.upsertIndexState(ContentIndexStateEntity(
                    row.itemId, row.revision, CjkTokenCodec.VERSION, "failed"
                ))
            }
        })
    }

    private data class SearchIndexProgress(val pending: Boolean, val degraded: Boolean)

    /** Explicit search may backfill a small batch, never allocate every saved body. */
    private fun ensureSearchIndex(): SearchIndexProgress {
        val queue = dao.pendingIndexItemIds(CjkTokenCodec.VERSION, 32)
        val started = System.nanoTime()
        for (itemId in queue) {
            indexItem(itemId)
            if (System.nanoTime() - started >= 250_000_000L) break
        }
        return SearchIndexProgress(
            pending = dao.hasPendingIndex(CjkTokenCodec.VERSION),
            degraded = dao.hasFailedIndex(CjkTokenCodec.VERSION)
        )
    }

    private fun checkTargets(from: String, targets: List<RelationInput>) {
        for (relation in targets) {
            if (relation.to == from) bad()
            requireItem(relation.to)
        }
    }

    private fun create(args: Map<String, Any?>): Map<String, Any?> {
        ContentContract.validate(draft(args))
        val input = source(args)
        val targets = relations(args)
        if (input != null) {
            val saved = dao.source(input.owner, input.key)
            if (saved != null) {
                val existing = requireItem(saved.itemId)
                return mapOf("itemId" to existing.itemId, "revision" to existing.revision,
                    "created" to false, "sourceDuplicate" to true)
            }
        }
        val id = UUID.randomUUID().toString()
        checkTargets(id, targets)
        val record = ContentContract.create(id, draft(args), now())
        val item = record.content
        dao.insertItem(ContentItemEntity(
            itemId = record.itemId, kind = item.kind.name.lowercase(Locale.ROOT),
            title = item.title, body = item.body, bodyFormat = item.bodyFormat,
            bodyState = item.bodyState.name.lowercase(Locale.ROOT),
            bodyCoverage = item.coverage.name.lowercase(Locale.ROOT),
            originUrl = item.originUrl, sourceLabel = item.sourceLabel,
            revision = 1, bodyHash = item.bodyHash,
            createdAt = record.createdAt, updatedAt = record.updatedAt,
            readAt = null, favorite = false, inboxPending = true,
            archivedAt = null, deletedAt = null
        ))
        replaceTags(record.itemId, item.tags)
        if (input != null) insertSource(record.itemId, input, item.originUrl)
        for (relation in targets) {
            dao.insertRelation(ContentRelationEntity(record.itemId, relation.to, relation.type))
        }
        return mapOf("itemId" to id, "revision" to 1L,
            "created" to true, "sourceDuplicate" to false)
    }

    private fun update(args: Map<String, Any?>): Map<String, Any?> {
        val id = ContentContract.uuid(string(args, "itemId"))
        val expected = number(args, "expectedRevision")
        val old = requireItem(id)
        val record = rowToRecord(old)
        val changed = ContentContract.edit(record, expected, draft(args), now())
        if (changed.revision == record.revision)
            return mapOf("itemId" to id, "revision" to record.revision, "changed" to false)
        val content = changed.content
        if (dao.replaceContent(id, expected, changed.revision,
                content.kind.name.lowercase(Locale.ROOT), content.title, content.body,
                content.bodyFormat, content.bodyState.name.lowercase(Locale.ROOT), content.coverage.name.lowercase(Locale.ROOT),
                content.originUrl, content.sourceLabel, content.bodyHash, changed.updatedAt) != 1)
            throw ContentRejected("REVISION_CONFLICT")
        replaceTags(id, content.tags)
        return mapOf("itemId" to id, "revision" to changed.revision, "changed" to true)
    }

    private fun flags(args: Map<String, Any?>): Map<String, Any?> {
        val id = ContentContract.uuid(string(args, "itemId"))
        val expected = number(args, "expectedRevision")
        if (!args.containsKey("read") && !args.containsKey("favorite") &&
            !args.containsKey("inboxPending")) bad()
        val read = optionalBoolean(args, "read")
        val favorite = optionalBoolean(args, "favorite")
        val inboxPending = optionalBoolean(args, "inboxPending")
        if (read == null && favorite == null && inboxPending == null) bad()
        val record = rowToRecord(requireItem(id))
        val changed = ContentContract.setFlags(record, expected, now(), read, favorite, inboxPending)
        if (changed.revision == record.revision)
            return mapOf("itemId" to id, "revision" to record.revision, "changed" to false)
        if (dao.changeFlags(id, expected, changed.revision, changed.readAt,
                changed.favorite, changed.inboxPending, changed.updatedAt) != 1) throw ContentRejected("REVISION_CONFLICT")
        dao.carryIndexRevision(id, expected, changed.revision, CjkTokenCodec.VERSION)
        return mapOf("itemId" to id, "revision" to changed.revision, "changed" to true)
    }

    /** Notes-only archive flag, independent of read/favorite/inbox flags. */
    private fun setNoteArchived(args: Map<String, Any?>): Map<String, Any?> {
        val id = ContentContract.uuid(string(args, "itemId"))
        val expected = number(args, "expectedRevision")
        val archived = optionalBoolean(args, "archived") ?: bad()
        val old = requireItem(id)
        if (old.kind != "note") throw ContentRejected("NOT_A_NOTE")
        requireRevision(old, expected)
        if ((old.archivedAt != null) == archived)
            return mapOf("itemId" to id, "revision" to expected, "changed" to false)
        val changedRevision = next(expected)
        val clock = maxOf(now(), old.updatedAt)
        if (dao.changeNoteArchive(id, expected, changedRevision,
                if (archived) clock else null, clock) != 1)
            throw ContentRejected("REVISION_CONFLICT")
        return mapOf("itemId" to id, "revision" to changedRevision, "changed" to true)
    }

    private fun delete(args: Map<String, Any?>): Map<String, Any?> {
        val id = ContentContract.uuid(string(args, "itemId"))
        val expected = number(args, "expectedRevision")
        val old = requireItem(id)
        requireRevision(old, expected)
        val revision = next(expected)
        val clock = maxOf(now(), old.updatedAt)
        if (dao.tombstone(id, expected, revision, clock) != 1)
            throw ContentRejected("REVISION_CONFLICT")
        // Tombstone preserves audit identity, but no active tag/source/edge linkage survives.
        dao.clearSources(id)
        dao.clearTags(id)
        dao.clearRelations(id)
        return mapOf("itemId" to id, "revision" to revision, "deleted" to true)
    }

    private fun linkSource(args: Map<String, Any?>): Map<String, Any?> {
        val id = ContentContract.uuid(string(args, "itemId"))
        val expected = number(args, "expectedRevision")
        val input = source(args) ?: bad()
        val old = requireItem(id)
        requireRevision(old, expected)
        val prior = dao.source(input.owner, input.key)
        if (prior != null) {
            if (prior.itemId != id) throw ContentRejected("SOURCE_ALREADY_LINKED")
            return mapOf("itemId" to id, "revision" to old.revision, "changed" to false)
        }
        val revision = next(old.revision)
        if (dao.touch(id, expected, revision, maxOf(now(), old.updatedAt)) != 1)
            throw ContentRejected("REVISION_CONFLICT")
        insertSource(id, input, old.originUrl)
        return mapOf("itemId" to id, "revision" to revision, "changed" to true)
    }

    private fun relate(args: Map<String, Any?>): Map<String, Any?> {
        val id = ContentContract.uuid(string(args, "itemId"))
        val expected = number(args, "expectedRevision")
        val target = relationTarget(args)
        val old = requireItem(id)
        requireRevision(old, expected)
        checkTargets(id, listOf(target))
        if (dao.relation(id, target.to, target.type) != null)
            return mapOf("itemId" to id, "revision" to old.revision, "changed" to false)
        val revision = next(expected)
        if (dao.touch(id, expected, revision, maxOf(now(), old.updatedAt)) != 1)
            throw ContentRejected("REVISION_CONFLICT")
        dao.insertRelation(ContentRelationEntity(id, target.to, target.type))
        dao.carryIndexRevision(id, expected, revision, CjkTokenCodec.VERSION)
        return mapOf("itemId" to id, "revision" to revision, "changed" to true)
    }

    private fun detail(args: Map<String, Any?>): Map<String, Any?> {
        val record = rowToRecord(requireItem(string(args, "itemId")))
        val value = record.content
        return mapOf(
            "itemId" to record.itemId, "revision" to record.revision,
            "createdAt" to record.createdAt, "updatedAt" to record.updatedAt,
            "kind" to value.kind.name.lowercase(Locale.ROOT), "title" to value.title,
            "body" to value.body, "bodyFormat" to value.bodyFormat,
            "bodyHash" to value.bodyHash,
            "bodyState" to value.bodyState.name.lowercase(Locale.ROOT),
            "bodyCoverage" to value.coverage.name.lowercase(Locale.ROOT),
            "originUrl" to value.originUrl, "sourceLabel" to value.sourceLabel,
            "tags" to value.tags.map { it.display }, "readAt" to record.readAt,
            "favorite" to record.favorite, "inboxPending" to record.inboxPending,
            "archivedAt" to record.archivedAt,
            "sources" to dao.sources(record.itemId).map {
                mapOf("owner" to it.owner, "sourceKey" to it.sourceKey,
                    "sourceRevision" to it.sourceRevision, "capturedAt" to it.capturedAt,
                    "originalUrl" to it.originalUrl)
            },
            "relations" to dao.outgoing(record.itemId).map {
                mapOf("toItemId" to it.toItemId, "relationType" to it.relationType)
            }
        )
    }

    private fun cursor(updated: Long, local: Long): String =
        Base64.encodeToString((updated.toString() + ":" + local.toString())
            .toByteArray(StandardCharsets.US_ASCII), Base64.NO_WRAP or Base64.URL_SAFE or Base64.NO_PADDING)

    private fun decodeCursor(raw: String?): Pair<Long, Long>? {
        if (raw == null) return null
        if (raw.length !in 3..64 || !Regex("[A-Za-z0-9_-]+").matches(raw))
            throw ContentRejected("INVALID_CURSOR")
        val plain = try {
            String(Base64.decode(raw, Base64.NO_WRAP or Base64.URL_SAFE), StandardCharsets.US_ASCII)
        } catch (_: Exception) { throw ContentRejected("INVALID_CURSOR") }
        if (!cursorShape.matches(plain)) throw ContentRejected("INVALID_CURSOR")
        val parts = plain.split(":")
        val a = parts[0].toLongOrNull() ?: throw ContentRejected("INVALID_CURSOR")
        val b = parts[1].toLongOrNull() ?: throw ContentRejected("INVALID_CURSOR")
        if (a < 0 || b < 1 || cursor(a, b) != raw) throw ContentRejected("INVALID_CURSOR")
        return Pair(a, b)
    }

    private fun list(args: Map<String, Any?>): Map<String, Any?> {
        val limit = when (val v = args["limit"]) {
            null -> 30
            is Int -> v
            else -> bad()
        }
        if (limit !in 1..100) bad()
        val kind = optionalString(args, "kind")?.let { enumKind(it).name.lowercase(Locale.ROOT) }
        val favorite = optionalBoolean(args, "favoriteOnly") ?: false
        val unread = optionalBoolean(args, "unreadOnly") ?: false
        val inboxOnly = optionalBoolean(args, "inboxOnly") ?: false
        val archivedOnly = optionalBoolean(args, "archivedOnly") ?: false
        if (archivedOnly && kind != "note") bad()
        val tagName = optionalString(args, "tag")?.let { ContentContract.tag(it).normalized }
        val keyword = optionalString(args, "titleQuery")?.trim()?.takeIf { it.isNotEmpty() }
        if (keyword != null && (keyword.length > 128 || keyword.any { it.isISOControl() })) bad()
        val pattern = keyword?.replace("\\", "\\\\")?.replace("%", "\\%")?.replace("_", "\\_")
            ?.let { "%" + it + "%" }
        // Bounded result pages; this is SQLite LIKE, NOT an FTS index.
        val textQuery = optionalString(args, "textQuery")?.trim()?.takeIf { it.isNotEmpty() }
        if (textQuery != null) {
            ContentContract.requireUnicode(textQuery)
            if (textQuery.length > 128 || textQuery.any { it.isISOControl() }) bad()
        }
        val textPattern = textQuery?.replace("\\", "\\\\")?.replace("%", "\\%")?.replace("_", "\\_")
            ?.let { "%" + it + "%" }
        val position = decodeCursor(optionalString(args, "cursor"))
        val rows = dao.page(kind, favorite, unread, inboxOnly, archivedOnly, tagName, pattern,
            position?.first, position?.second, limit + 1, textPattern = textPattern)
        val data = rows.take(limit)
        val hasMore = rows.size > limit
        return mapOf(
            "items" to data.map {
                mapOf("itemId" to it.itemId, "kind" to it.kind, "title" to it.title,
                    "sourceLabel" to it.sourceLabel, "bodyState" to it.bodyState,
                    "bodyCoverage" to it.bodyCoverage, "revision" to it.revision,
                    "updatedAt" to it.updatedAt, "readAt" to it.readAt, "favorite" to it.favorite,
                    "inboxPending" to it.inboxPending)
            },
            "hasMore" to hasMore,
            "nextCursor" to (if (hasMore && data.isNotEmpty())
                cursor(data.last().updatedAt, data.last().localId) else null),
            "snapshotStable" to false,
            "searchScope" to (if (textPattern == null) "title_only" else "title_body_substring")
        )
    }


    private fun normalizedRange(value: String, fragment: String): Pair<Int, Int>? {
        if (fragment.isEmpty()) return null
        val exact = value.indexOf(fragment, ignoreCase = true)
        if (exact >= 0) return exact to exact + fragment.length

        // NFKC may expand a character, compose base+combining marks or affect
        // supplementary code points. Never reuse normalized UTF-16 offsets on
        // the original body. Walk original grapheme boundaries instead.
        val normalized = CjkTokenCodec.normalize(value)
        val target = CjkTokenCodec.normalize(fragment)
        val match = normalized.indexOf(target)
        if (match < 0 || target.isEmpty()) return null
        val limit = match + target.length
        val iterator = BreakIterator.getCharacterInstance(Locale.ROOT)
        iterator.setText(value)
        var segmentStart = iterator.first()
        var mappedUnits = 0
        var originalStart = -1
        var originalEnd = -1
        while (true) {
            val segmentEnd = iterator.next()
            if (segmentEnd == BreakIterator.DONE) break
            val part = CjkTokenCodec.normalize(value.substring(segmentStart, segmentEnd))
            // Context-sensitive normalization or unexpected cluster boundaries:
            // reject the anchor instead of guessing a span in the raw body.
            if (!normalized.regionMatches(mappedUnits, part, 0, part.length)) return null
            val nextUnits = mappedUnits + part.length
            if (originalStart < 0 && nextUnits > match) originalStart = segmentStart
            if (nextUnits >= limit) {
                originalEnd = segmentEnd
                break
            }
            mappedUnits = nextUnits
            segmentStart = segmentEnd
        }
        if (originalStart < 0 || originalEnd <= originalStart) return null
        return if (target in CjkTokenCodec.normalize(
                value.substring(originalStart, originalEnd)))
            originalStart to originalEnd else null
    }

    private fun hitPayload(row: ContentSearchCandidateRow, body: String, query: CjkTokenCodec.Query): Map<String, Any?> {
        val bodyMatch = query.fragments.asSequence()
            .mapNotNull { fragment -> normalizedRange(body, fragment)?.let { fragment to it } }
            .firstOrNull()
        val titleMatch = if (bodyMatch == null) query.fragments.asSequence()
            .mapNotNull { fragment -> normalizedRange(row.title, fragment)?.let { fragment to it } }
            .firstOrNull() else null
        val bodyRange = bodyMatch?.second
        val quote = if (bodyRange != null) body.substring(bodyRange.first, bodyRange.second) else null
        val before = if (bodyRange != null)
            body.substring(maxOf(0, bodyRange.first - 48), bodyRange.first) else ""
        val after = if (bodyRange != null)
            body.substring(bodyRange.second, minOf(body.length, bodyRange.second + 72)) else ""
        val snippet = when {
            quote != null -> before + quote + after
            titleMatch != null -> row.title
            else -> row.sourceLabel
        }
        return mapOf(
            "itemId" to row.itemId, "kind" to row.kind, "title" to row.title,
            "sourceLabel" to row.sourceLabel, "bodyState" to row.bodyState,
            "bodyCoverage" to row.bodyCoverage, "revision" to row.revision,
            "updatedAt" to row.updatedAt, "readAt" to row.readAt, "favorite" to row.favorite,
            "inboxPending" to row.inboxPending,
            "snippet" to snippet,
            "anchor" to if (bodyRange == null || quote == null) null else mapOf(
                "bodyHash" to row.bodyHash,
                "quote" to quote,
                "start" to bodyRange.first,
                "end" to bodyRange.second,
                "unit" to "utf16",
                "before" to before,
                "after" to after
            )
        )
    }

    private fun search(args: Map<String, Any?>): Map<String, Any?> {
        val raw = string(args, "query").trim()
        val query = CjkTokenCodec.query(raw)
        val limit = when (val value = args["limit"]) {
            null -> 30
            is Int -> value
            else -> bad()
        }
        if (limit !in 1..50) bad()
        val cursor = optionalString(args, "cursor")
        // i:<step> indicates a bounded v1->v2 index backfill continuation.
        // Candidate offsets remain decimal and never double as build commands.
        val rebuilding = cursor?.startsWith("i:") == true
        val buildStep = if (rebuilding) cursor!!.substring(2).toIntOrNull() else null
        if (rebuilding && (buildStep == null || buildStep !in 1..1000000 ||
                cursor != "i:$buildStep")) throw ContentRejected("INVALID_CURSOR")
        val start = if (rebuilding) 0 else cursor?.toIntOrNull() ?: 0
        if (start < 0 || (!rebuilding && cursor != null && start.toString() != cursor))
            throw ContentRejected("INVALID_CURSOR")
        val kind = optionalString(args, "kind")?.let { enumKind(it).name.lowercase(Locale.ROOT) }
        val excludeKind = optionalString(args, "excludeKind")
            ?.let { enumKind(it).name.lowercase(Locale.ROOT) }
        if (kind != null && excludeKind == kind) throw ContentRejected("INVALID_INPUT")
        val favorite = optionalBoolean(args, "favoriteOnly") ?: false
        val unread = optionalBoolean(args, "unreadOnly") ?: false
        val inboxOnly = optionalBoolean(args, "inboxOnly") ?: false
        val tagName = optionalString(args, "tag")?.let { ContentContract.tag(it).normalized }
        val index = ensureSearchIndex()
        if (index.pending) {
            if (buildStep == 1000000) throw ContentRejected("INVALID_CURSOR")
            // Return no partial hit set until every pending item has been indexed:
            // otherwise an empty first page could falsely imply no later match.
            return mapOf(
                "items" to emptyList<Map<String, Any?>>(),
                "hasMore" to true,
                "nextCursor" to "i:${(buildStep ?: 0) + 1}",
                "snapshotStable" to false,
                "partial" to true,
                "searchScope" to "full_text",
                "indexStatus" to "building"
            )
        }
        val verified = mutableListOf<Map<String, Any?>>()
        var scanned = 0
        var offset = start
        var rawHasMore = false
        var nextVerified = false
        val budget = 200
        // Cursor counts only candidates that have actually been processed.
        // A full candidate batch can contain more verified hits than a page:
        // advancing by the entire fetched batch silently loses those hits.
        searchLoop@ while (scanned < budget) {
            val take = minOf(50, budget - scanned)
            val rows = dao.searchCandidates(
                query.matchArgument, CjkTokenCodec.VERSION, kind, excludeKind, favorite, unread,
                inboxOnly, tagName, take, offset
            )
            if (rows.isEmpty()) {
                rawHasMore = false
                break
            }
            rawHasMore = rows.size == take
            for (row in rows) {
                // Fetch only one body at a time, after the lightweight FTS batch.
                val current = dao.item(row.itemId)
                val verifiedHit = current != null && current.revision == row.revision &&
                    current.deletedAt == null &&
                    CjkTokenCodec.verifies(query, searchableFields(current))
                if (verifiedHit && verified.size >= limit) {
                    // The lookahead was not consumed: keep its index for next page.
                    nextVerified = true
                    break@searchLoop
                }
                scanned += 1
                offset += 1
                if (verifiedHit && current != null) verified.add(hitPayload(row, current.body, query))
            }
            if (rows.size < take) {
                rawHasMore = false
                break
            }
        }
        val hasMore = nextVerified || rawHasMore
        val partial = (!nextVerified && scanned >= budget && rawHasMore) || index.degraded
        return mapOf(
            "items" to verified.take(limit),
            "hasMore" to hasMore,
            "nextCursor" to if (hasMore) offset.toString() else null,
            "snapshotStable" to false,
            "partial" to partial,
            "searchScope" to "full_text",
            "indexStatus" to if (index.degraded) "degraded" else "ready"
        )
    }

    private fun write(
        method: String, args: Map<String, Any?>, key: String?,
        action: () -> Map<String, Any?>
    ): Map<String, Any?> = synchronized(dev.omniflow.omniflow.HomeFocusNativePublisher.memoLock) {
        if (key == null || !commandKey.matches(key)) throw ContentRejected("INVALID_IDEMPOTENCY_KEY")
        database.homeSnapshotContext?.let {
            dev.omniflow.omniflow.HomeSnapshotStore.invalidateMemos(it)
        }
        val digest = ContentContract.sha256(
            "content-v1\u0000" + method + "\u0000" + CanonicalContentJson.stringify(args))
        val response = database.runInTransaction(Callable {
            val prior = dao.receipt(key)
            if (prior != null) {
                if (prior.method != method || prior.requestDigest != digest)
                    throw ContentRejected("IDEMPOTENCY_CONFLICT")
                return@Callable CanonicalContentJson.decodeObject(prior.responseJson)
            }
            val committed = action()
            database.homeJournalInTransaction()
            if (dao.advanceHomeGeneration() != 1) throw ContentRejected("REVISION_EXHAUSTED")
            dao.insertReceipt(ContentCommandReceiptEntity(
                key, method, digest, CanonicalContentJson.stringify(committed), now()))
            committed
        })
        // Search indexing is derived state. It runs only after the content+receipt
        // transaction commits, so an FTS failure can never roll back user content.
        refreshIndexAfterWrite(method, response)
        refreshHomeMemos()
        response
    }

    private fun refreshHomeMemos() {
        val context = database.homeSnapshotContext ?: return
        // Derived summary failure must not turn a committed content receipt into
        // a false save failure. This bounded query contains no bodies or SAF IO.
        runCatching { dev.omniflow.omniflow.HomeFocusNativePublisher.publishMemos(context, database) }
    }

    private fun refreshIndexAfterWrite(method: String, response: Map<String, Any?>) {
        val itemId = response["itemId"] as? String ?: return
        if (response["sourceDuplicate"] == true || response["changed"] == false) return
        try {
            when (method) {
                "create", "update", "linkSource" -> indexItem(itemId)
                "setNoteArchived" -> {
                    val row = dao.item(itemId) ?: return
                    if (row.archivedAt == null) indexItem(itemId)
                    else dao.deleteFts(row.localId)
                }
                "delete" -> {
                    val row = dao.item(itemId) ?: return
                    dao.deleteFts(row.localId)
                    dao.upsertIndexState(ContentIndexStateEntity(
                        itemId = itemId,
                        indexedRevision = row.revision,
                        tokenizerVersion = CjkTokenCodec.VERSION,
                        state = "failed"
                    ))
                }
            }
        } catch (_: Exception) {
            // The durable content/receipt transaction already committed.
            // A later explicit search will retry stale/missing active indexes.
        }
    }

    /** Querying a receipt is safe after a timeout or lost response; no mutation. */
    private fun receipt(args: Map<String, Any?>): Map<String, Any?> {
        val key = string(args, "idempotencyKey")
        if (!commandKey.matches(key)) throw ContentRejected("INVALID_IDEMPOTENCY_KEY")
        val prior = dao.receipt(key) ?: return mapOf("found" to false)
        return mapOf("found" to true, "method" to prior.method,
            "result" to CanonicalContentJson.decodeObject(prior.responseJson))
    }

    fun execute(method: String, args: Map<String, Any?>, key: String? = null): Map<String, Any?> =
        when (method) {
            "create" -> write(method, args, key) { create(args) }
            "update" -> write(method, args, key) { update(args) }
            "setFlags" -> write(method, args, key) { flags(args) }
            "setNoteArchived" -> write(method, args, key) { setNoteArchived(args) }
            "delete" -> write(method, args, key) { delete(args) }
            "linkSource" -> write(method, args, key) { linkSource(args) }
            "relate" -> write(method, args, key) { relate(args) }
            "get" -> detail(args)
            "list" -> list(args)
            "search" -> search(args)
            "receipt" -> receipt(args)
            else -> throw ContentRejected("UNKNOWN_METHOD")
        }.also {
            // Opening the existing Notes list seeds older favorites without a
            // Home/Router cold-start database initialization or background scan.
            if (method == "list" && args["kind"] == "note") refreshHomeMemos()
        }

    companion object {
        fun isWrite(method: String): Boolean =
            method in setOf("create", "update", "setFlags", "setNoteArchived", "delete", "linkSource", "relate")
    }
}

/** Deterministic, length-limited JSON for fingerprints and stored command outcomes. */
internal object CanonicalContentJson {
    private fun bad(): Nothing = throw ContentRejected("INVALID_INPUT")
    fun stringify(value: Any?): String = when (value) {
        null, JSONObject.NULL -> "null"
        is String -> JSONObject.quote(value)
        is Boolean -> if (value) "true" else "false"
        is Int, is Long -> value.toString()
        is Double -> if (value.isFinite()) value.toString() else bad()
        is Float -> if (value.isFinite()) value.toString() else bad()
        is List<*> -> value.joinToString(",", "[", "]") { stringify(it) }
        is Map<*, *> -> {
            val sorted = value.entries.map { (k, v) -> (k as? String ?: bad()) to v }
                .sortedBy { it.first }
            if (sorted.map { it.first }.distinct().size != sorted.size) bad()
            sorted.joinToString(",", "{", "}") { (k, v) ->
                JSONObject.quote(k) + ":" + stringify(v)
            }
        }
        else -> bad()
    }

    fun decodeObject(json: String): Map<String, Any?> {
        if (json.length > 512 * 1024) throw ContentRejected("DATABASE_INTEGRITY")
        return value(JSONObject(json)) as? Map<String, Any?>
            ?: throw ContentRejected("DATABASE_INTEGRITY")
    }
    private fun value(raw: Any?): Any? = when (raw) {
        JSONObject.NULL, null -> null
        is JSONObject -> raw.keys().asSequence().associateWith { field ->
            val decoded = value(raw.get(field))
            // JSONObject decodes small JSON integers as Int; keep revision as Long
            // so a replayed receipt is identical to the freshly committed result.
            if (field == "revision" && decoded is Number) decoded.toLong() else decoded
        }
        is JSONArray -> (0 until raw.length()).map { value(raw.get(it)) }
        else -> raw
    }
}

internal fun named(map: Map<*, *>): Map<String, Any?> =
    map.entries.associate { entry ->
        val key = entry.key as? String ?: throw ContentRejected("INVALID_INPUT")
        key to entry.value
    }
