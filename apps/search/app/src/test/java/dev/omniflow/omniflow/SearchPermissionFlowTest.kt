package dev.omniflow.omniflow

import android.Manifest
import android.app.Activity
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowActivity
import java.util.concurrent.TimeUnit

/** Real Activity/View journeys. Platform grants and system chooser results are simulated;
 * this verifies our navigation and saved state, not an OEM permission controller.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "zh-rCN-w360dp-h800dp-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class SearchPermissionFlowTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Before fun resetPermissionsAndPreferences() {
        shadowOf(app).denyPermissions(Manifest.permission.READ_CONTACTS, Manifest.permission.READ_CALENDAR)
        shadowOf(app.packageManager).setShouldShowRequestPermissionRationale(Manifest.permission.READ_CONTACTS, false)
        app.getSharedPreferences("search_permission_requests", Context.MODE_PRIVATE).edit().clear().commit()
        OmniUiPreferences.write(app, SearchUiPreferences())
        NativeRouteStore.save(app, NativeRouteStore.defaults())
    }

    private fun views(root: View): List<View> = buildList {
        add(root)
        if (root is ViewGroup) for (index in 0 until root.childCount) addAll(views(root.getChildAt(index)))
    }

    private fun await(note: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12)
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS)
            if (condition()) return
            Thread.sleep(8)
        }
        fail("Timed out: $note")
    }

    private fun permissionRow(activity: Activity, title: String): View? = views(activity.window.decorView)
        .firstOrNull { it.isClickable && it.contentDescription?.toString()?.startsWith("$title，") == true }

    private fun clickPermission(activity: Activity, title: String) {
        await("permission row $title") { permissionRow(activity, title) != null }
        assertTrue(permissionRow(activity, title)!!.performClick())
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun product() = Robolectric.buildActivity(SearchAccessActivity::class.java).setup()

    private data class PermissionLaunch(val request: ShadowActivity.PermissionsRequest, val systemIntent: Intent) {
        val requestedPermissions get() = request.requestedPermissions
    }

    private fun consumeContactRequest(activity: Activity): PermissionLaunch {
        val request = requireNotNull(shadowOf(activity).lastRequestedPermission)
        assertArrayEquals(arrayOf(Manifest.permission.READ_CONTACTS), request.requestedPermissions)
        // requestPermissions really starts Android's permission-controller Activity on API 33.
        val system = requireNotNull(shadowOf(activity).nextStartedActivity)
        assertEquals("android.content.pm.action.REQUEST_PERMISSIONS", system.action)
        assertNull("one click must start only one system permission request", shadowOf(activity).nextStartedActivity)
        return PermissionLaunch(request, system)
    }

    private fun replyToPermission(activity: Activity, launch: PermissionLaunch,
                                  permissions: Array<out String>, results: IntArray) {
        val payload = if (permissions.isEmpty() && results.isEmpty()) null else Intent()
            .putExtra("android.content.pm.extra.REQUEST_PERMISSIONS_NAMES", permissions)
            .putExtra("android.content.pm.extra.REQUEST_PERMISSIONS_RESULTS", results)
        // Deliver through Activity.dispatchActivityResult, exactly as the permission controller
        // returns. This clears Android's in-flight request before invoking our public callback.
        shadowOf(activity).receiveResult(launch.systemIntent,
            if (payload == null) Activity.RESULT_CANCELED else Activity.RESULT_OK, payload)
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun openingPermissionDetailsAndReturningNeverRequestsAuthorization() {
        val controller = Robolectric.buildActivity(SearchAccessActivity::class.java).setup()
        try {
            shadowOf(Looper.getMainLooper()).idle()
            assertNull(shadowOf(controller.get()).nextStartedActivity)
            assertNull(shadowOf(controller.get()).lastRequestedPermission)
            controller.pause().resume()
            shadowOf(Looper.getMainLooper()).idle()
            assertNull(shadowOf(controller.get()).nextStartedActivity)
            controller.recreate()
            shadowOf(Looper.getMainLooper()).idle()
            assertNull(shadowOf(controller.get()).nextStartedActivity)
            assertNull(shadowOf(controller.get()).lastRequestedPermission)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun hubAuthorizationButtonOpensSystemSelectionOnceAndRecreationDoesNotReplayIt() {
        val hub = Robolectric.buildActivity(SearchSettingsHubActivity::class.java).setup()
        val accessIntent: Intent
        try {
            val button = views(hub.get().window.decorView).filterIsInstance<Button>()
                .single { it.text.toString() == "权限与能力" }
            assertTrue(button.performClick())
            accessIntent = requireNotNull(shadowOf(hub.get()).nextStartedActivity)
            assertEquals(SearchAccessActivity::class.java.name, accessIntent.component?.className)
            assertFalse(accessIntent.hasExtra("request_permission"))
        } finally { hub.pause().stop().destroy() }

        shadowOf(app.getSystemService(RoleManager::class.java)).addAvailableRole(RoleManager.ROLE_ASSISTANT)
        val controller = Robolectric.buildActivity(SearchAccessActivity::class.java, accessIntent).setup()
        try {
            assertNull(shadowOf(controller.get()).nextStartedActivity)
            views(controller.get().window.decorView).filterIsInstance<Button>()
                .single { it.text.toString() == "获取助手权限" }.performClick()
            val first = requireNotNull(shadowOf(controller.get()).nextStartedActivity)
            assertTrue(first.action in setOf("android.app.role.action.REQUEST_ROLE",
                Settings.ACTION_VOICE_INPUT_SETTINGS, Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
            assertNull(shadowOf(controller.get()).nextStartedActivity)
            assertFalse(controller.get().intent.hasExtra("request_permission"))
            // Cancel/return to our screen. No second request is sent from onResume.
            controller.pause().resume()
            shadowOf(Looper.getMainLooper()).idle()
            assertNull(shadowOf(controller.get()).nextStartedActivity)
            controller.recreate()
            shadowOf(Looper.getMainLooper()).idle()
            assertNull(shadowOf(controller.get()).nextStartedActivity)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun firstContactRequestSurvivesRecreationAndEnablesOnlyTheGrantedScope() {
        val controller = product()
        try {
            clickPermission(controller.get(), "授权联系人")
            val request = consumeContactRequest(controller.get())
            assertArrayEquals(arrayOf(Manifest.permission.READ_CONTACTS), request.requestedPermissions)
            assertNull(shadowOf(controller.get()).nextStartedActivity)
            assertFalse(OmniUiPreferences.read(app).scopes.contacts)

            controller.recreate()
            assertNull(shadowOf(controller.get()).lastRequestedPermission)
            shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)
            replyToPermission(controller.get(), request, request.requestedPermissions,
                intArrayOf(PackageManager.PERMISSION_GRANTED))
            await("contact grant enables its saved search scope") { OmniUiPreferences.read(app).scopes.contacts }
            assertFalse(OmniUiPreferences.read(app).scopes.calendar)
            assertFalse(app.getSharedPreferences("search_permission_requests", Context.MODE_PRIVATE).contains("contacts"))
            assertNull(shadowOf(controller.get()).nextStartedActivity)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun cancelledFirstRequestAfterRecreationCanBeRequestedAgain() {
        val controller = product()
        try {
            clickPermission(controller.get(), "授权联系人")
            val first = consumeContactRequest(controller.get())
            controller.recreate()
            replyToPermission(controller.get(), first, emptyArray(), intArrayOf())
            await("cancelled first request restores the runtime authorization button") {
                permissionRow(controller.get(), "授权联系人") != null
            }
            assertFalse(app.getSharedPreferences("search_permission_requests", Context.MODE_PRIVATE).contains("contacts"))
            assertFalse(OmniUiPreferences.read(app).scopes.contacts)
            clickPermission(controller.get(), "授权联系人")
            val retried = consumeContactRequest(controller.get())
            assertArrayEquals(arrayOf(Manifest.permission.READ_CONTACTS), retried.requestedPermissions)
            assertNull(shadowOf(controller.get()).nextStartedActivity)

            // A mismatched callback is also cancellation, not denial of the requested permission.
            replyToPermission(controller.get(), retried,
                arrayOf(Manifest.permission.READ_CALENDAR), intArrayOf(PackageManager.PERMISSION_DENIED))
            assertFalse(app.getSharedPreferences("search_permission_requests", Context.MODE_PRIVATE).contains("contacts"))
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun cancelledRepeatRequestPreservesTheEarlierDenialHistory() {
        val controller = product()
        try {
            clickPermission(controller.get(), "授权联系人")
            val first = consumeContactRequest(controller.get())
            shadowOf(app.packageManager).setShouldShowRequestPermissionRationale(Manifest.permission.READ_CONTACTS, true)
            replyToPermission(controller.get(), first, first.requestedPermissions,
                intArrayOf(PackageManager.PERMISSION_DENIED))
            clickPermission(controller.get(), "授权联系人")
            val retried = consumeContactRequest(controller.get())
            controller.recreate()
            replyToPermission(controller.get(), retried, emptyArray(), intArrayOf())
            assertTrue(app.getSharedPreferences("search_permission_requests", Context.MODE_PRIVATE).getBoolean("contacts", false))
            assertFalse(OmniUiPreferences.read(app).scopes.contacts)
            assertNull(shadowOf(controller.get()).nextStartedActivity)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun deniedContactRequestOpensAppSettingsAndUsesTheRealGrantAfterReturning() {
        val controller = product()
        try {
            clickPermission(controller.get(), "授权联系人")
            val request = consumeContactRequest(controller.get())
            replyToPermission(controller.get(), request, request.requestedPermissions,
                intArrayOf(PackageManager.PERMISSION_DENIED))
            clickPermission(controller.get(), "前往系统设置授权联系人")
            val settings = requireNotNull(shadowOf(controller.get()).nextStartedActivity)
            assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, settings.action)
            assertEquals("package:${app.packageName}", settings.dataString)
            assertSame("a permanent denial must not issue another runtime request", request.request,
                shadowOf(controller.get()).lastRequestedPermission)

            // Returning without granting cannot turn on search or automatically open settings again.
            controller.pause().resume()
            await("cancelled settings visit remains actionable") {
                permissionRow(controller.get(), "前往系统设置授权联系人") != null
            }
            assertFalse(OmniUiPreferences.read(app).scopes.contacts)
            assertNull(shadowOf(controller.get()).nextStartedActivity)

            clickPermission(controller.get(), "前往系统设置授权联系人")
            assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                shadowOf(controller.get()).nextStartedActivity?.action)
            controller.pause()
            shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)
            controller.resume()
            await("return from settings reads actual grant and enables contact search") {
                OmniUiPreferences.read(app).scopes.contacts
            }
            assertFalse(OmniUiPreferences.read(app).scopes.calendar)
            assertNull(shadowOf(controller.get()).nextStartedActivity)
        } finally { controller.pause().stop().destroy() }
    }
}
