package dev.omniflow.omniflow

import android.content.ComponentName
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.content.pm.Signature
import android.content.pm.SigningInfo
import android.content.res.Resources
import android.content.res.XmlResourceParser
import android.os.Bundle
import android.os.CancellationSignal
import android.os.OperationCanceledException
import java.lang.reflect.Proxy
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.Resetter
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowApplicationPackageManager
import org.robolectric.shadows.ShadowSigningInfo
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory

/** Synthetic public metadata only; these counts do not assert any third-party app works. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], shadows = [StaticDiagnosticsPackageManager::class])
@LooperMode(LooperMode.Mode.PAUSED)
class NativeStaticShortcutDiagnosticsTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val owner = StaticDiagnosticsPackageManager.OWNER

    @Before fun setUp() { StaticDiagnosticsPackageManager.resetDiagnosticsFixture() }
    @After fun tearDown() { StaticDiagnosticsPackageManager.resetDiagnosticsFixture() }
    private fun scan(signal: CancellationSignal = CancellationSignal()): NativeStaticShortcuts.Scan {
        val task = FutureTask { NativeStaticShortcuts.scan(app, signal, owner) }
        Thread(task, "static-diagnostics-fixture").apply { isDaemon = true }.start()
        return task.get(5, TimeUnit.SECONDS)
    }
    private fun xml(rows: String) = "<shortcuts xmlns:android=\"http://schemas.android.com/apk/res/android\">$rows</shortcuts>"
    private fun row(id: String, target: String = "Allowed", label: String = id, data: String = "") =
        "<shortcut android:shortcutId=\"$id\" android:shortcutShortLabel=\"$label\">" +
            "<intent android:action=\"android.intent.action.VIEW\" " +
            (if (target.isEmpty()) "" else "android:targetClass=\"$owner.$target\" ") +
            (if (data.isEmpty()) "" else "android:data=\"$data\" ") + "/></shortcut>"

    @Test fun noLauncherAndAllFilteredAreDifferentCompletedReads() {
        StaticDiagnosticsPackageManager.launchers = emptyList()
        val empty = scan()
        assertEquals("completed", empty.diagnostics.status)
        assertEquals(0, empty.diagnostics.returnedActivities)
        assertEquals(0, empty.visibleLaunchers)

        StaticDiagnosticsPackageManager.launchers = listOf(
            ResolveInfo(),
            StaticDiagnosticsPackageManager.launcher().apply { activityInfo.exported = false },
            StaticDiagnosticsPackageManager.launcher().apply { activityInfo.enabled = false },
            StaticDiagnosticsPackageManager.launcher().apply { activityInfo.applicationInfo = null },
            StaticDiagnosticsPackageManager.launcher().apply { activityInfo.packageName = "org.example.other" })
        val filtered = scan()
        assertEquals("completed", filtered.diagnostics.status)
        assertEquals(5, filtered.diagnostics.returnedActivities)
        assertEquals(5, filtered.diagnostics.skippedActivities)
        assertEquals(0, filtered.visibleLaunchers)
        assertTrue(filtered.candidates.isEmpty())
    }

    @Test fun metadataAbsentAndReadableEmptyXmlAreDifferent() {
        StaticDiagnosticsPackageManager.launchers = listOf(StaticDiagnosticsPackageManager.launcher(metadata = false))
        val absent = scan()
        assertEquals(1, absent.visibleLaunchers)
        assertEquals(1, absent.diagnostics.missingMetadata)
        assertEquals(0, absent.metadataFiles)
        StaticDiagnosticsPackageManager.launchers = listOf(StaticDiagnosticsPackageManager.launcher())
        StaticDiagnosticsPackageManager.xml = xml("")
        val emptyXml = scan()
        assertEquals(1, emptyXml.metadataFiles)
        assertEquals(0, emptyXml.diagnostics.missingMetadata)
        assertEquals(0, emptyXml.diagnostics.declaredCount)
        assertEquals(0, emptyXml.diagnostics.resourceFailures)
        assertEquals(0, emptyXml.diagnostics.rejectedDefinitions)
    }

    @Test fun failedEnumerationIsNotACompletedZeroAndCancellationStillEscapes() {
        StaticDiagnosticsPackageManager.queryError = IllegalStateException("scheme://private?token=secret")
        val failed = scan()
        assertEquals("query_failed", failed.diagnostics.status)
        assertFalse(failed.warnings.joinToString().contains("secret"))
        val signal = CancellationSignal()
        StaticDiagnosticsPackageManager.onQuery = { signal.cancel() }
        val error = runCatching { scan(signal) }.exceptionOrNull()
        assertTrue(error?.cause is OperationCanceledException)
    }

    @Test fun unreadableXmlAndRejectedRowHaveSeparateCounters() {
        StaticDiagnosticsPackageManager.xml = "<wrong/>"
        val broken = scan()
        assertEquals("completed", broken.diagnostics.status)
        assertEquals(1, broken.metadataFiles)
        assertEquals(1, broken.diagnostics.resourceFailures)
        assertEquals(0, broken.diagnostics.rejectedDefinitions)
        StaticDiagnosticsPackageManager.xml = xml(row(""))
        val badRow = scan()
        assertEquals(1, badRow.diagnostics.declaredCount)
        assertEquals(1, badRow.diagnostics.rejectedDefinitions)
        assertEquals(0, badRow.diagnostics.resourceFailures)
        assertTrue(badRow.candidates.isEmpty())
    }

    @Test fun restrictedTargetsReportFixedReasonsWithoutChangingTheirExecutability() {
        StaticDiagnosticsPackageManager.xml = xml(
            row("allowed") + row("hidden", "Hidden") + row("permission", "Permission") +
                row("disabled", "Disabled") + row("missing", "Missing") + row("error", "Error") +
                row("ambiguous", "") + row("unsafe", data = "file:///private-extra"))
        val result = scan()
        assertEquals(8, result.diagnostics.declaredCount)
        assertEquals(listOf("allowed"), result.candidates.filter { it.runnable }.map { it.ref.shortcutId })
        assertEquals(7, result.diagnostics.restrictedCount)
        assertEquals(0, result.diagnostics.resourceFailures)
        val types = result.diagnostics.restrictions.associate { it.id to it.type }
        assertEquals("target_not_exported", types["hidden"])
        assertEquals("permission_required", types["permission"])
        assertEquals("target_disabled", types["disabled"])
        assertEquals("target_unavailable", types["missing"])
        assertEquals("target_unavailable", types["error"])
        assertEquals("ambiguous_target", types["ambiguous"])
        assertEquals("invalid_definition", types["unsafe"])
        assertFalse(result.diagnostics.toString().contains("private-extra"))
        assertFalse(result.diagnostics.toString().contains("token="))
    }

    @Test fun duplicateIdsWithinXmlAndAcrossLaunchersAreCountedWithoutChangingSelection() {
        StaticDiagnosticsPackageManager.xml = xml(row("same") + row("same"))
        val sameFile = scan()
        assertEquals(2, sameFile.diagnostics.declaredCount)
        assertEquals(1, sameFile.diagnostics.duplicateCount)
        assertEquals(1, sameFile.diagnostics.rejectedDefinitions)
        assertEquals(1, sameFile.candidates.size)

        StaticDiagnosticsPackageManager.xml = xml(row("same"))
        StaticDiagnosticsPackageManager.launchers = listOf(StaticDiagnosticsPackageManager.launcher(),
            StaticDiagnosticsPackageManager.launcher("OtherLauncher"))
        val crossLauncher = scan()
        assertEquals(2, crossLauncher.diagnostics.declaredCount)
        assertEquals(1, crossLauncher.diagnostics.duplicateCount)
        assertEquals(1, crossLauncher.diagnostics.restrictedCount)
        assertEquals("duplicate_id", crossLauncher.diagnostics.restrictions.single().type)
        assertFalse(crossLauncher.candidates.single().runnable)
    }

    @Test fun aliasMetadataIsReadOnlyFromTheDeclaringAlias() {
        val alias = StaticDiagnosticsPackageManager.launcher("Alias", metadata = false).apply {
            activityInfo.targetActivity = "$owner.RealLauncher"
        }
        StaticDiagnosticsPackageManager.launchers = listOf(alias)
        assertEquals(1, scan().diagnostics.missingMetadata)
        assertTrue(StaticDiagnosticsPackageManager.activityReads.isEmpty())
        alias.activityInfo.metaData = Bundle().apply { putInt(NativeStaticShortcuts.METADATA, StaticDiagnosticsPackageManager.XML_ID) }
        StaticDiagnosticsPackageManager.xml = xml(row("scan"))
        val result = scan()
        assertEquals("$owner.Alias", result.candidates.single().ref.launcher)
        assertFalse(StaticDiagnosticsPackageManager.activityReads.contains("$owner.RealLauncher"))
    }

    @Test fun restrictionDetailsAreBoundedAndStripFormattingControls() {
        StaticDiagnosticsPackageManager.xml = xml((0 until 16).joinToString("") {
            row("id$it-" + "x".repeat(100), "Hidden", "\u202E" + "label".repeat(30))
        })
        val result = scan()
        assertEquals(16, result.diagnostics.restrictedCount)
        assertEquals(12, result.diagnostics.restrictions.size)
        assertTrue(result.diagnostics.restrictions.all { it.id.length <= 80 && it.label.length <= 80 })
        assertTrue(result.diagnostics.restrictions.none { '\u202E' in it.label })
    }
}

@Implements(className = "android.app.ApplicationPackageManager", isInAndroidSdk = false)
class StaticDiagnosticsPackageManager : ShadowApplicationPackageManager() {
    @Implementation override fun queryIntentActivities(intent: Intent, flags: Int): MutableList<ResolveInfo> {
        if (intent.action == Intent.ACTION_MAIN && intent.categories?.contains(Intent.CATEGORY_LAUNCHER) == true) {
            check(intent.`package` == OWNER)
            onQuery?.invoke()
            queryError?.let { throw it }
            return launchers.toMutableList()
        }
        if (intent.action == Intent.ACTION_VIEW && intent.`package` == OWNER)
            return mutableListOf(ResolveInfo().apply { activityInfo = component("Allowed") },
                ResolveInfo().apply { activityInfo = component("Another") })
        return super.queryIntentActivities(intent, flags)
    }
    @Implementation override fun getPackageInfo(packageName: String, flags: Int): PackageInfo {
        if (packageName != OWNER) return super.getPackageInfo(packageName, flags)
        return PackageInfo().apply {
            this.packageName = OWNER; applicationInfo = application(); longVersionCode = 1L; lastUpdateTime = 1L
            signingInfo = SigningInfo().also {
                Shadow.extract<ShadowSigningInfo>(it).setSignatures(arrayOf(Signature("diagnostic-fixture".toByteArray())))
            }
        }
    }
    @Implementation override fun getActivityInfo(component: ComponentName, flags: Int): ActivityInfo {
        if (component.packageName != OWNER) return super.getActivityInfo(component, flags)
        activityReads += component.className
        val name = component.className.substringAfterLast('.')
        if (name == "Missing") throw PackageManager.NameNotFoundException("sensitive-target")
        if (name == "Error") throw IllegalStateException("scheme://private-extra?token=secret")
        return component(name).apply {
            if (name == "Hidden") exported = false
            if (name == "Disabled") enabled = false
            if (name == "Permission") permission = "$OWNER.permission.PRIVATE"
        }
    }
    @Implementation override fun getApplicationInfo(packageName: String, flags: Int): ApplicationInfo =
        if (packageName == OWNER) application() else super.getApplicationInfo(packageName, flags)
    @Implementation override fun getApplicationEnabledSetting(packageName: String): Int =
        if (packageName == OWNER) PackageManager.COMPONENT_ENABLED_STATE_DEFAULT else super.getApplicationEnabledSetting(packageName)
    @Implementation override fun getComponentEnabledSetting(component: ComponentName): Int =
        if (component.packageName == OWNER) PackageManager.COMPONENT_ENABLED_STATE_DEFAULT else super.getComponentEnabledSetting(component)
    @Implementation override fun getResourcesForApplication(info: ApplicationInfo): Resources =
        if (info.packageName == OWNER) RuntimeEnvironment.getApplication().resources else super.getResourcesForApplication(info)
    @Implementation fun getXml(packageName: String, resource: Int, info: ApplicationInfo?): XmlResourceParser? {
        if (packageName != OWNER || resource != XML_ID) return null
        val parser = XmlPullParserFactory.newInstance().apply { isNamespaceAware = true }.newPullParser().apply {
            setInput(xml.reader())
        }
        return Proxy.newProxyInstance(XmlResourceParser::class.java.classLoader, arrayOf(XmlResourceParser::class.java)) { _, method, args ->
            when (method.name) {
                "close" -> Unit
                "getAttributeResourceValue" -> args!!.last()
                "getAttributeBooleanValue" -> parser.getAttributeValue(args!![0] as String?, args[1] as String)?.toBooleanStrictOrNull() ?: args[2]
                else -> XmlPullParser::class.java.getMethod(method.name, *method.parameterTypes).invoke(parser, *(args ?: emptyArray()))
            }
        } as XmlResourceParser
    }
    companion object {
        const val OWNER = "org.example.staticdiagnostics"
        const val XML_ID = 0x7f0f0042
        var launchers: List<ResolveInfo> = emptyList()
        var xml = "<shortcuts/>"
        var queryError: RuntimeException? = null
        var onQuery: (() -> Unit)? = null
        val activityReads = mutableListOf<String>()
        private fun application() = ApplicationInfo().apply { packageName = OWNER; enabled = true; nonLocalizedLabel = "诊断示例" }
        private fun component(shortName: String) = ActivityInfo().apply {
            packageName = OWNER; name = "$OWNER.$shortName"; applicationInfo = application(); enabled = true; exported = true
        }
        fun launcher(name: String = "Launcher", metadata: Boolean = true) = ResolveInfo().apply {
            activityInfo = component(name).apply {
                if (metadata) metaData = Bundle().apply { putInt(NativeStaticShortcuts.METADATA, XML_ID) }
            }
        }
        @JvmStatic @Resetter fun resetDiagnosticsFixture() {
            launchers = listOf(launcher()); xml = "<shortcuts/>"; queryError = null; onQuery = null; activityReads.clear()
        }
    }
}
