package dev.omniflow.home

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LayoutTest {
    private val start = Board.defaults()
    private fun invalid(action: () -> Unit) {
        assertThrows(Exception::class.java, action)
    }

    @Test fun editsAreImmutableAndHistoryIsOneStepReversible() {
        val edit = start.addGroup("出行").add(QuickCard(Tool.ACTIONS, "旅途", true))
            .toggleFavorite(Tool.RSS).reorderFavorite(3, -1).copy(columns = 6)
        val saved = Snapshot().commit(edit)
        assertEquals(2, start.groups.size)
        assertEquals(3, start.favorites.size)
        assertEquals(1L, saved.revision)
        assertEquals(start, saved.previous)
        assertEquals(edit, saved.current)
        assertEquals("旅途", saved.current.group.cards.single().title)
        assertEquals(Tool.RSS, saved.current.favorites[2])
        assertSame(saved, saved.commit(edit))
        val undone = saved.restore()
        assertEquals(start, undone.current)
        assertEquals(edit, undone.previous)
        assertEquals(edit, undone.restore().current)
        assertEquals(3L, undone.restore().revision)
    }

    @Test fun switchingGroupsNeverConsumesUndo() {
        val saved = Snapshot().commit(start.hide("rss"))
        val switched = saved.commit(saved.current.select(2))
        assertEquals(saved.previous, switched.previous)
        assertEquals(2, switched.current.active)
        assertEquals(1, switched.restore().current.active)
        assertEquals(null, Snapshot().commit(start.select(2)).previous)
        assertEquals(Snapshot(), Snapshot().restore())
    }

    @Test fun groupMoveRenameDeleteAndBounds() {
        val full = start.addGroup("通勤").addGroup("学习").addGroup("健身")
        assertEquals(5, full.groups.size)
        assertTrue(full.group.cards.isEmpty())
        assertEquals(full, full.reorderGroup(0, -1))
        assertEquals(full, full.reorderGroup(4, 1))
        assertEquals("健身", full.reorderGroup(4, -1).groups[3].name)
        assertEquals("训练", full.renameGroup(5, " 训练 ").group.name)
        invalid { full.addGroup("第六组") }
        invalid { full.renameGroup(5, "通勤") }
        invalid { start.addGroup("   ") }
        invalid { start.addGroup("123456789") }
        invalid { start.select(0) }
        invalid { start.removeGroup(1).removeGroup(2) }
        val removed = full.removeGroup(5)
        assertEquals(1, removed.active)
        assertEquals(5, removed.addGroup("其他").active)
    }

    @Test fun cardMovementRespectsOnePerGroupAndPreservesOptions() {
        val edited = start.update(QuickCard(Tool.TODO, "每日三件事", true))
            .reorderCard(1, -1)
        assertEquals(Tool.TODO, edited.group.cards.first().tool)
        val moved = edited.moveCard("todo", 2)
        assertEquals("每日三件事", moved.group.cards.last().alias)
        assertTrue(moved.group.cards.last().wide)
        assertFalse(moved.select(1).group.cards.any { it.key == "todo" })
        invalid { start.moveCard("rss", 2) }
        invalid { start.add(QuickCard(Tool.NOTES)) }
        invalid { start.update(QuickCard(Tool.AI)) }
        invalid { start.add(QuickCard(Tool.SEARCH, "1234567890123")) }
        invalid { start.update(QuickCard(null, "伪造名")) }
        assertEquals(start, start.reorderCard(0, -1))
        assertEquals(start, start.reorderCard(4, 1))
        assertEquals(start, start.reorderCard(1, 99))
        assertEquals("时光", Board.label(" 时光 "))
        invalid { Board.label("a\u202eb") }
        invalid { Board.label("a\u0000b") }
    }

    @Test fun favoritesIndependentAndLimited() {
        val filled = start.toggleFavorite(Tool.MEDIA)
        invalid { filled.toggleFavorite(Tool.TODO) }
        invalid { start.copy(favorites = listOf(Tool.MEDIA, Tool.MEDIA)).checked() }
        assertEquals(start.favorites, filled.toggleFavorite(Tool.MEDIA).favorites)
        assertEquals(start.favorites, start.removeGroup(1).favorites)
        assertEquals(start.group, start.reorderFavorite(0, 1).group)
        assertTrue(start.copy(favorites = emptyList()).checked().favorites.isEmpty())
    }

    @Test fun all4092GridCombinationsRespectRowBoundariesAndOrder() {
        val types = listOf<Tool?>(null) + Tool.entries
        var count = 0
        for (columns in 3..6) for (size in 0..types.size) for (mask in 0 until (1 shl size)) {
            val cards = types.take(size).mapIndexed { i, tool -> QuickCard(tool, wide = mask and (1 shl i) != 0) }
            val rows = start.withCards(cards).copy(columns = columns).checked().rows()
            assertEquals(cards, rows.flatten().map { it.card })
            rows.forEach { row ->
                assertEquals(columns, row.sumOf { it.span })
                assertTrue(row.all { it.span in 1..columns })
                if (row.any { it.card.wide }) assertEquals(1, row.size)
            }
            count++
        }
        assertEquals(4092, count)
        assertEquals(listOf(3, 2), start.copy(columns = 5).rows()[1].map { it.span })
        assertEquals(listOf(2, 2, 2), start.copy(columns = 6).rows()[1].map { it.span })
        invalid { start.copy(columns = 7).checked() }
    }

    @Test fun jsonRoundTripIncludesHistoryButNotPackageNamesOrRuntimeObjects() {
        val edited = start.addGroup("山海🌲").add(QuickCard(Tool.MEDIA, "海风 / 风铃"))
        val current = Snapshot().commit(edited)
        val json = HomeJson.encode(current)
        assertEquals(current, HomeJson.decode(json))
        assertFalse(json.contains("dev.omniflow."))
        assertFalse(json.contains("intent"))
        assertEquals(Snapshot(), HomeJson.decode(HomeJson.encode(Snapshot())))
    }

    @Test fun badRecordsNewerVersionsAndExtraActionsAreRejected() {
        val valid = HomeJson.encode(Snapshot())
        fun corrupt(edit: (JSONObject) -> Unit) {
            val root = JSONObject(valid)
            edit(root)
            invalid { HomeJson.decode(root.toString()) }
        }
        assertThrows(FutureSchema::class.java) { HomeJson.decode(JSONObject(valid).put("version", 9).toString()) }
        corrupt { it.put("revision", -1) }
        corrupt { it.put("revision", "1") }
        corrupt { it.put("payload", "arbitrary") }
        corrupt { it.getJSONObject("current").put("active", 100) }
        corrupt { it.getJSONObject("current").put("columns", 3.5) }
        corrupt { it.getJSONObject("current").getJSONArray("favorites").put(0, "dev.other.package") }
        corrupt { it.getJSONObject("current").getJSONArray("groups").getJSONObject(0)
            .getJSONArray("cards").getJSONObject(0).put("intent", "bad") }
        corrupt { it.getJSONObject("current").getJSONArray("groups").getJSONObject(0)
            .getJSONArray("cards").getJSONObject(0).put("wide", "true") }
        invalid { HomeJson.decode(valid + "trailing") }
        invalid { HomeJson.decode(" ".repeat(HomeJson.MAX_BYTES + 1)) }
        invalid { HomeJson.decode("{") }
    }

    @Test fun catalogIsOnlyTheEightExpectedPeers() {
        val keys = setOf("search", "browser", "media", "notes", "todo", "rss", "ai", "actions")
        assertEquals(keys, Tool.entries.map { it.id }.toSet())
        assertEquals(keys.map { "dev.omniflow.$it" }.toSet(), Tool.entries.map { it.packageName }.toSet())
        invalid { QuickCard.fromKey("home") }
        invalid { QuickCard.fromKey("dev.omniflow.search") }
    }
}
