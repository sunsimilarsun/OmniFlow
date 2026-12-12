package dev.omniflow.home

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

internal class FutureSchema : Exception("Newer Home layout")
internal class LayoutChanged : Exception("Another editor saved a newer layout")

/** Versioned, bounded and closed to arbitrary package names, intents, and unknown fields. */
internal object HomeJson {
    const val MAX_BYTES = 128 * 1024
    private const val VERSION = 1

    fun encode(state: Snapshot): String {
        require(state.revision >= 0)
        return JSONObject().put("version", VERSION).put("revision", state.revision)
            .put("current", board(state.current))
            .put("previous", state.previous?.let(::board) ?: JSONObject.NULL)
            .toString().also { require(it.toByteArray().size <= MAX_BYTES) }
    }

    fun decode(text: String): Snapshot {
        require(text.toByteArray().size <= MAX_BYTES)
        val tokens = JSONTokener(text)
        val root = tokens.nextValue() as JSONObject
        require(tokens.nextClean().code == 0)
        if (root.integer("version") != VERSION) throw FutureSchema()
        root.exact("version", "revision", "current", "previous")
        val revision = root.longNumber("revision")
        require(revision >= 0)
        return Snapshot(revision, parseBoard(root.getJSONObject("current")),
            if (root.isNull("previous")) null else parseBoard(root.getJSONObject("previous")))
    }

    private fun board(data: Board): JSONObject {
        data.checked()
        val groups = JSONArray()
        data.groups.forEach { group ->
            val cards = JSONArray()
            group.cards.forEach { card ->
                cards.put(JSONObject().put("key", card.key).put("name", card.alias).put("wide", card.wide))
            }
            groups.put(JSONObject().put("id", group.id).put("name", group.name).put("cards", cards))
        }
        val favorites = JSONArray()
        data.favorites.forEach { favorites.put(it.id) }
        return JSONObject().put("columns", data.columns).put("active", data.active)
            .put("groups", groups).put("favorites", favorites)
    }

    private fun parseBoard(obj: JSONObject): Board {
        obj.exact("columns", "active", "groups", "favorites")
        val raw = obj.getJSONArray("groups")
        require(raw.length() in 1..Board.MAX_GROUPS)
        val groups = List(raw.length()) { i ->
            val item = raw.getJSONObject(i)
            item.exact("id", "name", "cards")
            val rows = item.getJSONArray("cards")
            require(rows.length() <= Tool.entries.size + 1)
            val cards = List(rows.length()) { j ->
                val card = rows.getJSONObject(j)
                card.exact("key", "name", "wide")
                QuickCard.fromKey(card.get("key") as String).copy(
                    alias = card.get("name") as String,
                    wide = card.get("wide") as Boolean,
                )
            }
            Group(item.integer("id"), item.get("name") as String, cards)
        }
        val pins = obj.getJSONArray("favorites")
        require(pins.length() <= Board.MAX_FAVORITES)
        return Board(groups, obj.integer("active"), List(pins.length()) { Tool.byId(pins.get(it) as String) },
            obj.integer("columns")).checked()
    }

    private fun JSONObject.longNumber(field: String): Long = when (val raw = get(field)) {
        is Int -> raw.toLong()
        is Long -> raw
        else -> throw IllegalArgumentException("Expected whole number")
    }
    private fun JSONObject.integer(field: String): Int = longNumber(field).also {
        require(it in Int.MIN_VALUE..Int.MAX_VALUE)
    }.toInt()

    private fun JSONObject.exact(vararg allowed: String) {
        require(keys().asSequence().toSet() == allowed.toSet())
    }
}
