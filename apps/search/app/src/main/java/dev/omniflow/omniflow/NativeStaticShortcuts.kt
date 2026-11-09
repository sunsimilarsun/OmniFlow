package dev.omniflow.omniflow

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Resources
import android.content.res.XmlResourceParser
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Looper
import android.os.OperationCanceledException
import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.util.Locale

/** Read only installed, visible launcher metadata through public PackageManager/resources APIs.
 * Does not load target code, request a role, execute su, or use private application data.
 */
internal object NativeStaticShortcuts {
    const val METADATA = "android.app.shortcuts"
    private const val NS = "http://schemas.android.com/apk/res/android"
    data class Candidate(val ref: StaticShortcutPolicy.Ref, val steps: Int, val problem: String?) {
        val runnable: Boolean get() = problem == null
    }
    data class Scan(val candidates: List<Candidate> = emptyList(), val visibleLaunchers: Int = 0,
                    val metadataFiles: Int = 0, val rejected: Int = 0, val truncated: Boolean = false,
                    val warnings: List<String> = emptyList())
    data class Prepared(val ref: StaticShortcutPolicy.Ref, val stamp: String,
                        val intents: Array<Intent>)

    private fun checkpoint(signal: CancellationSignal?) {
        signal?.throwIfCanceled()
        if (Thread.currentThread().isInterrupted) throw OperationCanceledException()
    }
    private fun workerOnly() = check(Looper.myLooper() != Looper.getMainLooper()) {
        "静态快捷方式读取必须在后台执行"
    }

    @Suppress("DEPRECATION")
    @JvmOverloads
    fun scan(context: Context, cancellation: CancellationSignal? = null, packageName: String? = null): Scan {
        workerOnly(); checkpoint(cancellation)
        require(packageName == null || StaticShortcutPolicy.validPackage(packageName) && packageName != context.packageName) {
            "快捷入口目标应用无效"
        }
        val pm = context.packageManager
        val launchers = try {
            pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                .apply { if (packageName != null) setPackage(packageName) },
                PackageManager.GET_META_DATA).mapNotNull { it.activityInfo }
                .filter { it.packageName != context.packageName && (packageName == null || it.packageName == packageName) && it.enabled &&
                    it.applicationInfo.enabled && it.exported }
                .distinctBy { it.packageName to it.name }
                .sortedWith(compareBy({ it.packageName }, { it.name }))
        } catch (error: RuntimeException) {
            if (error is OperationCanceledException) throw error
            return Scan(warnings = listOf("无法读取可见应用启动入口；未把查询失败当成零个快捷方式。"))
        }
        val found = linkedMapOf<String, Candidate>()
        val warnings = mutableListOf<String>()
        val stamps = mutableMapOf<String, String>()
        var files = 0
        var rejected = 0
        var truncated = launchers.size > StaticShortcutPolicy.MAX_LAUNCHERS
        for (launcher in launchers.take(StaticShortcutPolicy.MAX_LAUNCHERS)) {
            checkpoint(cancellation)
            if (found.size >= StaticShortcutPolicy.MAX_SCAN_ROWS) { truncated = true; break }
            try {
                if ((launcher.metaData?.getInt(METADATA, 0) ?: 0) == 0) continue
                files++
                val stamp = stamps.getOrPut(launcher.packageName) { packageStamp(context, launcher.packageName) }
                val parsed = readDefinitions(context, launcher, cancellation)
                rejected += parsed.rejected
                truncated = truncated || parsed.truncated
                if (parsed.rejected > 0 && warnings.size < 12)
                    warnings += "${launcher.packageName}：${parsed.rejected} 条声明解析失败。"
                val appLabel = pm.getApplicationLabel(launcher.applicationInfo).toString()
                    .filterNot { Character.isISOControl(it) }.take(200).ifBlank { launcher.packageName }
                for (definition in parsed.definitions) {
                    checkpoint(cancellation)
                    if (found.size >= StaticShortcutPolicy.MAX_SCAN_ROWS) { truncated = true; break }
                    var problem = StaticShortcutPolicy.problem(launcher.packageName, definition)
                    var targets = emptyList<String>()
                    if (problem == null) {
                        try { targets = prepareIntents(context, launcher.packageName, definition, cancellation)
                            .map { it.component!!.flattenToString() } }
                        catch (error: OperationCanceledException) { throw error }
                        catch (error: RuntimeException) { problem = error.message ?: "入口无法按普通权限执行" }
                    }
                    val ref = StaticShortcutPolicy.Ref(launcher.packageName, launcher.name,
                        definition.id, StaticShortcutPolicy.boundFingerprint(launcher.packageName,
                            launcher.name, stamp, definition, targets), definition.label, appLabel, definition.iconResource)
                    val identity = StaticShortcutPolicy.hashFields(ref.owner, ref.shortcutId)
                    val previous = found[identity]
                    if (previous == null) found[identity] = Candidate(ref, definition.intents.size, problem)
                    else {
                        rejected++
                        found[identity] = previous.copy(problem = "多个启动入口声明同一快捷方式 ID，暂不选择目标")
                    }
                }
            } catch (error: OperationCanceledException) { throw error }
              catch (_: Exception) {
                rejected++
                if (warnings.size < 12) warnings += "${launcher.packageName}：元数据或资源不可读取；其他应用继续扫描。"
            }
        }
        return Scan(found.values.sortedWith(compareBy({ it.ref.appLabel.lowercase(Locale.ROOT) },
            { it.ref.label.lowercase(Locale.ROOT) }, { it.ref.key })), launchers.size, files,
            rejected, truncated, warnings)
    }

    @Suppress("DEPRECATION")
    private fun readDefinitions(context: Context, launcher: ActivityInfo,
                                signal: CancellationSignal?): StaticShortcutXml.Result {
        val resources = context.packageManager.getResourcesForApplication(launcher.applicationInfo)
        val parser = launcher.loadXmlMetaData(context.packageManager, METADATA)
            ?: throw IllegalArgumentException("静态快捷方式资源不可读取")
        try {
            return StaticShortcutXml.parse(ResourceCursor(resources, parser)) { checkpoint(signal) }
        } finally { parser.close() }
    }

    /** Re-read the exact declaring component, signer/version and full stack before each launch. */
    @Suppress("DEPRECATION")
    fun prepare(context: Context, ref: StaticShortcutPolicy.Ref,
                cancellation: CancellationSignal? = null): Prepared {
        workerOnly(); checkpoint(cancellation)
        require(StaticShortcutPolicy.validRef(ref)) { "静态快捷方式引用无效" }
        require(OmniUiPreferences.read(context).scopes.apps) { "本机应用搜索已关闭；未执行入口" }
        val pm = context.packageManager
        val stamp = packageStamp(context, ref.owner)
        val launchers = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER).setPackage(ref.owner), PackageManager.GET_META_DATA)
        val launcher = launchers.mapNotNull { it.activityInfo }.firstOrNull {
            it.packageName == ref.owner && it.name == ref.launcher && it.enabled &&
                it.applicationInfo.enabled && it.exported
        } ?: throw IllegalArgumentException("原声明入口已移除、停用或不可见，请重新扫描")
        val parsed = readDefinitions(context, launcher, cancellation)
        val definition = parsed.definitions.firstOrNull { it.id == ref.shortcutId }
            ?: throw IllegalArgumentException("原静态快捷方式已移除或不可读取，请重新扫描")
        StaticShortcutPolicy.problem(ref.owner, definition)?.let { throw IllegalArgumentException(it) }
        val intents = prepareIntents(context, ref.owner, definition, cancellation)
        require(StaticShortcutPolicy.boundFingerprint(ref.owner, ref.launcher, stamp, definition,
            intents.map { it.component!!.flattenToString() }) == ref.fingerprint) {
            "应用版本、签名、入口参数或解析目标已变化；请重新试运行并添加，未自动改换目标"
        }
        checkpoint(cancellation)
        require(packageStamp(context, ref.owner) == stamp) { "应用在读取期间发生变化，请重新扫描" }
        return Prepared(ref, stamp, intents)
    }

    /** Called on the UI thread only after every intent was prepared successfully. */
    fun launch(activity: Activity, prepared: Prepared, isCurrentSession: Boolean) =
        launchInSession(activity, prepared) { isCurrentSession }

    fun launchInSession(activity: Activity, prepared: Prepared, currentSession: () -> Boolean) {
        require(currentSession() && SearchShortcutHost.isVisible(activity)) { "搜索页面已离开；未执行入口" }
        require(OmniUiPreferences.peek().scopes.apps) { "本机应用搜索已关闭，未执行入口" }
        require(packageStamp(activity, prepared.ref.owner) == prepared.stamp) { "应用已更新，请重新扫描" }
        // Recheck export, enablement and required permission; never fall back to another app.
        prepared.intents.forEach { target ->
            requireNotNull(target.component) { "快捷方式目标未确定" }
            validateComponent(activity, prepared.ref.owner, target.component!!)
        }
        require(currentSession() && SearchShortcutHost.isVisible(activity) && OmniUiPreferences.peek().scopes.apps) {
            "页面或应用偏好已改变，未执行入口"
        }
        activity.startActivities(prepared.intents.map(::Intent).toTypedArray())
    }

    @Suppress("DEPRECATION")
    private fun prepareIntents(context: Context, owner: String,
                               definition: StaticShortcutPolicy.Definition,
                               cancellation: CancellationSignal?): Array<Intent> {
        StaticShortcutPolicy.problem(owner, definition)?.let { throw IllegalArgumentException(it) }
        val pm = context.packageManager
        val stack = definition.intents.map { spec ->
            checkpoint(cancellation)
            val target = Intent(spec.action).setPackage(owner)
            target.setDataAndType(spec.data?.let(Uri::parse), spec.mimeType)
            spec.categories.forEach(target::addCategory)
            spec.extras.forEach { (key, value) -> when (value) {
                is StaticShortcutPolicy.Value.Text -> target.putExtra(key, value.value)
                is StaticShortcutPolicy.Value.Bool -> target.putExtra(key, value.value)
                is StaticShortcutPolicy.Value.Integer -> target.putExtra(key, value.value)
                is StaticShortcutPolicy.Value.Decimal -> target.putExtra(key, value.value)
            } }
            val component = if (spec.targetClass != null) {
                ComponentName(owner, StaticShortcutPolicy.className(owner, spec.targetClass))
            } else {
                // Do not guess the first Activity or use a system chooser for an ambiguous target.
                val matches = pm.queryIntentActivities(target, 0).mapNotNull { it.activityInfo }
                    .filter { it.packageName == owner && it.exported && it.enabled && it.applicationInfo.enabled &&
                        (it.permission.isNullOrBlank() || context.checkSelfPermission(it.permission) == PackageManager.PERMISSION_GRANTED) }
                    .distinctBy { it.name }
                require(matches.size == 1) {
                    if (matches.isEmpty()) "未找到所属应用可公开启动的组件" else "隐式 Intent 有多个目标，暂不自动选择"
                }
                ComponentName(owner, matches.single().name)
            }
            validateComponent(context, owner, component)
            target.component = component
            target // flags/selector/ClipData are never accepted from persisted or external input.
        }.toTypedArray()
        // Match Android's static shortcut task semantics, preserving the complete declared stack.
        stack[0].addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_TASK_ON_HOME)
        return stack
    }

    @Suppress("DEPRECATION")
    private fun validateComponent(context: Context, owner: String, component: ComponentName) {
        require(component.packageName == owner && owner != context.packageName) { "目标不属于原发布应用" }
        val pm = context.packageManager
        val info = pm.getActivityInfo(component, 0)
        require(info.packageName == owner && info.exported) { "目标组件未导出；普通权限不能启动" }
        val setting = pm.getComponentEnabledSetting(component)
        val appSetting = pm.getApplicationEnabledSetting(owner)
        require(info.enabled && info.applicationInfo.enabled &&
            setting !in setOf(PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER, PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED) &&
            appSetting !in setOf(PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER, PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED)) {
            "目标应用或组件已停用"
        }
        require(info.permission.isNullOrBlank() ||
            context.checkSelfPermission(info.permission) == PackageManager.PERMISSION_GRANTED) {
            "目标组件要求当前未持有的权限"
        }
    }

    @Suppress("DEPRECATION")
    private fun packageStamp(context: Context, owner: String): String {
        val pm = context.packageManager
        val info = pm.getPackageInfo(owner, if (Build.VERSION.SDK_INT >= 28)
            PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES)
        val signatures = if (Build.VERSION.SDK_INT >= 28) info.signingInfo?.apkContentsSigners else info.signatures
        require(!signatures.isNullOrEmpty()) { "无法核对目标应用签名" }
        val version = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
        return StaticShortcutPolicy.hashFields(owner, version.toString(), info.lastUpdateTime.toString(),
            signatures.map { StaticShortcutPolicy.digest(it.toByteArray()) }.sorted().joinToString(":"))
    }

    /** Android's resource table handles locale, references and split APK resource paths. */
    private class ResourceCursor(val resources: Resources, val parser: XmlResourceParser) : StaticShortcutXml.Cursor {
        override val event: StaticShortcutXml.Event get() = when (parser.eventType) {
            XmlPullParser.START_TAG -> StaticShortcutXml.Event.START
            XmlPullParser.END_TAG -> StaticShortcutXml.Event.END
            XmlPullParser.END_DOCUMENT -> StaticShortcutXml.Event.FINISH
            else -> StaticShortcutXml.Event.OTHER
        }
        override val depth: Int get() = parser.depth
        override val name: String get() = parser.name.orEmpty()
        override fun next(): StaticShortcutXml.Event { parser.next(); return event }
        override fun resource(attribute: String): Int = parser.getAttributeResourceValue(NS, attribute, 0)
        override fun literal(attribute: String): String? {
            val value = parser.getAttributeValue(NS, attribute) ?: return null
            require(resource(attribute) == 0 && !value.startsWith('@') && !value.startsWith('?')) {
                "$attribute 必须为字面值"
            }
            return value
        }
        override fun text(attribute: String): String? {
            if (parser.getAttributeValue(NS, attribute) == null) return null
            val id = resource(attribute)
            return try { if (id != 0) resources.getText(id).toString() else parser.getAttributeValue(NS, attribute) }
                catch (error: Resources.NotFoundException) { throw IllegalArgumentException("$attribute 的文本资源不可用", error) }
        }
        override fun boolean(attribute: String, default: Boolean): Boolean {
            val id = resource(attribute)
            return try { if (id != 0) resources.getBoolean(id) else parser.getAttributeBooleanValue(NS, attribute, default) }
                catch (error: Resources.NotFoundException) { throw IllegalArgumentException("$attribute 的布尔资源不可用", error) }
        }
        @Suppress("DEPRECATION")
        override fun extra(): Pair<String, StaticShortcutPolicy.Value> {
            val values = Bundle()
            try { resources.parseBundleExtra("extra", Xml.asAttributeSet(parser), values) }
            catch (error: Exception) { throw IllegalArgumentException("Intent extra 资源类型无效", error) }
            require(values.size() == 1) { "Intent extra 缺少有效名称或值" }
            val key = values.keySet().single()
            val value = when (val raw = values.get(key)) {
                is String -> StaticShortcutPolicy.Value.Text(raw)
                is CharSequence -> StaticShortcutPolicy.Value.Text(raw.toString())
                is Boolean -> StaticShortcutPolicy.Value.Bool(raw)
                is Int -> StaticShortcutPolicy.Value.Integer(raw)
                is Float -> StaticShortcutPolicy.Value.Decimal(raw)
                else -> throw IllegalArgumentException("不支持的 Intent extra 类型")
            }
            return key to value
        }
    }
}
