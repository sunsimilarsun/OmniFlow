package dev.omniflow.omniflow

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ModuleInstallJournalTest {
    @Test fun onlyOneInstallSessionMayBePendingAndCallbackMustMatchToken() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("omniflow_module_installer_v1", Context.MODE_PRIVATE)
            .edit().clear().commit()
        try {
            assertTrue(ModuleInstallJournal.begin(context, "media", 123, "nonce_0123456789abcdef"))
            assertFalse(ModuleInstallJournal.begin(context, "browser", 124, "nonce_0123456789abcdee"))
            assertFalse(ModuleInstallJournal.matches(context, "browser", 123, "nonce_0123456789abcdef"))
            assertFalse(ModuleInstallJournal.matches(context, "media", 123, "forged_nonce"))
            assertTrue(ModuleInstallJournal.matches(context, "media", 123, "nonce_0123456789abcdef"))
            ModuleInstallJournal.clear(context, "browser", 123)
            assertTrue(ModuleInstallJournal.active(context) != null)
            ModuleInstallJournal.clear(context, "media", 123)
            assertNull(ModuleInstallJournal.active(context))
        } finally {
            context.getSharedPreferences("omniflow_module_installer_v1", Context.MODE_PRIVATE)
                .edit().clear().commit()
        }
    }
}
