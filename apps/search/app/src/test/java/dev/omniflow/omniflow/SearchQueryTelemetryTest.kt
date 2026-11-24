package dev.omniflow.omniflow

import android.app.Activity
import android.view.View
import android.widget.FrameLayout
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Clock values are fixture data. These verify measurement validity, never device speed. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SearchQueryTelemetryTest {
    private val events = mutableListOf<SearchQueryTelemetry.Event>()
    @Before fun setup() {
        SearchQueryTelemetry.cancel()
        SearchQueryTelemetry.listener = { events += it }
    }
    @After fun teardown() {
        SearchQueryTelemetry.cancel()
        SearchQueryTelemetry.listener = null
    }
    @Test fun inactiveTelemetryDoesNotRecord() {
        SearchQueryTelemetry.begin(1, 2, 1)
        SearchQueryTelemetry.stage(1, "worker_start")
        assertTrue(events.isEmpty())
    }
    @Test fun sameInputRefreshKeepsTimestampAndRejectsObsoleteWorker() {
        SearchQueryTelemetry.arm("case")
        SearchQueryTelemetry.begin(1, 2, 123L)
        SearchQueryTelemetry.begin(2, 2, 123L)
        SearchQueryTelemetry.stage(1, "first_batch")
        SearchQueryTelemetry.stage(2, "worker_start")
        assertEquals(listOf("input", "superseded", "input", "worker_start"), events.map { it.stage })
        assertTrue(events.all { it.inputAtNs == 123L })
        assertEquals(2L, events.last().generation)
    }
    @Test fun duplicateStagesUseFirstOccurrenceOnly() {
        SearchQueryTelemetry.arm("case")
        SearchQueryTelemetry.begin(1, 2, 123L)
        repeat(5) { SearchQueryTelemetry.stage(1, "presentation") }
        assertEquals(1, events.count { it.stage == "presentation" })
        SearchQueryTelemetry.cancel()
        SearchQueryTelemetry.stage(1, "first_batch")
        assertFalse(events.any { it.stage == "first_batch" })
    }
    @Test fun detachedOrDisabledRowDoesNotProduceDrawSample() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup().visible()
        val root = FrameLayout(controller.get())
        val row = View(controller.get())
        root.addView(row, FrameLayout.LayoutParams(100, 100))
        controller.get().setContentView(root)
        root.measure(View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, 300, 300)
        SearchQueryTelemetry.arm("case")
        SearchQueryTelemetry.begin(1, 2, 123L)
        SearchQueryTelemetry.watchFirstDraw(1, root) { row }
        row.isEnabled = false
        root.viewTreeObserver.dispatchOnDraw()
        assertFalse(events.any { it.stage == "first_result_draw" })
        root.removeView(row)
        row.isEnabled = true
        root.viewTreeObserver.dispatchOnDraw()
        assertFalse(events.any { it.stage == "first_result_draw" })
        SearchQueryTelemetry.cancel()
        controller.pause().stop().destroy()
    }
    @Test fun oldGenerationCannotAttachDrawWatcher() {
        val detached = View(RuntimeEnvironment.getApplication())
        SearchQueryTelemetry.arm("case")
        SearchQueryTelemetry.begin(2, 2, 123L)
        SearchQueryTelemetry.watchFirstDraw(1, detached) { fail("Obsolete candidate was evaluated"); null }
        detached.viewTreeObserver.dispatchOnDraw()
        assertFalse(events.any { it.stage == "first_result_draw" })
    }
}
