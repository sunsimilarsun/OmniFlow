package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test

/** Pure policy tests. Platform Intent parceling needs an Android device test. */
class NativePickedShortcutStoreTest {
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
