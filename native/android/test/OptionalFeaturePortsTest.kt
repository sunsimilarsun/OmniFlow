package dev.omniflow.omniflow

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class OptionalFeaturePortsTest {
    @Test fun onlyTrustedFeatureAdaptersImplementExpectedContracts() {
        val cases: List<Pair<String, Class<*>>> = listOf(
            "dev.omniflow.omniflow.MediaCapabilityPortAdapter" to MediaCapabilityPort::class.java,
            "dev.omniflow.omniflow.RouterAiDraftPortAdapter" to RouterAiDraftPort::class.java,
            "dev.omniflow.omniflow.content.RouterNoteCaptureAdapter" to RouterNoteCapturePort::class.java,
            "dev.omniflow.omniflow.HomeProjectionPortAdapter" to HomeProjectionPort::class.java,
            "dev.omniflow.omniflow.NativeTodoSearchPortAdapter" to NativeTodoSearchPort::class.java,
        )
        for ((name, contract) in cases) {
            val type = Class.forName(name)
            assertTrue(name, contract.isAssignableFrom(type))
            assertTrue(name, type.getDeclaredConstructor().newInstance() != null)
        }
    }

    @Test fun aiPortPreservesOneShotPermitForOnlyMatchingDraftText() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val preferences = context.getSharedPreferences(
            RouterAiDraftStore.PREFERENCES, Context.MODE_PRIVATE)
        preferences.edit().clear().commit()
        try {
            val adapter = RouterAiDraftPortAdapter()
            val input = "我主动确认保存的 AI 草稿"
            val id = adapter.createApprovedDraft(context, input)
            assertTrue(id.startsWith("router-ai-"))
            assertFalse(adapter.consumeFreshPermit(context, id, "被替换的文字"))
            assertFalse(adapter.consumeFreshPermit(context, id, input))
            val second = adapter.createApprovedDraft(context, "另一条已确认草稿")
            assertTrue(adapter.consumeFreshPermit(context, second, "另一条已确认草稿"))
            assertFalse(adapter.consumeFreshPermit(context, second, "另一条已确认草稿"))
        } finally {
            preferences.edit().clear().commit()
        }
    }

    @Test fun stableTodoWireValueHasNotChanged() {
        assertEquals("dev.omniflow.todos.ITEM_ID", WorkspaceIntentContracts.TODO_ITEM)
        assertEquals(TodoReminders.EXTRA_ITEM, WorkspaceIntentContracts.TODO_ITEM)
    }
}
