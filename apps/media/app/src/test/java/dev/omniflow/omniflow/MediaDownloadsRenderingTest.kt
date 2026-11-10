package dev.omniflow.omniflow

import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadProgress
import androidx.media3.exoplayer.offline.DownloadRequest
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.RuntimeEnvironment
import org.robolectric.shadows.ShadowAlertDialog
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/** Real Android views and click listeners; no DownloadManager, network or service starts. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class MediaDownloadsRenderingTest {
    private lateinit var controller: ActivityController<MediaDownloadsActivity>
    private lateinit var activity: MediaDownloadsActivity
    private lateinit var list: LinearLayout

    @Before fun createPageWithoutStartingTheDownloadEngine() {
        controller = Robolectric.buildActivity(MediaDownloadsActivity::class.java).create()
        activity = controller.get()
        list = field("list") as LinearLayout
    }

    @After fun closePage() { controller.destroy() }

    @Test fun progressUpdatesKeepCompletedAndActiveViewsAndUnchangedText() {
        val completed = download("completed", Download.STATE_COMPLETED, 10_000)
        render(completed, download("active", Download.STATE_DOWNLOADING, 1_000))
        val completedDetail = details("completed")
        val activeDetail = details("active")
        val completedText = completedDetail.text.toString()
        val activeText = activeDetail.text.toString()
        var unchangedTextWrites = 0
        completedDetail.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(text: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(text: CharSequence?, start: Int, before: Int, count: Int) { unchangedTextWrites++ }
            override fun afterTextChanged(text: android.text.Editable?) = Unit
        })
        val hierarchy = HierarchyChanges().also(list::setOnHierarchyChangeListener)

        render(completed, download("active", Download.STATE_DOWNLOADING, 4_000))

        assertSame(completedDetail, details("completed"))
        assertSame(activeDetail, details("active"))
        assertEquals(completedText, completedDetail.text.toString())
        assertNotEquals(activeText, activeDetail.text.toString())
        assertEquals(0, unchangedTextWrites)
        assertEquals(0, hierarchy.added)
        assertEquals(0, hierarchy.removed)
    }

    @Test fun stateActionsAndRetainedPlayListenerUseTheLatestDownload() {
        render(download("active", Download.STATE_DOWNLOADING, 1_000))
        val play = visibleAction("播放")
        assertNotNull(visibleAction("暂停"))

        render(download("active", Download.STATE_STOPPED, 1_000))
        assertNotNull(visibleAction("继续"))
        render(download("active", Download.STATE_FAILED, 1_000))
        assertNotNull(visibleAction("重试"))
        render(download("active", Download.STATE_COMPLETED, 10_000))
        assertSame(play, visibleAction("播放"))
        assertNotNull(visibleAction("导出"))
        assertNotNull(visibleAction("删除"))
        assertFalse(visibleTexts().any { it.text.toString() in setOf("暂停", "继续", "重试", "取消") })

        // Same id/state/bytes: request metadata changes must not be hidden by a progress fingerprint.
        render(download("active", Download.STATE_COMPLETED, 10_000,
            url = "https://replacement.invalid/song.mp3", kind = "AUDIO"))
        assertSame(play, visibleAction("播放"))
        play.performClick()
        val intent = shadowOf(activity).nextStartedActivity
        assertEquals("https://replacement.invalid/song.mp3", intent.getStringExtra(MediaPlayerActivity.EXTRA_URL))
        assertEquals("AUDIO", intent.getStringExtra(MediaPlayerActivity.EXTRA_KIND))
        assertTrue(intent.getBooleanExtra(MediaPlayerActivity.EXTRA_CACHE_ONLY, false))
    }

    @Test fun removalAndReorderingOnlyMoveChangedRowsAndDiscardTheirSamples() {
        val a = download("a", Download.STATE_DOWNLOADING, 1_000)
        val b = download("b", Download.STATE_DOWNLOADING, 2_000)
        val c = download("c", Download.STATE_DOWNLOADING, 3_000)
        render(a, b)
        val bDetail = details("b")
        val hierarchy = HierarchyChanges().also(list::setOnHierarchyChangeListener)

        render(b, c)
        assertSame(bDetail, details("b"))
        assertEquals(listOf("b", "c"), detailOrder())
        assertEquals(1, hierarchy.added)
        assertEquals(1, hierarchy.removed)
        assertEquals(setOf("b", "c"), (field("speedSamples") as Map<*, *>).keys)

        hierarchy.reset()
        val cDetail = details("c")
        render(c, b)
        assertSame(bDetail, details("b"))
        assertSame(cDetail, details("c"))
        assertEquals(listOf("c", "b"), detailOrder())
        assertEquals(1, hierarchy.added)
        assertEquals(1, hierarchy.removed)
    }

    @Test fun emptyStateClearsRowsAndSamplesAndCanRecover() {
        render(download("active", Download.STATE_DOWNLOADING, 1_000))
        val original = details("active")
        render()
        assertEquals(1, list.childCount)
        assertTrue((list.getChildAt(0) as TextView).text.startsWith("暂无持久下载"))
        assertTrue((field("speedSamples") as Map<*, *>).isEmpty())
        val empty = list.getChildAt(0)
        render()
        assertSame(empty, list.getChildAt(0))

        render(download("active", Download.STATE_DOWNLOADING, 2_000))
        assertNotSame(original, details("active"))
        assertFalse(allTexts(list).any { it.text.startsWith("暂无持久下载") })
    }

    @Test fun unchangedSnapshotRestoresRowsAfterAnIndexReadErrorMessage() {
        val completed = download("completed", Download.STATE_COMPLETED, 10_000)
        render(completed)
        // The synchronous index-read failure replaces list children. A subsequent
        // identical index snapshot must restore content instead of retaining the error.
        list.removeAllViews()
        list.addView(TextView(activity).apply { text = "读取下载索引失败，原任务已保留" })
        render(completed)
        assertNotNull(details("completed"))
        assertFalse(allTexts(list).any { it.text.startsWith("读取下载索引失败") })
    }

    @Test fun narrowRowsKeepRecoveryAndAllVisibleActionsInsideTheirLayoutWithLargeText() {
        render(download("completed", Download.STATE_COMPLETED, 10_000))
        allTexts(list).forEach { it.textSize = it.textSize * 2f / activity.resources.displayMetrics.scaledDensity }
        val width = (280 * activity.resources.displayMetrics.density).toInt()
        list.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        list.layout(0, 0, width, list.measuredHeight)
        val recovery = visibleAction("诊断/重新保存")
        val row = recovery.parent as ViewGroup
        assertTrue(recovery.right <= row.width)
        assertTrue(recovery.bottom <= row.height)
        assertNotSame(visibleAction("播放").parent, recovery.parent)
        for (text in listOf("播放", "导出", "删除")) {
            val action = visibleAction(text)
            assertTrue("$text is not clipped horizontally", action.right <= (action.parent as View).width)
        }
    }

    @Test fun recoveryExplainsUaAndRequiresASecondDestructiveConfirmationBeforeAnyDeleteRequest() {
        render(download("failed", Download.STATE_FAILED, 100))
        visibleAction("诊断/重新保存").performClick()
        val first = ShadowAlertDialog.getLatestAlertDialog()
        assertTrue(shadowOf(first).message.toString().contains("UA"))
        assertNull(shadowOf(RuntimeEnvironment.getApplication()).nextStartedService)
        first.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        val second = ShadowAlertDialog.getLatestAlertDialog()
        assertNotSame(first, second)
        assertTrue(shadowOf(second).message.toString().contains("无法撤销"))
        assertNull(shadowOf(RuntimeEnvironment.getApplication()).nextStartedService)
        second.getButton(android.app.AlertDialog.BUTTON_NEGATIVE).performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertNull(shadowOf(RuntimeEnvironment.getApplication()).nextStartedService)
        assertNotNull(details("failed"))
    }

    @Test fun largeBatchYieldsBetweenBoundedDispatchesAndFinishesAfterPageCloses() {
        val tasks = (0 until 40).map { download("saved-$it", Download.STATE_COMPLETED, 100) }
        MediaDownloadsActivity::class.java.getDeclaredField("allDownloads").apply { isAccessible = true }.set(activity, tasks)
        @Suppress("UNCHECKED_CAST")
        (field("selectedIds") as MutableSet<String>).addAll(tasks.map { it.request.id })
        MediaDownloadsActivity::class.java.getDeclaredMethod("batch", String::class.java)
            .apply { isAccessible = true }.invoke(activity, "pause")
        assertEquals(true, field("batchBusy"))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals("the batch leaves time for other main-thread work", true, field("batchBusy"))
        activity.finish()
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1))
        assertEquals(false, field("batchBusy"))
        assertNull("completed tasks were correctly skipped", shadowOf(RuntimeEnvironment.getApplication()).nextStartedService)
    }

    private fun download(id: String, state: Int, bytes: Long,
                         url: String = "https://$id.invalid/movie.mp4", kind: String = "VIDEO"): Download {
        val request = DownloadRequest.Builder(id, Uri.parse(url)).setData(kind.toByteArray()).build()
        val progress = DownloadProgress().apply {
            bytesDownloaded = bytes
            percentDownloaded = bytes / 100f
        }
        return Download(request, state, 1L, 1L, 10_000L,
            if (state == Download.STATE_STOPPED) MediaStoragePolicy.USER_PAUSE else Download.STOP_REASON_NONE,
            if (state == Download.STATE_FAILED) Download.FAILURE_REASON_UNKNOWN else Download.FAILURE_REASON_NONE,
            progress)
    }

    private fun render(vararg downloads: Download) {
        MediaDownloadsActivity::class.java.getDeclaredMethod("displayDownloads", List::class.java)
            .apply { isAccessible = true }.invoke(activity, downloads.toList())
    }

    private fun field(name: String): Any = MediaDownloadsActivity::class.java.getDeclaredField(name)
        .apply { isAccessible = true }.get(activity)!!

    private fun details(id: String): TextView = allTexts(list).single { it.text.startsWith("$id.invalid ·") }
    private fun detailOrder() = allTexts(list).filter { it.text.contains(".invalid ·") }
        .map { it.text.toString().substringBefore(".invalid ·") }
    private fun visibleAction(text: String): TextView = visibleTexts().single { it.text.toString() == text }
    private fun visibleTexts() = allTexts(list).filter { it.visibility == View.VISIBLE }

    private fun allTexts(root: View): List<TextView> = when (root) {
        is TextView -> listOf(root)
        is ViewGroup -> (0 until root.childCount).flatMap { allTexts(root.getChildAt(it)) }
        else -> emptyList()
    }

    private class HierarchyChanges : ViewGroup.OnHierarchyChangeListener {
        var added = 0
        var removed = 0
        override fun onChildViewAdded(parent: View?, child: View?) { added++ }
        override fun onChildViewRemoved(parent: View?, child: View?) { removed++ }
        fun reset() { added = 0; removed = 0 }
    }
}
