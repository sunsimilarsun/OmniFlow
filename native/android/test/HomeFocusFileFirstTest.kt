package dev.omniflow.omniflow

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** New-file-first Home behavior must not create the retired B05 Room database. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class HomeFocusFileFirstTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test fun legacyPinnedMemoIdentityNeverOpensAnUnrelatedEntity() {
        val now = System.currentTimeMillis()
        val snapshot = HomeFocusSummary(
            now,
            HomeTodoSummary("missing", 0, 0, emptyList()),
            HomeReminderSummary("missing", null, "", 0),
            listOf(HomeMemoSummary(
                "123e4567-e89b-12d3-a456-426614174000",
                "ready", "Retired note", "Private excerpt")),
        )
        val card = HomeCard("legacy-pinned", HomeCardKind.PINNED_MEMO)
        assertNull(HomeFocusNativePublisher.resolveClick(context, card, snapshot, now))
        assertNull(HomeFocusNativePublisher.resolveClick(context, card, null, now))
    }

    @Test fun homeReconcileKeepsRoomDatabaseAbsentAndMemoSummariesHidden() {
        val retired = context.getDatabasePath("omniflow_content.db")
        val before = retired.exists()
        val result = HomeFocusNativePublisher.reconcileExisting(context)
        assertFalse(result.memos)
        assertEquals(before, retired.exists())
    }
}
