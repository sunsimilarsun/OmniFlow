package dev.omniflow.omniflow

import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.app.role.RoleManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Platform HOME choices use standard Robolectric PackageManager/RoleManager shadows.
 * Registry, preferences, files and component operations execute production code.
 * These tests do not substitute for Android HOME role device acceptance. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class HomeModuleMutationGuardTest {
    private lateinit var context: Context
    private lateinit var own: ComponentName
    private lateinit var other: ComponentName
    private val active = "2-${"a".repeat(64)}.jar"
    private val previous = "1-${"b".repeat(64)}.jar"
    private val homeIntent get() = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        .addCategory(Intent.CATEGORY_DEFAULT)
    private var candidates = emptyList<ResolveInfo>()
    private fun select(component: ComponentName?) {
        shadowOf(context.packageManager).setShouldShowActivityChooser(component == null)
        shadowOf(context.packageManager).setResolveInfosForIntent(homeIntent,
            if (component == null) candidates else candidates.filter {
                ComponentName(it.activityInfo.packageName, it.activityInfo.name) == component })
    }
    private val deniedContext get() = object : ContextWrapper(context) {
        override fun getPackageManager(): PackageManager = throw SecurityException("fixture unavailable")
    }
    private fun becomingDefaultContext(checks: AtomicInteger) = object : ContextWrapper(context) {
        override fun getSystemService(name: String): Any? {
            val service = super.getSystemService(name)
            if (name == Context.ROLE_SERVICE && checks.incrementAndGet() == 2)
                shadowOf(service as RoleManager).addHeldRole(RoleManager.ROLE_HOME)
            return service
        }
    }
    private val registry get() = context.getSharedPreferences("omniflow_zip_probe_v1_home", Context.MODE_PRIVATE)
    private val toggles get() = context.getSharedPreferences("omniflow_modules_v1", Context.MODE_PRIVATE)
    private val directory get() = File(context.noBackupFilesDir, "omniflow_zip_probe_home")

    @Before fun setup() {
        context = ApplicationProvider.getApplicationContext()
        ModuleProfileAssets.configure(context, coreOnly = true)
        own = ComponentName(context.packageName, "dev.omniflow.omniflow.OmniHomeActivity")
        other = ComponentName("example.launcher", "example.launcher.Home")
        val pm = context.packageManager
        candidates = listOf(own, other).map { component ->
            val info = shadowOf(pm).addActivityIfNotPresent(component)
            info.enabled = true
            info.exported = true
            info.applicationInfo.enabled = true
            ResolveInfo().apply { activityInfo = info; isDefault = true }
        }
        select(own)
        pm.setComponentEnabledSetting(own, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
        registry.edit().clear().putString("active", active).putString("previous", previous).commit()
        toggles.edit().clear().commit()
        directory.mkdirs()
        File(directory, active).writeText("preserve-current")
        File(directory, previous).writeText("preserve-previous")
    }

    @After fun cleanup() {
        registry.edit().clear().commit()
        toggles.edit().clear().commit()
        directory.deleteRecursively()
        ModuleBuildProfile.invalidate()
        select(null)
        candidates = emptyList()
    }

    private fun assertPreserved() {
        assertEquals(active, registry.getString("active", null))
        assertEquals(previous, registry.getString("previous", null))
        assertEquals("preserve-current", File(directory, active).readText())
        assertEquals("preserve-previous", File(directory, previous).readText())
        assertTrue(ModulePreferences.isRequestedEnabled(context, "home"))
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
            context.packageManager.getComponentEnabledSetting(own))
    }

    @Test fun currentHomeRefusesDisableBeforePersistingToggle() {
        try { ModulePreferences.setEnabled(context, "home", false); fail("must refuse") }
        catch (e: HomeModuleMutationGuard.Blocked) { assertEquals("HOME_DEFAULT_ACTIVE", e.code) }
        assertPreserved()
    }

    @Test fun becomingDefaultBeforeDeactivationPreservesDisablePreferenceAndCode() {
        select(other)
        val checks = AtomicInteger()
        try { ModulePreferences.setEnabled(becomingDefaultContext(checks), "home", false); fail("must refuse") }
        catch (e: HomeModuleMutationGuard.Blocked) { assertEquals("HOME_DEFAULT_ACTIVE", e.code) }
        assertEquals(2, checks.get())
        assertPreserved()
    }

    @Test fun becomingDefaultBeforeDeactivationPreservesUninstallRegistrationAndCode() {
        select(other)
        val checks = AtomicInteger()
        assertEquals("HOME_DEFAULT_ACTIVE", ZipProbeRuntime.uninstall(becomingDefaultContext(checks), "home").code)
        assertEquals(2, checks.get())
        assertPreserved()
    }

    @Test @Config(sdk = [28]) fun android28DefaultHomeHasTheSameProtection() {
        assertEquals("HOME_DEFAULT_ACTIVE", ZipProbeRuntime.uninstall(context, "home").code)
        assertPreserved()
    }

    @Test @Config(sdk = [27]) fun unsupportedPlatformCannotMutateHome() {
        assertEquals("ANDROID_API_UNSUPPORTED", HomeModuleMutationGuard.rejection(context, "home")?.code)
        assertPreserved()
    }

    @Test fun heldAndroidHomeRoleBlocksEvenIfResolverWouldSuggestAnotherActivity() {
        select(other)
        shadowOf(context.getSystemService(RoleManager::class.java)).addHeldRole(RoleManager.ROLE_HOME)
        assertEquals("HOME_DEFAULT_ACTIVE", ZipProbeRuntime.uninstall(context, "home").code)
        assertPreserved()
    }

    @Test fun currentHomeRefusesDirectComponentDisable() {
        try { ModuleSystemComponentSwitch.deactivate(context, "home"); fail("must refuse") }
        catch (e: HomeModuleMutationGuard.Blocked) { assertEquals("HOME_DEFAULT_ACTIVE", e.code) }
        assertPreserved()
    }

    @Test fun currentHomeRefusesInstallBeforeOpeningSourceOrCreatingIncomingFile() {
        val result = ZipProbeRuntime.install(context, Uri.parse("content://missing.fixture/new.zip"), "home")
        assertEquals("HOME_DEFAULT_ACTIVE", result.code)
        assertTrue(result.message.contains("系统设置"))
        assertEquals(setOf(active, previous), directory.list()!!.toSet())
        assertPreserved()
    }

    @Test fun currentHomeRefusesUninstallAndRetainsBothVersions() {
        assertEquals("HOME_DEFAULT_ACTIVE", ZipProbeRuntime.uninstall(context, "home").code)
        assertPreserved()
    }

    @Test fun currentHomeRefusesExplicitAndAutomaticRollback() {
        assertEquals("HOME_DEFAULT_ACTIVE", ZipProbeRuntime.rollback(context, "home").code)
        // Invalid fixture bytes force verifyActive into its automatic recovery path.
        assertEquals("HOME_DEFAULT_ACTIVE", ZipProbeRuntime.verifyActive(context, "home").code)
        assertPreserved()
    }

    @Test fun unresolvedDefaultAndResolutionErrorsFailClosed() {
        select(null)
        assertEquals("HOME_ROLE_UNRESOLVED", ZipProbeRuntime.uninstall(context, "home").code)
        assertEquals("HOME_ROLE_UNRESOLVED", HomeModuleMutationGuard.rejection(deniedContext, "home")?.code)
        assertPreserved()
    }

    @Test fun disabledOrNonExportedAlternativeIsNotSafe() {
        select(other)
        val pm = context.packageManager
        pm.setComponentEnabledSetting(other, PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
        // Some resolvers fall back to the still-enabled OmniFlow HOME when the
        // selected alternative is disabled; either result must reject mutation.
        assertNotNull(HomeModuleMutationGuard.rejection(context, "home"))
        pm.setComponentEnabledSetting(other, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
        shadowOf(pm).addActivityIfNotPresent(other).exported = false
        assertNotNull(HomeModuleMutationGuard.rejection(context, "home"))
        shadowOf(pm).addActivityIfNotPresent(other).exported = true
        pm.setApplicationEnabledSetting(other.packageName, PackageManager.COMPONENT_ENABLED_STATE_DISABLED, 0)
        assertNotNull(HomeModuleMutationGuard.rejection(context, "home"))
        assertPreserved()
    }

    @Test fun selectedWorkingAlternativeAllowsDisable() {
        select(other)
        assertNull(HomeModuleMutationGuard.rejection(context, "home"))
        ModulePreferences.setEnabled(context, "home", false)
        assertFalse(ModulePreferences.isRequestedEnabled(context, "home"))
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            context.packageManager.getComponentEnabledSetting(own))
        assertEquals(active, registry.getString("active", null))
        assertTrue(File(directory, active).exists())
    }

    @Test fun selectedWorkingAlternativeAllowsUninstallButPreservesBusinessFiles() {
        select(other)
        val business = File(directory, "layout.json").apply { writeText("business-data") }
        assertEquals("MODULE_UNINSTALLED", ZipProbeRuntime.uninstall(context, "home").code)
        assertNull(registry.getString("active", null))
        assertFalse(File(directory, active).exists())
        assertFalse(File(directory, previous).exists())
        assertEquals("business-data", business.readText())
    }

    @Test fun otherModulesDoNotQueryOrDependOnHomeRole() {
        assertNull(HomeModuleMutationGuard.rejection(deniedContext, "notes"))
        assertNull(HomeModuleMutationGuard.rejection(deniedContext, "media"))
    }

    @Test fun firstInstallWithDisabledComponentDoesNotRequireAnExistingDefault() {
        registry.edit().clear().commit()
        directory.listFiles()?.forEach { it.delete() }
        context.packageManager.setComponentEnabledSetting(own,
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
        select(null)
        assertNull(HomeModuleMutationGuard.rejection(context, "home", allowFreshInstall = true))
        val result = ZipProbeRuntime.install(context, Uri.parse("content://missing.fixture/new.zip"), "home")
        assertEquals("SOURCE_READ_FAILED", result.code)
        assertNull(registry.getString("active", null))
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            context.packageManager.getComponentEnabledSetting(own))
    }

    @Test fun existingDisabledHomeDoesNotUseFirstInstallException() {
        context.packageManager.setComponentEnabledSetting(own,
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
        context.packageManager.setComponentEnabledSetting(other,
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
        select(null)
        assertEquals("HOME_ROLE_UNRESOLVED",
            ZipProbeRuntime.install(context, Uri.parse("content://missing.fixture/new.zip"), "home").code)
        assertEquals(active, registry.getString("active", null))
        assertTrue(File(directory, active).exists())
    }
}
