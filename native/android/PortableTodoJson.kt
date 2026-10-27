package dev.omniflow.omniflow

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.nio.charset.StandardCharsets

/**
 * Tasks/tasks.json v1 round-trip. This is only a pure format codec, not a SAF
 * writer and not evidence of a consistent SQLite capture or authority cutover.
 *
 * No implicit "best effort" defaults on read: missing/unknown fields and future
 * versions fail closed so a partial import cannot overwrite a full task.
 */
internal object PortableTodoJson {
    private const val MAX_BYTES = 16 * 1024 * 1024
    private val ROOT = setOf("schemaVersion", "snapshotId", "capturedAt", "source", "lists", "tasks")
    private val SOURCE = setOf("origin", "revision", "sha256", "complete")
    private val LIST = setOf("id", "title", "sortOrder", "createdAt")
    private val TASK = setOf(
        "id", "title", "detail", "listId", "tags", "priority",
        "completedAt", "dueDate", "dueTime", "zone", "repeatRule", "parentId",
        "linkedContentItemId", "remind", "snoozeUntil", "createdAt", "updatedAt",
        "revision", "sortOrder", "generatedFromId", "nextOccurrenceId",
        "seriesId", "deletedAt"
    )

    private fun fail(code: String): Nothing = throw PortableTodoRejected(code)
    private fun fields(obj: JSONObject, expected: Set<String>) {
        val keys = mutableSetOf<String>()
        val iter = obj.keys()
        while (iter.hasNext()) keys.add(iter.next())
        if (keys != expected) fail("UNEXPECTED_FIELDS")
    }
    private fun str(obj: JSONObject, key: String): String =
        obj.get(key) as? String ?: fail("INVALID_FIELD_" + key)
    private fun boolean(obj: JSONObject, key: String): Boolean =
        obj.get(key) as? Boolean ?: fail("INVALID_FIELD_" + key)
    private fun integer(obj: JSONObject, key: String): Long {
        val v = obj.get(key)
        return when (v) {
            is Byte -> v.toLong()
            is Short -> v.toLong()
            is Int -> v.toLong()
            is Long -> v
            else -> fail("INVALID_FIELD_" + key)
        }
    }
    private fun optionalString(obj: JSONObject, key: String): String? {
        val v = obj.get(key)
        if (v === JSONObject.NULL) return null
        return v as? String ?: fail("INVALID_FIELD_" + key)
    }
    private fun optionalInteger(obj: JSONObject, key: String): Long? {
        val v = obj.get(key)
        return if (v === JSONObject.NULL) null else integer(obj, key)
    }
    private fun array(obj: JSONObject, key: String): JSONArray =
        obj.get(key) as? JSONArray ?: fail("INVALID_FIELD_" + key)
    private fun obj(value: Any?): JSONObject =
        value as? JSONObject ?: fail("INVALID_OBJECT")

    private fun sourceFrom(obj: JSONObject): PortableTodoSource {
        fields(obj, SOURCE)
        return PortableTodoSource(
            origin = str(obj, "origin"), revision = str(obj, "revision"),
            sha256 = str(obj, "sha256"), complete = boolean(obj, "complete")
        )
    }
    private fun listFrom(obj: JSONObject): PortableTodoList {
        fields(obj, LIST)
        return PortableTodoList(
            id = str(obj, "id"), title = str(obj, "title"),
            sortOrder = integer(obj, "sortOrder"), createdAt = integer(obj, "createdAt")
        )
    }
    private fun taskFrom(obj: JSONObject): PortableTodoTask {
        fields(obj, TASK)
        val rawTags = array(obj, "tags")
        if (rawTags.length() > 12) fail("INVALID_TAGS")
        val tags = (0 until rawTags.length()).map {
            rawTags.get(it) as? String ?: fail("INVALID_TAGS")
        }
        val priority = integer(obj, "priority")
        if (priority !in 0L..3L) fail("INVALID_PRIORITY")
        return PortableTodoTask(
            id = str(obj, "id"), title = str(obj, "title"),
            detail = str(obj, "detail"), listId = str(obj, "listId"),
            tags = tags, priority = priority.toInt(),
            completedAt = optionalInteger(obj, "completedAt"),
            dueDate = optionalString(obj, "dueDate"),
            dueTime = optionalString(obj, "dueTime"),
            zone = str(obj, "zone"), repeatRule = str(obj, "repeatRule"),
            parentId = optionalString(obj, "parentId"),
            linkedContentItemId = optionalString(obj, "linkedContentItemId"),
            remind = boolean(obj, "remind"),
            snoozeUntil = optionalInteger(obj, "snoozeUntil"),
            createdAt = integer(obj, "createdAt"),
            updatedAt = integer(obj, "updatedAt"),
            revision = integer(obj, "revision"),
            sortOrder = optionalInteger(obj, "sortOrder"),
            generatedFromId = optionalString(obj, "generatedFromId"),
            nextOccurrenceId = optionalString(obj, "nextOccurrenceId"),
            seriesId = optionalString(obj, "seriesId"),
            deletedAt = optionalInteger(obj, "deletedAt")
        )
    }

    fun decode(raw: String): PortableTodoSnapshot {
        if (raw.toByteArray(StandardCharsets.UTF_8).size > MAX_BYTES)
            fail("FILE_TOO_LARGE")
        PortableTodoJsonGuard.rejectDuplicateKeys(raw)
        try {
            val tokener = JSONTokener(raw)
            val root = obj(tokener.nextValue())
            if (tokener.nextClean() != '\u0000') fail("TRAILING_JSON")
            fields(root, ROOT)
            if (integer(root, "schemaVersion") != 1L) fail("UNSUPPORTED_SCHEMA")
            val listsJson = array(root, "lists")
            val tasksJson = array(root, "tasks")
            if (listsJson.length() > 1000 || tasksJson.length() > 50_000)
                fail("TOO_MANY_RECORDS")
            val snapshot = PortableTodoSnapshot(
                schemaVersion = 1,
                snapshotId = str(root, "snapshotId"),
                capturedAt = integer(root, "capturedAt"),
                source = sourceFrom(obj(root.get("source"))),
                lists = (0 until listsJson.length()).map { listFrom(obj(listsJson.get(it))) },
                tasks = (0 until tasksJson.length()).map { taskFrom(obj(tasksJson.get(it))) }
            )
            return PortableTodoRules.validate(snapshot)
        } catch (e: PortableTodoRejected) {
            throw e
        } catch (_: Exception) {
            fail("INVALID_JSON")
        }
    }

    private fun optional(value: Any?): Any = value ?: JSONObject.NULL
    private fun sourceTo(v: PortableTodoSource): JSONObject = JSONObject()
        .put("origin", v.origin).put("revision", v.revision)
        .put("sha256", v.sha256).put("complete", v.complete)
    private fun listTo(v: PortableTodoList): JSONObject = JSONObject()
        .put("id", v.id).put("title", v.title)
        .put("sortOrder", v.sortOrder).put("createdAt", v.createdAt)
    private fun taskTo(v: PortableTodoTask): JSONObject = JSONObject()
        .put("id", v.id).put("title", v.title).put("detail", v.detail)
        .put("listId", v.listId).put("tags", JSONArray(v.tags))
        .put("priority", v.priority).put("completedAt", optional(v.completedAt))
        .put("dueDate", optional(v.dueDate)).put("dueTime", optional(v.dueTime))
        .put("zone", v.zone).put("repeatRule", v.repeatRule)
        .put("parentId", optional(v.parentId))
        .put("linkedContentItemId", optional(v.linkedContentItemId))
        .put("remind", v.remind).put("snoozeUntil", optional(v.snoozeUntil))
        .put("createdAt", v.createdAt).put("updatedAt", v.updatedAt)
        .put("revision", v.revision).put("sortOrder", optional(v.sortOrder))
        .put("generatedFromId", optional(v.generatedFromId))
        .put("nextOccurrenceId", optional(v.nextOccurrenceId))
        .put("seriesId", optional(v.seriesId)).put("deletedAt", optional(v.deletedAt))

    fun encode(snapshot: PortableTodoSnapshot): String {
        PortableTodoRules.validate(snapshot)
        val root = JSONObject()
            .put("schemaVersion", 1)
            .put("snapshotId", snapshot.snapshotId)
            .put("capturedAt", snapshot.capturedAt)
            .put("source", sourceTo(snapshot.source))
            .put("lists", JSONArray().apply { snapshot.lists.forEach { put(listTo(it)) } })
            .put("tasks", JSONArray().apply { snapshot.tasks.forEach { put(taskTo(it)) } })
        val text = root.toString(2) + "\n"
        if (text.toByteArray(StandardCharsets.UTF_8).size > MAX_BYTES)
            fail("FILE_TOO_LARGE")
        return text
    }
}
