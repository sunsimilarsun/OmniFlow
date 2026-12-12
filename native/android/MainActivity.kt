package dev.omniflow.omniflow

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Context
import android.view.accessibility.AccessibilityManager
import android.provider.Settings
import android.content.pm.PackageManager.NameNotFoundException
import android.os.Bundle
import io.flutter.embedding.android.FlutterActivityLaunchConfigs
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.RejectedExecutionException

class MainActivity : FlutterActivity() {
    companion object {
        const val EXTRA_DESTINATION = "dev.omniflow.workspace.destination"
        const val EXTRA_AI_INPUT = "dev.omniflow.workspace.ai_input"
        const val EXTRA_AI_REQUEST_ID = "dev.omniflow.workspace.ai_request_id"
    }
    // Flutter must use a translucent render surface for a transparent home.
    override fun getBackgroundMode(): FlutterActivityLaunchConfigs.BackgroundMode =
        FlutterActivityLaunchConfigs.BackgroundMode.transparent

    override fun onCreate(savedInstanceState: Bundle?) {
        // Store the launch before configureFlutterEngine can expose the channel.
        captureActionContext(intent)
        captureWorkspaceLaunch(intent)
        // An Activity created with an opaque launch theme can remain opaque
        // even when Flutter's NormalTheme later becomes transparent.
        // Explicitly keep the decor transparent before attaching Flutter.
        window.setBackgroundDrawableResource(android.R.color.transparent)
        super.onCreate(savedInstanceState)
        // Do NOT force FLAG_BLUR_BEHIND: some ROMs render a black backdrop.
        // Flutter's bounded glass surfaces remain translucent without it.
    }

    // Reused Flutter host only handles settings; native BrowserActivity
    // owns all browser tabs and WebView state.
    override fun onNewIntent(newIntent: Intent) {
        super.onNewIntent(newIntent)
        setIntent(newIntent)
        captureActionContext(newIntent)
        captureWorkspaceLaunch(newIntent)
        // A single wake notification; the bounded mailbox is authoritative.
        // No route names or user text are sent in the callback.
        wakeWorkspace()
    }

    // A Flutter engine may detach and reattach in the same Activity. Do not
    // retain a closed MethodChannel worker across engine configurations.
    private var localSearchBridge: SystemSearchBridge? = null
    private fun localSearch(): SystemSearchBridge =
        localSearchBridge ?: SystemSearchBridge(this).also { localSearchBridge = it }
    private var featureHost: WorkspaceFeatureHost? = null
    private var actionContextSeed: Map<String, Any?>? = null
    @Synchronized
    private fun captureActionContext(source: Intent?) {
        actionContextSeed = null
        if (source?.action != Intent.ACTION_PROCESS_TEXT) return
        val selected = source.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()
            ?: return
        if (selected.isEmpty() || selected.length > 60_000 ||
            selected.any { it == '\u0000' }) return
        actionContextSeed = mapOf(
            "schemaVersion" to 1,
            "selectedText" to selected,
            "sourceScope" to "external_process_text",
            "readOnly" to source.getBooleanExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, true),
        )
    }

    private fun workspaceDestinationFor(source: Intent?): String? =
        if (source?.action == Intent.ACTION_PROCESS_TEXT) "action_hub"
        else source?.getStringExtra(EXTRA_DESTINATION)

    private fun aiInputFor(source: Intent?): String? =
        if (workspaceDestinationFor(source) == WorkspaceDestination.AI_HANDOFF.wireValue)
            source?.getStringExtra(EXTRA_AI_INPUT) else null

    private var workspaceGeneration = 0
    private var ioWorker: ThreadPoolExecutor? = null

    /** Created only for explicit I/O; one bounded queue, no idle thread at launch. */
    private fun <T> background(work: () -> T, complete: (Result<T>) -> Unit) {
        val worker = ioWorker ?: ThreadPoolExecutor(1, 1, 15L, TimeUnit.SECONDS,
            ArrayBlockingQueue<Runnable>(16), { task ->
                Thread(task, "omniflow-core-io").apply { isDaemon = true }
            }).apply { allowCoreThreadTimeOut(true) }.also { ioWorker = it }
        try {
            worker.execute {
                val outcome = try { Result.success(work()) }
                    catch (error: Exception) { Result.failure(error) }
                    catch (error: LinkageError) { Result.failure(error) }
                runOnUiThread { if (!isDestroyed && !isFinishing) complete(outcome) }
            }
        } catch (error: RejectedExecutionException) { complete(Result.failure(error)) }
    }

    /** Home is an optional mirror. Validation/persistence never block Flutter's UI. */
    private fun updateHome(result: MethodChannel.Result,
        invalidCode: String = "INVALID_HOME_SNAPSHOT", work: (HomeProjectionPort, Context) -> Unit) {
        val app = applicationContext
        background({ OptionalFeaturePorts.homeOrNull(app)?.let { work(it, app) }; Unit }) { outcome ->
            outcome.fold({ result.success(null) }, { error ->
                val code = when (error) {
                    is ModulePortFailure -> error.code
                    is IllegalArgumentException -> invalidCode
                    else -> "HOME_UPDATE_FAILED"
                }
                result.error(code, "Home 摘要未更新；原业务数据不受影响", null)
            })
        }
    }

    private fun wakeWorkspace() {
        flutterEngine?.let { engine ->
            MethodChannel(engine.dartExecutor.binaryMessenger, channelName)
                .invokeMethod("workspaceLaunchUpdated", null)
        }
    }

    private fun captureWorkspaceLaunch(source: Intent?) {
        val generation = ++workspaceGeneration
        val destination = workspaceDestinationFor(source)
        val input = aiInputFor(source)
        val todoItemId = todoItemIdFor(source)
        val requestId = if (destination == "ai_handoff")
            source?.getStringExtra(EXTRA_AI_REQUEST_ID) else null
        if (requestId == null) {
            workspaceLaunches.offer(destination, aiInput = input, todoItemId = todoItemId)
            return
        }
        // ZIP verification is disk I/O. Ordinary settings and the first frame
        // never wait for optional code or a restored AI send permit.
        // The previous request is already superseded, even while this permit
        // check is waiting in the worker queue.
        workspaceLaunches.clearPending()
        val app = applicationContext
        background({ OptionalFeaturePorts.ai(app).consumeFreshPermit(app, requestId, input) }) { result ->
            if (generation != workspaceGeneration) return@background
            workspaceLaunches.offer(destination, aiInput = input, todoItemId = todoItemId,
                aiRequestId = requestId, aiAutoSendAllowed = result.getOrDefault(false))
            wakeWorkspace()
        }
    }

    private fun todoItemIdFor(source: Intent?): String? =
        if (workspaceDestinationFor(source) == WorkspaceDestination.TODOS.wireValue)
            source?.getStringExtra(WorkspaceIntentContracts.TODO_ITEM) else null

    @Synchronized
    fun takeActionContext(): Map<String, Any?>? {
        val value = actionContextSeed
        actionContextSeed = null
        return value
    }

    // Existing B09 seed contract remains explicit. No Router/clipboard read.
    fun takeActionCommand(): String? = null

    override fun onRequestPermissionsResult(requestCode: Int,
        permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        localSearchBridge?.onPermissionsResult(requestCode, permissions, grantResults)
        featureHost?.onPermissionResult(requestCode)
    }

    private val workspaceLaunches = WorkspaceLaunchMailbox()
    private val channelName = "dev.omniflow/router"
    private val prohibited = setOf("javascript", "file", "data", "content", "intent", "shell")

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        featureHost?.close()
        featureHost = WorkspaceFeatureHost(this, flutterEngine.dartExecutor.binaryMessenger)
        MethodChannel(flutterEngine.dartExecutor.binaryMessenger, channelName)
            .setMethodCallHandler { call, result ->
                if (SystemSearchBridge.supports(call.method) && localSearch().handle(call, result)) return@setMethodCallHandler
                when (call.method) {
                    "getWorkspaceLaunch" -> result.success(workspaceLaunches.peek()?.toWire())
                    "ackWorkspaceLaunch" -> {
                        val requestId = (call.arguments as? Map<*, *>)?.get("requestId") as? String
                        if (requestId == null || requestId.length !in 1..96) {
                            result.error("INVALID_INPUT", "工作区请求编号无效", null)
                        } else {
                            val acknowledged = workspaceLaunches.acknowledge(requestId)
                            result.success(acknowledged)
                        }
                    }
                    "updateHomeRss" -> updateHome(result) { port, app ->
                        port.updateRss(app, call.argument<List<String>>("titles") ?: emptyList(),
                            call.argument<Long>("updated") ?: 0L)
                    }
                    "updateHomeInfoCards" -> updateHome(result) { port, app ->
                        val cards = (call.argument<List<Any?>>("cards") ?: emptyList()).map {
                            it as? Map<*, *> ?: throw IllegalArgumentException("Invalid Home card")
                        }
                        port.updateInfoCards(app, cards)
                    }
                    "updateHomeFocusCards" -> updateHome(result, "INVALID_HOME_FOCUS") { port, app ->
                        port.updateFocusCards(app, call.arguments as? Map<*, *>
                            ?: throw IllegalArgumentException("Missing Home focus data"))
                    }
                    "getSearchUiPreferences", "setSearchUiPreferences" -> {
                        val write = call.method == "setSearchUiPreferences"
                        val requested = try {
                            if (write) SearchUiPreferences.parse(call.arguments as? Map<*, *>
                                ?: throw IllegalArgumentException("缺少配置")) else null
                        } catch (_: Exception) {
                            result.error("INVALID_INPUT", "搜索外观配置无效", null)
                            return@setMethodCallHandler
                        }
                        val context = applicationContext
                        background({
                            if (requested != null) {
                                val rules = NativeRouteStore.loadCached(context)
                                val previous = OmniUiPreferences.read(context)
                                require(requested.defaultRuleId == previous.defaultRuleId ||
                                    requested.defaultRuleId == null || rules.any { it.id == requested.defaultRuleId })
                                OmniUiPreferences.write(context, requested)
                            }
                            OmniUiPreferences.read(context).toWire()
                        }) { outcome ->
                            outcome.onSuccess { result.success(it) }.onFailure {
                                result.error("PREFERENCES_FAILED", "读取或保存配置失败；未重置原配置", null)
                            }
                        }
                    }
                    "getSourceIconSources", "listSourceIconPack", "getSourceIconPreview" -> {
                        val app = applicationContext
                        background({
                            when (call.method) {
                                "getSourceIconSources" -> NativeSearchIconResolver.listSources(app)
                                "listSourceIconPack" -> NativeSearchIconResolver.listPackIcons(app,
                                    call.argument<String>("packageName") ?: "",
                                    call.argument<String>("query") ?: "",
                                    call.argument<Int>("offset") ?: 0,
                                    call.argument<Int>("limit") ?: 48)
                                else -> NativeSearchIconResolver.loadPng(app,
                                    call.argument<String>("value") ?: "",
                                    call.argument<String>("targetPackage"),
                                    call.argument<String>("targetActivity"),
                                    call.argument<Int>("sizePx") ?: 64,
                                    (call.argument<Number>("tint") ?: 0xff275c66L).toInt())
                            }
                        }) { outcome ->
                            outcome.onSuccess { result.success(it) }.onFailure {
                                result.error("ICON_UNAVAILABLE", "应用或图标包不可用，请刷新重试", null)
                            }
                        }
                    }
                    "invokeMediaCapability" -> {
                        MediaCapabilityRouter.invoke(applicationContext, call.arguments) { receipt ->
                            runOnUiThread { result.success(receipt.toWire()) }
                        }
                    }
                    "openMediaLibrary" -> {
                        if (!ModulePreferences.isEnabled(this, "media")) {
                            result.error("MODULE_NOT_INSTALLED", "媒体模块不可用", null)
                        } else try {
                            startActivity(FeatureEntryPoints.mediaLibrary(this))
                            result.success(null)
                        } catch (_: ActivityNotFoundException) {
                            result.error("MODULE_INCOMPATIBLE", "媒体库入口不可用", null)
                        }
                    }
                    "getMediaSessionSnapshot", "mediaSessionCommand", "openMediaSession" -> {
                        val feature = featureHost
                        if (feature == null) {
                            result.error("FEATURE_HOST_DETACHED", "模块工作区尚未初始化", null)
                        } else feature.dispatchRouterMedia(call, result)
                    }
                    "openNativeRouter" -> try {
                        startActivity(Intent(this, RouterEntryActivity::class.java))
                        result.success(null)
                    } catch (_: Exception) {
                        result.error("ROUTER_LAUNCH_FAILED", "无法启动原生搜索窗口", null)
                    }
                    "getZipProbeState" -> try {
                        result.success(ZipProbeOperation.state(applicationContext))
                    } catch (_: Exception) {
                        result.error("ZIP_STATE_UNAVAILABLE", "读取 ZIP 状态失败", null)
                    }
                    "openHostedModule" -> {
                        val args = call.arguments as? Map<*, *>
                        val id = args?.get("moduleId") as? String
                        val route = args?.get("route") as? String
                        when {
                            args?.containsKey("workspaceRequestId") == true -> {
                                val requestId = args["workspaceRequestId"] as? String
                                if (requestId == null || requestId.length !in 1..96) {
                                    result.error("INVALID_ARGUMENTS", "工作区请求编号无效", null)
                                } else try {
                                    val forwarded = workspaceLaunches.forwardHostedModule(
                                        requestId, id, route,
                                        available = { moduleId ->
                                            ModuleBuildProfile.isCoreOnlyHost(this) &&
                                                ModulePreferences.isEnabled(this, moduleId)
                                        },
                                        start = { launch ->
                                            val target = launch.hostedRoute()!!
                                            startActivity(ModuleHostActivity.intentFor(this,
                                                target.moduleId, target.route).putExtra(
                                                ModuleHostActivity.EXTRA_WORKSPACE_LAUNCH,
                                                org.json.JSONObject(launch.toWire()).toString()))
                                        })
                                    when (forwarded) {
                                        WorkspaceForwardResult.STARTED,
                                        WorkspaceForwardResult.ALREADY_FORWARDED -> result.success(null)
                                        WorkspaceForwardResult.STALE_REQUEST -> result.error(
                                            "WORKSPACE_REQUEST_STALE", "工作区请求已被替换，请重新读取", null)
                                        WorkspaceForwardResult.ROUTE_MISMATCH -> result.error(
                                            "WORKSPACE_ROUTE_MISMATCH", "模块页面与原生工作区请求不匹配", null)
                                        WorkspaceForwardResult.UNAVAILABLE -> result.error(
                                            "MODULE_NOT_INSTALLED", "模块未安装、已停用或宿主未就绪", null)
                                    }
                                } catch (_: SecurityException) {
                                    result.error("HOST_DENIED", "系统拒绝打开模块宿主", null)
                                } catch (_: Exception) {
                                    result.error("HOST_UNAVAILABLE", "模块宿主暂不可用", null)
                                }
                            }
                            !ModuleHostContractV1.acceptsScreen(id, route) ->
                                result.error("INVALID_ARGUMENTS", "模块页面不在固定宿主许可范围", null)
                            !ModuleBuildProfile.isCoreOnlyHost(this) ->
                                result.error("HOST_UNAVAILABLE", "当前 Core 未启用动态模块宿主", null)
                            !ModulePreferences.isEnabled(this, id!!) ->
                                result.error("MODULE_NOT_INSTALLED", "模块未安装或已停用", null)
                            else -> try {
                                startActivity(ModuleHostActivity.intentFor(this, id, route!!))
                                result.success(null)
                            } catch (_: SecurityException) {
                                result.error("HOST_DENIED", "系统拒绝打开模块宿主", null)
                            } catch (_: Exception) {
                                result.error("HOST_UNAVAILABLE", "模块宿主暂不可用", null)
                            }
                        }
                    }
                    "openZipProbeInstaller" -> try {
                        if (!ModuleBuildProfile.isCoreOnlyHost(this)) {
                            result.error("NOT_CORE_ONLY", "ZIP 实验只支持 Core-only", null)
                        } else {
                            startActivity(Intent(this, ZipProbeInstallActivity::class.java).apply {
                                putExtra("moduleId", (call.arguments as? Map<*, *>)?.get("moduleId") as? String ?: "z1_probe")
                            })
                            result.success(null) // Opens local chooser; not install success.
                        }
                    } catch (_: Exception) {
                        result.error("ZIP_PROBE_UNAVAILABLE", "无法打开 ZIP 测试安装器", null)
                    }
                    "getModuleStates" -> try {
                        result.success(ModulePreferences.list(this))
                    } catch (_: Exception) {
                        result.error("MODULE_STATE_UNAVAILABLE", "读取模块状态失败", null)
                    }
                    "getModuleCapabilities" -> try {
                        result.success(ModulePreferences.capabilities(this))
                    } catch (_: Exception) {
                        result.error("MODULE_STATE_UNAVAILABLE", "读取能力状态失败", null)
                    }
                    "resolveModuleCapability" -> {
                        val arguments = call.arguments as? Map<*, *>
                        val capability = arguments?.get("capabilityId") as? String
                        val version = arguments?.get("interfaceVersion") as? Int
                        if (capability == null || capability.length !in 1..96 || version == null) {
                            result.error("INVALID_ARGUMENTS", "能力 ID 或接口版本无效", null)
                        } else try {
                            result.success(ModulePreferences.resolveCapability(
                                this, capability, version).toWire())
                        } catch (_: Exception) {
                            result.error("MODULE_STATE_UNAVAILABLE", "能力状态无法确认", null)
                        }
                    }
                    "setModuleEnabled" -> {
                        val args = call.arguments as? Map<*, *>
                        val id = args?.get("id") as? String
                        val enabled = args?.get("enabled") as? Boolean
                        val app = applicationContext
                        background({ ModulePreferences.setEnabled(app, id, enabled) }) { outcome ->
                            outcome.fold({ result.success(it) }, { error ->
                                if (error is HomeModuleMutationGuard.Blocked)
                                    result.error(error.code, error.explanation, null)
                                else if (error is IllegalArgumentException)
                                    result.error("INVALID_MODULE", error.message ?: "模块状态无效", null)
                                else result.error("MODULE_STATE_UNCERTAIN", "模块设置未确认保存，请重新读取状态", null)
                            })
                        }
                    }
                    "getRouterAutoKeyboard" -> result.success(
                        getSharedPreferences("omniflow_router_ui", MODE_PRIVATE)
                            .getBoolean("auto_show_keyboard", true)
                    )
                    "setRouterAutoKeyboard" -> {
                        val enabled = call.argument<Boolean>("enabled")
                        if (enabled == null) {
                            result.error("INVALID_ARGUMENT", "缺少键盘启动设置", null)
                        } else {
                            getSharedPreferences("omniflow_router_ui", MODE_PRIVATE)
                                .edit().putBoolean("auto_show_keyboard", enabled).apply()
                            result.success(null)
                        }
                    }
                    "getAccessibilityServiceStatus" -> try {
                        val target = ComponentName(this, OmniFlowAccessibilityService::class.java)
                        val registered = try {
                            if (Build.VERSION.SDK_INT >= 33) {
                                packageManager.getServiceInfo(target,
                                    PackageManager.ComponentInfoFlags.of(0L))
                            } else {
                                @Suppress("DEPRECATION")
                                packageManager.getServiceInfo(target, 0)
                            }
                            true
                        } catch (e: NameNotFoundException) { false }
                        val manager = getSystemService(Context.ACCESSIBILITY_SERVICE)
                            as AccessibilityManager
                        val enabled = registered &&
                            manager.getEnabledAccessibilityServiceList(
                                AccessibilityServiceInfo.FEEDBACK_ALL_MASK).any { info ->
                                    val si = info.resolveInfo?.serviceInfo
                                    si != null && si.packageName == packageName &&
                                        si.name == target.className
                                }
                        result.success(mapOf("registered" to registered, "enabled" to enabled))
                    } catch (e: Exception) {
                        result.error("ACCESSIBILITY_STATUS_FAILED",
                            e.message ?: "无法检查无障碍服务状态", null)
                    }
                    "openHomePreview" -> try {
                        // Explicit preview only; never request HOME role here.
                        if (!FeatureEntryPoints.isAvailable(this, FeatureEntryPoints.HOME)) {
                            result.error("MODULE_NOT_INSTALLED", "桌面模块尚未安装", null)
                            return@setMethodCallHandler
                        }
                        startActivity(FeatureEntryPoints.homePreview(this))
                        result.success(null)
                    } catch (error: Exception) {
                        result.error("HOME_PREVIEW_FAILED",
                            error.message ?: "无法预览桌面", null)
                    }
                    "openRssReader" -> if (!ModulePreferences.isEnabled(this, ModuleCatalog.BROWSER)) {
                        result.error("MODULE_DISABLED", "内置浏览器已关闭，RSS 仍可显示摘要与链接", null)
                    } else try {
                        val raw = call.argument<String>("url") ?: ""
                        val normalized = BrowserUrlPolicy.normalize(raw)
                        if (normalized == null || !normalized.startsWith("https://")) {
                            result.error("INVALID_URL", "阅读模式仅支持 HTTPS 文章", null)
                        } else {
                            if (!FeatureEntryPoints.isAvailable(this, FeatureEntryPoints.BROWSER)) {
                                result.error("MODULE_NOT_INSTALLED", "浏览器模块尚未安装", null)
                                return@setMethodCallHandler
                            }
                            startActivity(FeatureEntryPoints.browser(this, normalized, reader = true))
                            result.success(null)
                        }
                    } catch (_: Exception) {
                        result.error("READER_FAILED", "无法打开阅读模式", null)
                    }
                    "openNativeBrowser" -> if (!ModulePreferences.isEnabled(this, ModuleCatalog.BROWSER)) {
                        result.error("MODULE_DISABLED", "浏览器模块已关闭，请在模块中心启用", null)
                    } else try {
                        // Explicit tap in Settings. This does not create WebView
                        // in Flutter or Router; BrowserActivity owns the workspace.
                        if (!FeatureEntryPoints.isAvailable(this, FeatureEntryPoints.BROWSER)) {
                            result.error("MODULE_NOT_INSTALLED", "浏览器模块尚未安装", null)
                            return@setMethodCallHandler
                        }
                        startActivity(FeatureEntryPoints.browser(this))
                        result.success(null)
                    } catch (error: Exception) {
                        result.error("BROWSER_LAUNCH_FAILED",
                            error.message ?: "无法打开内置浏览器", null)
                    }
                    "openAccessibilitySettings" -> try {
                        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        result.success(null)
                    } catch (e: Exception) {
                        result.error("SETTINGS_FAILED",
                            e.message ?: "无法打开无障碍设置", null)
                    }
                    "getLaunchableApps" -> background({ listLaunchableApps() }) { outcome ->
                        outcome.onSuccess { result.success(it) }.onFailure {
                            result.error("APP_LIST_FAILED", "无法读取应用列表", null)
                        }
                    }
                    "openUrl", "openActivity" -> {
                        val targetPackage = call.argument<String>("packageName")
                        val targetClass = call.argument<String>("targetClass")
                        val url = call.argument<String>("url")
                        if (call.method == "openActivity" &&
                            (targetPackage.isNullOrBlank() || targetClass.isNullOrBlank())) {
                            result.error("INVALID_TARGET", "打开 Activity 需要包名和类名", null)
                            return@setMethodCallHandler
                        }
                        val uri = if (call.method == "openUrl") try {
                            Uri.parse(url ?: "")
                        } catch (e: Exception) { null } else null
                        if (call.method == "openUrl" &&
                            (url.isNullOrBlank() || uri == null || uri.scheme.isNullOrBlank() ||
                             uri.scheme!!.lowercase() in prohibited ||
                             ((uri.scheme == "http" || uri.scheme == "https") && uri.host.isNullOrBlank()) ||
                             !uri.userInfo.isNullOrBlank())) {
                            result.error("INVALID_URL", "不支持此 URL / Scheme", null)
                            return@setMethodCallHandler
                        }
                        if (!targetClass.isNullOrBlank() && targetPackage.isNullOrBlank()) {
                            result.error("INVALID_TARGET", "显式 Activity 需要目标应用包名", null)
                            return@setMethodCallHandler
                        }
                        try {
                            val intent = if (call.method == "openActivity") Intent(Intent.ACTION_MAIN)
                                else Intent(Intent.ACTION_VIEW, uri)
                            if (!targetClass.isNullOrBlank() && !targetPackage.isNullOrBlank()) {
                                intent.setClassName(targetPackage, targetClass)
                            } else if (!targetPackage.isNullOrBlank()) {
                                intent.setPackage(targetPackage)
                            }
                            // 刻意不增加自动回退：只执行用户指定的目标。
                            startActivity(intent)
                            result.success(mapOf("status" to "launched"))
                        } catch (e: ActivityNotFoundException) {
                            result.error("NO_HANDLER", "指定 Activity 未找到或 App 无法处理该 URL", null)
                        } catch (e: SecurityException) {
                            result.error("SECURITY", "Android 拒绝启动：Activity 可能未导出或无权限", null)
                        } catch (e: Exception) {
                            result.error("LAUNCH_FAILED", e.message ?: "启动失败", null)
                        }
                    }
                    else -> result.notImplemented()
                }
            }
    }


    override fun onDestroy() {
        workspaceGeneration++
        ioWorker?.shutdownNow()
        ioWorker = null
        super.onDestroy()
    }

    override fun cleanUpFlutterEngine(flutterEngine: FlutterEngine) {
        localSearchBridge?.close()
        localSearchBridge = null
        featureHost?.close()
        featureHost = null
        super.cleanUpFlutterEngine(flutterEngine)
    }

    fun listLaunchableApps(): List<Map<String, String>> {
        val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val matches = if (Build.VERSION.SDK_INT >= 33) {
            packageManager.queryIntentActivities(query, PackageManager.ResolveInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            packageManager.queryIntentActivities(query, 0)
        }
        val unique = linkedMapOf<String, String>()
        for (entry in matches) {
            val name = entry.activityInfo?.packageName ?: continue
            if (name == this.packageName) continue
            val label = entry.loadLabel(packageManager)?.toString()
                ?.takeIf { it.isNotBlank() } ?: name
            unique.putIfAbsent(name, label)
        }
        return unique.entries.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.value })
            .map { mapOf("label" to it.value, "packageName" to it.key) }
    }
}
