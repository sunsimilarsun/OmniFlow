package dev.omniflow.omniflow

import dev.omniflow.omniflow.NativeSystemShortcutStore.Ref
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SearchSystemRefRestoreTest {
    private val one = Ref("backup.example", "first", "一")
    private val two = Ref("backup.example", "second", "二")
    private val three = Ref("backup.example", "third", "三")

    @Test fun unavailableMiddleItemIsRetainedAndRetryRestoresTheOriginalOrder() {
        val desired = listOf(one, two, three)
        val restored = SearchSystemRefPlan.prepare(SearchSystemRefSnapshot(emptyList(), emptyList()),
            desired, SearchImportPolicy.Mode.REPLACE_CONFLICTS) { if (it == two) "缺少目标" else null }
        assertEquals(listOf(one, three), restored.snapshot.active)
        assertEquals(desired, restored.snapshot.desired)
        assertEquals(listOf(two), restored.snapshot.pending)
        val retried = SearchSystemRefPlan.prepare(restored.snapshot, listOf(two), SearchImportPolicy.Mode.KEEP_CURRENT) { null }
        assertEquals(desired, retried.snapshot.active)
        assertTrue(retried.snapshot.pending.isEmpty())
    }

    @Test fun failedLabelReplacementKeepsTheVerifiedReferenceUntilResolved() {
        val old = one.copy(label = "旧名称")
        val before = SearchSystemRefSnapshot(listOf(old), listOf(old))
        val update = SearchSystemRefPlan.prepare(before, listOf(one), SearchImportPolicy.Mode.REPLACE_CONFLICTS) { "未复验" }
        assertEquals(listOf(old), update.snapshot.active)
        assertEquals(listOf(one), update.snapshot.pending)
        assertEquals(listOf(one, two), update.snapshot.afterLocalEdit(listOf(old, two)))
        assertTrue(update.snapshot.afterLocalEdit(emptyList()).isEmpty())
    }

    @Test fun unverifiedEntriesSurviveAnotherBackupAndStalePreviewCannotResurrectDiscardedItem() {
        val task = FutureTask {
            val app = RuntimeEnvironment.getApplication()
            val section = "systemRefs"
            val incoming = SearchBackupStore.Bundle(mapOf(section to
                """{"version":1,"references":[{"package":"backup.example","id":"first","label":"一"}]}"""))
            fun preview() = SearchBackupStore.preview(app, incoming, section, SearchImportPolicy.Mode.KEEP_CURRENT)
            SearchBackupStore.apply(app, preview())
            assertEquals(emptyList<Ref>(), NativeSystemShortcutStore.load(app))
            val snapshot = NativeSystemShortcutStore.restoreSnapshot(app)
            assertEquals(listOf(one), snapshot.pending)
            val exported = SearchBackupStore.decode(SearchBackupStore.export(app, setOf(section)))
            assertEquals(one.id, org.json.JSONObject(exported.sections.getValue(section))
                .getJSONArray("references").getJSONObject(0).getString("id"))
            val stale = preview()
            NativeSystemShortcutStore.discardPending(app, snapshot, one)
            assertThrows(IllegalArgumentException::class.java) { SearchBackupStore.apply(app, stale) }
            assertTrue(NativeSystemShortcutStore.restoreSnapshot(app).desired.isEmpty())
        }
        Thread(task, "backup-reference-test").start()
        task.get(30, TimeUnit.SECONDS)
    }
}
