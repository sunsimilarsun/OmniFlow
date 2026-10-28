package dev.omniflow.omniflow

import dev.omniflow.omniflow.content.ContentBridge
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Context
import android.view.accessibility.AccessibilityManager
import android.provider.Settings
import android.content.pm.PackageManager.NameNotFoundException
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import io.flutter.embedding.android.FlutterActivityLaunchConfigs
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.ListenableFuture

class MainActivity : FlutterActivity() {
    companion object {
        const val EXTRA_DESTINATION = "dev.omniflow.workspace.destination"
        const val EXTRA_CONTENT_ITEM_ID = "dev.omniflow.workspace.content_item_id"
        const val EXTRA_AI_INPUT = "dev.omniflow.workspace.ai_input"
        const val EXTRA_AI_REQUEST_ID = "dev.omniflow.workspace.ai_request_id"
    }
    // Flutter must use a translucent render surface for a transparent home.
    override fun getBackgroundMode(): FlutterActivityLaunchConfigs.BackgroundMode =
        FlutterActivityLaunchConfigs.BackgroundMode.transparent

    override fun onCreate(savedInstanceState: Bundle?) {
        // Store the launch before configureFlutterEngine can expose the channel.
        captureActionContext(intent)
        captureTodoTarget(intent)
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
        captureTodoTarget(newIntent)
        captureWorkspaceLaunch(newIntent)
        flutterEngine?.let { engine ->
            MethodChannel(engine.dartExecutor.binaryMessenger, channelName)
                .invokeMethod(
                    when (workspaceDestinationFor(newIntent)) {
                        "info_hub" -> "openInfoHubFromNative"
                        "action_hub" -> "openActionHubFromNative"
                        "ai_handoff" -> "openAiHandoffFromNative"
                         "content_detail" -> "openContentDetailFromNative"
                        "todos" -> "openTodosFromNative"
                        "search_config" -> "openSearchConfigFromNative"
                        "mail" -> "openMailFromNative"
                        else -> "openSettingsFromNative"
                    },
                    null
                )
        }
    }

    // A Flutter engine may detach and reattach in the same Activity. Do not
    // retain a closed MethodChannel worker across engine configurations.
    private var localSearchBridge: SystemSearchBridge? = null
    private fun localSearch(): SystemSearchBridge =
        localSearchBridge ?: SystemSearchBridge(this).also { localSearchBridge = it }
    private var contentBridge: ContentBridge? = null
    private var todoBridge: TodoBridge? = null
    private var todoLaunchTarget: String? = null
    private var actionBridge: ActionBridge? = null
    private var routerAiDraftBridge: RouterAiDraftBridge? = null
    private var actionContextSeed: Map<String, Any?>? = null
    private var mediaWorkspaceClient: PlaybackSessionClient? = null
    private var mediaWorkspaceSessionId: String? = null
    private var mediaWorkspaceConnecting = false
    private var mediaWorkspaceGeneration = 0L
    private val mediaWorkspaceWaiters =
        mutableListOf<(Result<PlaybackSessionClient>) -> Unit>()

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

    private fun contentItemIdFor(source: Intent?): String? =
        if (workspaceDestinationFor(source) == WorkspaceDestination.CONTENT_DETAIL.wireValue)
            source?.getStringExtra(EXTRA_CONTENT_ITEM_ID) else null

    private fun aiInputFor(source: Intent?): String? =
        if (workspaceDestinationFor(source) == WorkspaceDestination.AI_HANDOFF.wireValue)
            source?.getStringExtra(EXTRA_AI_INPUT) else null

    private fun captureWorkspaceLaunch(source: Intent?) {
        val destination = workspaceDestinationFor(source)
        val input = aiInputFor(source)
        val requestId = if (destination == "ai_handoff")
            source?.getStringExtra(EXTRA_AI_REQUEST_ID) else null
        // An Intent cannot confer send permission. Only the process-local,
        // single-use permit created by the Router tap can do that.
        val fresh = requestId != null && runCatching {
            RouterAiDraftStore(applicationContext).takeFreshAutomaticPermit(requestId, input)
        }.getOrDefault(false)
        workspaceLaunches.offer(destination, contentItemIdFor(source), input,
            todoItemIdFor(source), requestId, fresh)
    }

    private fun todoItemIdFor(source: Intent?): String? =
        if (workspaceDestinationFor(source) == WorkspaceDestination.TODOS.wireValue)
            source?.getStringExtra(TodoReminders.EXTRA_ITEM) else null

    @Synchronized
    internal fun takeActionContext(): Map<String, Any?>? {
        val value = actionContextSeed
        actionContextSeed = null
        return value
    }

    @Synchronized
    private fun captureTodoTarget(source: Intent?) {
        todoLaunchTarget = if (source?.getStringExtra(EXTRA_DESTINATION) == "todos")
            runCatching { TodoStore.validId(source.getStringExtra(TodoReminders.EXTRA_ITEM)) }.getOrNull()
        else null
    }

    @Synchronized
    internal fun takeTodoLaunchTarget(): String? = todoLaunchTarget.also { todoLaunchTarget = null }

    // Existing B09 seed contract remains explicit. No Router/clipboard read.
    internal fun takeActionCommand(): String? = null

    override fun onRequestPermissionsResult(requestCode: Int,
        permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        localSearchBridge?.onPermissionsResult(requestCode, permissions, grantResults)
        todoBridge?.onNotificationPermissionResult(requestCode)
    }

    private val workspaceLaunches = WorkspaceLaunchMailbox()
    private val channelName = "dev.omniflow/router"
    private val prohibited = setOf("javascript", "file", "data", "content", "intent", "shell")

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        // Explicit Flutter workspace only: ContentDatabase is not opened here.
        contentBridge?.close()
        contentBridge = ContentBridge(applicationContext, flutterEngine.dartExecutor.binaryMessenger)
        todoBridge?.close()
        todoBridge = TodoBridge(this, flutterEngine.dartExecutor.binaryMessenger)
        actionBridge?.close()
        actionBridge = ActionBridge(this, flutterEngine.dartExecutor.binaryMessenger)
        routerAiDraftBridge?.close()
        routerAiDraftBridge = RouterAiDraftBridge(applicationContext, flutterEngine.dartExecutor.binaryMessenger)
        MethodChannel(flutterEngine.dartExecutor.binaryMessenger, channelName)
            .setMethodCallHandler { call, result ->
                if (localSearch().handle(call, result)) return@setMethodCallHandler
                when (call.method) {
                    "getWorkspaceDestination" ->
                        result.success(workspaceDestinationFor(intent))
                    "getWorkspaceLaunch" -> result.success(workspaceLaunches.peek()?.toWire())
                    "ackWorkspaceLaunch" -> {
                        val requestId = (call.arguments as? Map<*, *>)?.get("requestId") as? String
                        if (requestId == null || requestId.length !in 1..96) {
                            result.error("INVALID_INPUT", "工作区请求编号无效", null)
                        } else {
                            val acknowledged = workspaceLaunches.acknowledge(requestId)
                            // The new envelope owns the exact target. Drop the legacy
                            // take-once copy only when ACK consumed this request.
                            if (acknowledged) todoLaunchTarget = null
                            result.success(acknowledged)
                        }
                    }
                    "updateHomeRss" -> {
                        HomeSnapshotStore.updateRss(this,
                            call.argument<List<String>>("titles") ?: emptyList(),
                            call.argument<Long>("updated") ?: 0L)
                        result.success(null)
                    }
                    "updateHomeInfoCards" -> try {
                        val raw = call.argument<List<Any?>>("cards") ?: emptyList()
                        val cards = raw.map { item ->
                            item as? Map<*, *> ?: throw IllegalArgumentException(
                                "Home info card must be a map")
                        }
                        HomeSnapshotStore.updateInfoCards(this, cards)
                        result.success(null)
                    } catch (_: IllegalArgumentException) {
                        result.error("INVALID_HOME_SNAPSHOT",
                            "Home 信息卡片快照格式无效", null)
                    }
                    "updateHomeFocusCards" -> try {
                        val raw = call.arguments as? Map<*, *>
                            ?: throw IllegalArgumentException("missing focus data")
                        HomeSnapshotStore.updateFocusCards(this, raw)
                        result.success(null)
                    } catch (_: IllegalArgumentException) {
                        result.error("INVALID_HOME_FOCUS",
                            "待办、提醒和备忘快照格式无效；旧快照未被清除", null)
                    }
                    // Compatibility for an old workspace: never recreate mail data.
                    "updateHomeMail" -> result.error(
                        "FEATURE_REMOVED", "独立邮箱功能已移除", null)
                    "retireLegacyMailSnapshot" -> {
                        val appContext = applicationContext
                        Thread({
                            val ok = try {
                                HomeSnapshotStore.retireLegacyMail(appContext)
                            } catch (_: Exception) { false }
                            Handler(Looper.getMainLooper()).post { result.success(ok) }
                        }, "omniflow-mail-retirement").start()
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
                        Thread({
                            val outcome = runCatching {
                                if (requested != null) {
                                    // Do not persist an invalid default target.
                                    val rules = NativeRouteStore.loadCached(context)
                                    val previous = OmniUiPreferences.read(context)
                                    require(requested.defaultRuleId == previous.defaultRuleId ||
                                        requested.defaultRuleId == null || rules.any { it.id == requested.defaultRuleId })
                                    OmniUiPreferences.write(context, requested)
                                }
                                OmniUiPreferences.read(context).toWire()
                            }
                            Handler(Looper.getMainLooper()).post {
                                outcome.onSuccess { result.success(it) }.onFailure {
                                    result.error("PREFERENCES_FAILED", "读取或保存配置失败；未重置原配置", null)
                                }
                            }
                        }, "omniflow-search-preferences").start()
                    }
                    "getMediaSessionSnapshot" -> {
                        val snapshot = MediaPlaybackRuntime.currentWire()
                        if (snapshot == null) {
                            releaseMediaWorkspaceClient()
                            result.success(null)
                        } else {
                            // Snapshot reads never bind or create a Controller. Connect
                            // lazily only for an explicit playback/seek/queue action.
                            result.success(snapshot)
                        }
                    }
                    "mediaSessionCommand" -> {
                        val snapshot = MediaPlaybackRuntime.currentWire()
                        if (snapshot == null) {
                            releaseMediaWorkspaceClient()
                            result.error("NO_MEDIA_SESSION", "当前没有可控制的播放会话", null)
                            return@setMethodCallHandler
                        }
                        val action = call.argument<String>("action").orEmpty()
                        withMediaWorkspaceClient(result) { client ->
                            when (action) {
                                "play_pause" -> { client.toggle(); null }
                                "pause" -> { client.pause(); null }
                                "seek_by" -> {
                                    val delta = call.argument<Number>("deltaMs")?.toLong()
                                        ?: throw IllegalArgumentException("缺少 seek 偏移")
                                    client.seek(delta.coerceIn(-10 * 60_000L, 10 * 60_000L))
                                    null
                                }
                                "seek_to" -> {
                                    val position = call.argument<Number>("positionMs")?.toLong()
                                        ?: throw IllegalArgumentException("缺少 seek 位置")
                                    client.seekTo(position.coerceAtLeast(0L))
                                    null
                                }
                                "seek_to_checked" -> {
                                    val expectedSession = call.argument<String>("sessionId").orEmpty()
                                    val expectedRef = call.argument<String>("mediaRef").orEmpty()
                                    val expectedGeneration = call.argument<Number>("generation")?.toLong()
                                        ?: throw IllegalArgumentException("缺少媒体代际")
                                    val position = call.argument<Number>("positionMs")?.toLong()
                                        ?: throw IllegalArgumentException("缺少 seek 位置")
                                    if (expectedSession.isEmpty() || expectedSession.length > 96 ||
                                        expectedRef.isEmpty() || expectedRef.length > 128 ||
                                        expectedGeneration <= 0L || position < 0L) {
                                        throw IllegalArgumentException("时间点操作身份无效")
                                    }
                                    client.seekToMatched(expectedSession, expectedRef, expectedGeneration, position)
                                }
                                "previous" -> client.stepQueue(-1)
                                "next" -> client.stepQueue(1)
                                else -> throw IllegalArgumentException("不支持的媒体操作")
                            }
                        }
                    }
                    "openMediaSession" -> {
                        if (MediaPlaybackRuntime.currentWire() == null) {
                            result.error("NO_MEDIA_SESSION", "原播放会话已经结束", null)
                        } else {
                            try {
                                startActivity(Intent(this, MediaPlayerActivity::class.java).apply {
                                    putExtra(MediaPlayerActivity.EXTRA_RESUME_SESSION, true)
                                    addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                                })
                                result.success(null)
                            } catch (_: Exception) {
                                result.error("MEDIA_RESUME_FAILED", "无法恢复播放界面", null)
                            }
                        }
                    }
                    "getModuleStates" -> try {
                        result.success(ModulePreferences.list(this))
                    } catch (_: Exception) {
                        result.error("MODULE_STATE_UNAVAILABLE", "读取模块状态失败", null)
                    }
                    "setModuleEnabled" -> try {
                        val id = call.argument<String>("id")
                        val enabled = call.argument<Boolean>("enabled")
                        result.success(ModulePreferences.setEnabled(this, id, enabled))
                    } catch (error: IllegalArgumentException) {
                        result.error("INVALID_MODULE", error.message ?: "模块状态无效", null)
                    } catch (_: Exception) {
                        result.error("MODULE_STATE_UNCERTAIN", "模块设置未确认保存，请重新读取状态", null)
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
                        startActivity(Intent(this, OmniHomeActivity::class.java).apply {
                            putExtra(OmniHomeActivity.EXTRA_PREVIEW, true)
                        })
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
                            startActivity(Intent(this, BrowserActivity::class.java).apply {
                                putExtra(BrowserActivity.EXTRA_URL, normalized)
                                putExtra(BrowserActivity.EXTRA_OPEN_READER, true)
                                addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT or
                                    Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
                            })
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
                        startActivity(Intent(this, BrowserActivity::class.java).apply {
                            action = Intent.ACTION_VIEW
                            addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT or
                                Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
                        })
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
                    "getLaunchableApps" -> try {
                        result.success(listLaunchableApps())
                    } catch (e: Exception) {
                        result.error("APP_LIST_FAILED", e.message ?: "无法读取应用列表", null)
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


    override fun cleanUpFlutterEngine(flutterEngine: FlutterEngine) {
        localSearchBridge?.close()
        localSearchBridge = null
        actionBridge?.close()
        actionBridge = null
        routerAiDraftBridge?.close()
        routerAiDraftBridge = null
        contentBridge?.close()
        contentBridge = null
        todoBridge?.close()
        todoBridge = null
        releaseMediaWorkspaceClient()
        super.cleanUpFlutterEngine(flutterEngine)
    }

    private fun ensureMediaWorkspaceClient(
        callback: ((Result<PlaybackSessionClient>) -> Unit)? = null,
    ) {
        val activeSessionId = MediaPlaybackRuntime.currentState()?.sessionId
        mediaWorkspaceClient?.let { existing ->
            if (activeSessionId != null && mediaWorkspaceSessionId == activeSessionId) {
                callback?.invoke(Result.success(existing))
                return
            }
            // A service restarted; an old Controller is not a handle to the new session.
            releaseMediaWorkspaceClient()
        }
        if (callback != null) mediaWorkspaceWaiters.add(callback)
        if (mediaWorkspaceConnecting) return
        if (activeSessionId == null || MediaPlaybackRuntime.currentWire() == null) {
            releaseMediaWorkspaceClient()
            return
        }
        mediaWorkspaceConnecting = true
        val ticket = ++mediaWorkspaceGeneration
        PlaybackSessionClient.connect(applicationContext) { outcome ->
            if (ticket != mediaWorkspaceGeneration) {
                outcome.getOrNull()?.close()
                return@connect
            }
            mediaWorkspaceConnecting = false
            val delivered = outcome.fold(
                onSuccess = { client ->
                    if (MediaPlaybackRuntime.currentState()?.sessionId != activeSessionId ||
                        isFinishing || isDestroyed) {
                        client.close()
                        Result.failure<PlaybackSessionClient>(
                            IllegalStateException("Media session changed during connect"),
                        )
                    } else {
                        mediaWorkspaceClient?.close()
                        mediaWorkspaceClient = client
                        mediaWorkspaceSessionId = activeSessionId
                        Result.success(client)
                    }
                },
                onFailure = { Result.failure<PlaybackSessionClient>(it) },
            )
            val waiters = mediaWorkspaceWaiters.toList()
            mediaWorkspaceWaiters.clear()
            waiters.forEach { it(delivered) }
        }
    }

    private fun withMediaWorkspaceClient(
        result: MethodChannel.Result,
        operation: (PlaybackSessionClient) -> ListenableFuture<SessionResult>?,
    ) {
        ensureMediaWorkspaceClient { outcome ->
            outcome.onSuccess { client ->
                try {
                    val receipt = operation(client)
                    if (receipt == null) {
                        result.success(MediaPlaybackRuntime.currentWire())
                    } else {
                        receipt.addListener(
                            {
                                val command = runCatching { receipt.get() }
                                command.onSuccess { sessionResult ->
                                    if (sessionResult.resultCode == SessionResult.RESULT_SUCCESS) {
                                        result.success(MediaPlaybackRuntime.currentWire())
                                    } else {
                                        result.error(
                                            "MEDIA_COMMAND_REJECTED",
                                            "媒体会话拒绝了该操作",
                                            sessionResult.resultCode,
                                        )
                                    }
                                }.onFailure {
                                    result.error("MEDIA_COMMAND_FAILED", "媒体操作未完成", null)
                                }
                            },
                            java.util.concurrent.Executor { runnable -> runOnUiThread(runnable) },
                        )
                    }
                } catch (_: IllegalArgumentException) {
                    result.error("INVALID_MEDIA_COMMAND", "媒体操作参数无效", null)
                } catch (_: Exception) {
                    result.error("MEDIA_COMMAND_FAILED", "媒体操作未完成", null)
                }
            }.onFailure {
                result.error("MEDIA_SESSION_UNAVAILABLE", "无法连接当前媒体会话", null)
            }
        }
    }

    private fun releaseMediaWorkspaceClient() {
        mediaWorkspaceGeneration += 1
        val pending = mediaWorkspaceWaiters.toList()
        mediaWorkspaceWaiters.clear()
        mediaWorkspaceClient?.close()
        mediaWorkspaceClient = null
        mediaWorkspaceSessionId = null
        mediaWorkspaceConnecting = false
        // Complete outstanding MethodChannel requests instead of leaving Dart
        // futures pending forever after a session closes or Flutter is disposed.
        val closed = Result.failure<PlaybackSessionClient>(
            IllegalStateException("Media session is no longer available"),
        )
        pending.forEach { it(closed) }
    }

    internal fun listLaunchableApps(): List<Map<String, String>> {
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
