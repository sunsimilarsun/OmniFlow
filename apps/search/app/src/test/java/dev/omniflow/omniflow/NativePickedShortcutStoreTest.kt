package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test

/** Pure policy tests. Platform Intent parceling needs an Android device test. */
class NativePickedShortcutStoreTest {
    @Test fun newRequestForAnAmbiguousSaveRequiresAFreshWriteBeforeSuccess() {
        val firstId = "43bb4332-58a4-4e84-8e6d-e1a32c799e60"
        val retryId = "7b2dd88d-d27f-43ce-bc70-466c6199d916"
        val draft = NativePickedShortcutStore.Draft("扫一扫", "example.app", "intent:scan")
        val untouched = NativePickedShortcutStore.Entry("other", "其他入口",
            "other.app", "intent:other")
        var memory = listOf(untouched)
        var disk = memory
        var writes = 0
        val write: (List<NativePickedShortcutStore.Entry>) -> Unit = { rows ->
            writes++
            memory = rows
            if (writes == 1) throw IllegalStateException("disk write not confirmed")
            disk = rows
        }
        assertThrows(IllegalStateException::class.java) {
            NativePickedShortcutStore.persistSelection(memory, draft, "我的扫一扫", firstId, write)
        }
        assertEquals(listOf(untouched), disk)
        assertEquals(2, memory.size)

        val saved = NativePickedShortcutStore.persistSelection(memory, draft,
            "再次选择的名称", retryId, write)
        assertEquals(2, writes)
        assertEquals(firstId, saved.id)
        assertEquals("我的扫一扫", saved.label)
        assertEquals(listOf(untouched, saved), disk)
        assertFalse(disk.any { it.id == retryId })
    }

    @Test fun deduplicatedSelectionPropagatesWriteFailureAndLeavesOtherEntriesUntouched() {
        val id = "43bb4332-58a4-4e84-8e6d-e1a32c799e60"
        val retryId = "7b2dd88d-d27f-43ce-bc70-466c6199d916"
        val draft = NativePickedShortcutStore.Draft("扫一扫", "example.app", "intent:scan")
        val saved = NativePickedShortcutStore.Entry(id, "原名称", draft.owner, draft.intentUri)
        val rows = listOf(saved)
        var attempts = 0
        for (request in listOf(id, retryId)) {
            assertThrows(IllegalStateException::class.java) {
                NativePickedShortcutStore.persistSelection(rows, draft, "原名称", request) { attempted ->
                    attempts++
                    assertEquals(rows, attempted)
                    throw IllegalStateException("disk unavailable")
                }
            }
        }
        assertEquals(2, attempts)
        assertEquals(listOf(saved), rows)
    }

    @Test fun retryOfTheSameSaveRequestReturnsTheExistingEntry() {
        val id = "43bb4332-58a4-4e84-8e6d-e1a32c799e60"
        val draft = NativePickedShortcutStore.Draft("扫一扫", "example.app", "intent:scan")
        val row = NativePickedShortcutStore.Entry(id, "我的扫一扫", draft.owner, draft.intentUri)
        assertSame(row, NativePickedShortcutStore.existingRequest(listOf(row), id,
            draft, "我的扫一扫"))
        assertNull(NativePickedShortcutStore.existingRequest(emptyList(), id,
            draft, "我的扫一扫"))
    }

    @Test fun saveRequestCannotBeReusedForDifferentShortcutData() {
        val id = "43bb4332-58a4-4e84-8e6d-e1a32c799e60"
        val draft = NativePickedShortcutStore.Draft("扫一扫", "example.app", "intent:scan")
        val row = NativePickedShortcutStore.Entry(id, "扫一扫", draft.owner, draft.intentUri)
        for (changed in listOf(draft.copy(owner = "other.app"),
                draft.copy(intentUri = "intent:other"))) {
            assertThrows(IllegalArgumentException::class.java) {
                NativePickedShortcutStore.existingRequest(listOf(row), id, changed, "扫一扫")
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            NativePickedShortcutStore.existingRequest(listOf(row), id, draft, "另一名称")
        }
    }

    @Test fun metadataMustStayLocalAndBounded() {
        val ok = "intent:#Intent;action=android.intent.action.VIEW;package=example.app;end"
        assertTrue(NativePickedShortcutStore.validMetadata("扫一扫", "example.app", ok))
        assertFalse(NativePickedShortcutStore.validMetadata("", "example.app", ok))
        assertFalse(NativePickedShortcutStore.validMetadata("a".repeat(81), "example.app", ok))
        assertFalse(NativePickedShortcutStore.validMetadata("行\n换", "example.app", ok))
        assertFalse(NativePickedShortcutStore.validMetadata("扫一扫", "not-a-package", ok))
        assertFalse(NativePickedShortcutStore.validMetadata("扫一扫", "example.app", ""))
        assertFalse(NativePickedShortcutStore.validMetadata("扫一扫", "example.app",
            "x".repeat(4097)))
    }

    @Test fun pickedNamesAreSearchableWithoutLauncherPermission() {
        val intent = "intent:#Intent;action=android.intent.action.MAIN;component=example.app/.Scan;end"
        val entries = listOf(
            NativePickedShortcutStore.Entry("first", "扫一扫", "example.app", intent),
            NativePickedShortcutStore.Entry("second", "付款码", "example.app", intent))
        val direct = NativeLocalSearch.pickedShortcuts("扫一扫", entries)
        assertEquals(listOf("first"), direct.map { it.shortcutId })
        assertEquals("picked_shortcut", direct.single().kind)
        assertEquals(listOf("second"),
            NativeLocalSearch.pickedShortcuts("付款", entries).map { it.shortcutId })
        val parent = NativeLocalSearch.pickedShortcuts("微信", entries,
            appNames = mapOf("example.app" to "微信"))
        assertEquals(2, parent.size)
        assertTrue(NativeLocalSearch.pickedShortcuts("未匹配", entries).isEmpty())
    }
}
