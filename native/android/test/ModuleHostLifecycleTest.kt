package dev.omniflow.omniflow

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Before
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class ModuleHostLifecycleTest {
    private lateinit var context: Context

    @Before fun reset() {
        context = ApplicationProvider.getApplicationContext()
        ModuleProfileAssets.configure(context, coreOnly = true)
        context.getSharedPreferences("omniflow_modules_v1", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("omniflow_zip_probe_v1_notes", Context.MODE_PRIVATE).edit()
            .clear().putString("active", "1-${"b".repeat(64)}.jar").commit()
    }

    @After fun resetDeclaration() { ModuleBuildProfile.invalidate() }

    @Test fun restoringHostedAiEnvelopePreservesTheDraftButRevokesAutomaticSend() {
        val requestId = "router-ai-123e4567-e89b-12d3-a456-426614174000"
        for (restored in listOf(false, true)) {
            val launch = WorkspaceLaunch("native:1", WorkspaceDestination.AI_HANDOFF,
                aiInput = "保留待确认草稿", aiRequestId = requestId, aiAutoSendAllowed = true)
            val intent = ModuleHostActivity.intentFor(context, "ai", "chat")
                .putExtra(ModuleHostActivity.EXTRA_WORKSPACE_LAUNCH,
                    org.json.JSONObject(launch.toWire()).toString())
            val controller = Robolectric.buildActivity(ModuleHostActivity::class.java, intent)
            try {
                if (restored) controller.create(Bundle()) else controller.create()
                val envelope = org.json.JSONObject(controller.get().intent
                    .getStringExtra(ModuleHostActivity.EXTRA_WORKSPACE_LAUNCH)!!)
                assertEquals(!restored, envelope.getBoolean("aiAutoSendAllowed"))
                assertEquals(requestId, envelope.getString("aiRequestId"))
                assertEquals("保留待确认草稿", envelope.getString("aiInput"))
                assertEquals("native:1", envelope.getString("requestId"))
            } finally { controller.destroy() }
        }
    }

    @Test fun todoReceiverHasOneFixedOwnerAndCannotBeAnActivityOrService() {
        val name = "dev.omniflow.omniflow.TodoAlarmReceiver"
        assertEquals("todo", ModuleHostContractV1.systemOwner(name))
        assertEquals(setOf(name), ModuleHostContractV1.systemComponentNames("todo"))
        assertTrue(ModuleHostContractV1.needsSpecialSystemHost("todo"))
        assertTrue(ModuleHostContractV1.acceptsScreen("todo", "reminders"))
        assertTrue(ModuleSystemComponentSwitch.acceptsType(name, MissingReceiver::class.java))
        assertFalse(ModuleSystemComponentSwitch.acceptsType(name, Service::class.java))
        assertNull(ModuleHostContractV1.systemOwner("attacker.TodoAlarmReceiver"))
    }

    @Test fun missingTodoZipDropsAnOldSystemDeliveryWithoutCrashingCore() {
        val receiver = OmniHostComponentFactory().instantiateReceiver(javaClass.classLoader!!,
            "dev.omniflow.omniflow.TodoAlarmReceiver", Intent(Intent.ACTION_BOOT_COMPLETED))
        assertTrue(receiver is OmniHostComponentFactory.UnavailableReceiver)
        receiver.onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertFalse(ModuleSystemComponentSwitch.activateVerified(context, "todo"))
        assertFalse(ModuleSystemComponentSwitch.isActive(context, "todo"))
    }

    @Test @Config(sdk = [27]) fun preFactoryAndroidNeverActivatesOptionalSystemComponents() {
        assertFalse(ModuleSystemComponentSwitch.activateVerified(context, "todo"))
        assertFalse(ModuleSystemComponentSwitch.isActive(context, "todo"))
        ModuleSystemComponentSwitch.deactivate(context, "todo")
    }

    @Test fun disableWaitsForAnInFlightActivationBeforeCompleting() {
        context.getSharedPreferences("omniflow_modules_v1", Context.MODE_PRIVATE).edit()
            .putStringSet("disabled_module_ids", setOf("todo")).commit()
        val activationReading = CountDownLatch(1)
        val releaseActivation = CountDownLatch(1)
        val disabling = CountDownLatch(1)
        val disabled = CountDownLatch(1)
        val controlled = object : ContextWrapper(context) {
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
                if (name == "omniflow_modules_v1") {
                    activationReading.countDown()
                    check(releaseActivation.await(5, TimeUnit.SECONDS))
                }
                return super.getSharedPreferences(name, mode)
            }
        }
        val executor = Executors.newFixedThreadPool(2)
        try {
            // A requested-disabled module takes the real activation path but
            // never loads untrusted/fake code. Pause its preference recheck.
            val activation = executor.submit<Boolean> {
                ModuleSystemComponentSwitch.activateVerified(controlled, "todo")
            }
            assertTrue(activationReading.await(5, TimeUnit.SECONDS))
            val stopping = executor.submit {
                disabling.countDown()
                ModuleSystemComponentSwitch.deactivate(context, "todo")
                disabled.countDown()
            }
            assertTrue(disabling.await(5, TimeUnit.SECONDS))
            assertFalse("Disable must not report completion before older activation exits",
                disabled.await(100, TimeUnit.MILLISECONDS))
            releaseActivation.countDown()
            assertTrue(activation.get(5, TimeUnit.SECONDS))
            stopping.get(5, TimeUnit.SECONDS)
            assertEquals(0L, disabled.count)
            assertFalse(ModuleSystemComponentSwitch.isActive(context, "todo"))
        } finally {
            releaseActivation.countDown()
            executor.shutdownNow()
        }
    }

    @Test fun duplicateJobsAreNotQueuedAndDisableRemovesPendingWork() {
        val controller = Robolectric.buildService(ModuleHostService::class.java).create()
        val service = controller.get()
        val worker = worker(service)
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        try {
            worker.execute {
                started.countDown()
                try { release.await(5, TimeUnit.SECONDS) } catch (_: InterruptedException) { }
            }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            val request = ModuleHostService.intentFor(context, "notes", "index", "same_token")
            service.onStartCommand(request, 0, 1)
            service.onStartCommand(request, 0, 2)
            assertEquals(1, worker.queue.size)
            service.onStartCommand(Intent(), 0, 3)
            assertFalse(shadowOf(service).isStoppedBySelf)
            ModulePreferences.setEnabled(context, "notes", false)
            assertEquals(0, worker.queue.size)
            assertTrue(shadowOf(service).isStoppedBySelf)
        } finally {
            release.countDown()
            controller.destroy()
        }
    }

    @Test fun hostQueueIsBoundedAndDestroyDiscardsAllPendingJobs() {
        val controller = Robolectric.buildService(ModuleHostService::class.java).create()
        val service = controller.get()
        val worker = worker(service)
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        try {
            worker.execute {
                started.countDown()
                try { release.await(5, TimeUnit.SECONDS) } catch (_: InterruptedException) { }
            }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            for (index in 1..20) service.onStartCommand(
                ModuleHostService.intentFor(context, "notes", "index", "job_$index"), 0, index)
            assertEquals(8, worker.queue.size)
            controller.destroy()
            assertTrue(worker.isShutdown)
            assertEquals(0, worker.queue.size)
        } finally { release.countDown() }
    }

    @Test fun disablingAnOpenBrowserClosesItsHostAndReleasesTheDelegate() {
        ModuleProfileAssets.configure(context, coreOnly = false)
        val controller = Robolectric.buildActivity(TestBrowserHost::class.java).setup()
        val activity = controller.get()
        ModulePreferences.setEnabled(context, "browser", false)
        assertTrue(activity.isFinishing)
        controller.pause().stop().destroy()
        assertEquals(1, activity.destroyedScreens)
    }

    @Test fun updatingRegistrationWhileScreenVerificationWaitsClosesTheOldHost() {
        val controller = Robolectric.buildActivity(ModuleHostActivity::class.java,
            ModuleHostActivity.intentFor(context, "notes", "library"))
        val host = controller.get()
        val executor = ModuleHostActivity::class.java.getDeclaredField("worker")
            .apply { isAccessible = true }.get(host) as ExecutorService
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        try {
            executor.execute {
                started.countDown()
                try { release.await(5, TimeUnit.SECONDS) } catch (_: InterruptedException) { }
            }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            controller.setup()
            context.getSharedPreferences("omniflow_zip_probe_v1_notes", Context.MODE_PRIVATE).edit()
                .putString("active", "2-${"c".repeat(64)}.jar").commit()
            ModulePreferences.notifyAvailabilityChanged("notes")
            assertTrue(host.isFinishing)
            controller.pause().stop().destroy()
            assertTrue(executor.isShutdown)
        } finally { release.countDown() }
    }

    private fun worker(service: ModuleHostService): ThreadPoolExecutor =
        ModuleHostService::class.java.getDeclaredField("worker").apply { isAccessible = true }
            .get(service) as ThreadPoolExecutor

    class MissingReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = Unit
    }

    class TestBrowserHost : BrowserHostActivity() {
        var destroyedScreens = 0
        override fun builtInScreen() = object : HostedBrowserScreen(this@TestBrowserHost) {
            override fun onDestroy() { destroyedScreens++ }
        }
    }
}
