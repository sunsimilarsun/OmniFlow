package dev.omniflow.omniflow

import android.app.Activity
import android.app.SearchManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import java.util.concurrent.Future
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Search-owned explicit dispatch, including user-initiated messaging search pages.
 * Success means Android accepted a handoff, not that the target performed a search. */
object NativeRouteDispatch {
    /** Must be called on the UI thread. Shell cancellation polls the same UI-owned session guard. */
    fun executeAdvancedInSession(activity: Activity, route: NativeRouteStore.Resolved,
                                 currentSession: () -> Boolean,
                                 completed: (Result<String>) -> Unit): Future<*>? {
        check(Looper.myLooper() == Looper.getMainLooper()) { "高级动作需从界面提交" }
        val prepared = runCatching {
            NativeRouteStore.validateAll(listOf(route.rule))
            require(route.rule.advancedAction && route.rule.enabled && currentSession() && !activity.isFinishing && !activity.isDestroyed) {
                "入口已停用或页面已改变"
            }
        }
        prepared.onFailure { completed(Result.failure(it)); return null }
        if (route.rule.actionType == "intent") {
            val main = Handler(Looper.getMainLooper())
            val job = SearchAsyncWorker.submit {
                val checked = runCatching {
                val target = SearchAdvancedIntentPolicy.build(requireNotNull(route.rule.advancedIntent), route.query)
                val info = target.component?.let { activity.packageManager.getActivityInfo(it, 0) }
                    ?: activity.packageManager.resolveActivity(target, 0)?.activityInfo
                require(info != null && info.packageName != activity.packageName && info.exported && info.enabled &&
                    info.applicationInfo?.enabled != false &&
                    (info.permission.isNullOrBlank() || activity.checkSelfPermission(info.permission) == PackageManager.PERMISSION_GRANTED)) {
                    "Intent目标不存在、未公开或当前无权限；未改投其他入口"
                }
                require(route.rule.packageName == null || info.packageName == route.rule.packageName) { "Intent解析到了其他应用" }
                    if (Thread.currentThread().isInterrupted) throw java.util.concurrent.CancellationException("启动已取消")
                    target
                }
                main.post {
                    completed(checked.fold({ target -> runCatching {
                        require(currentSession() && !activity.isFinishing && !activity.isDestroyed) { "页面已改变，未启动" }
                        // Preserve requested flags; PM/Binder preflight happens off the main thread.
                        activity.startActivity(target)
                        "Android已接受Intent；不代表目标功能已完成"
                    } }, { Result.failure(it) }))
                }
            }
            if (job == null) completed(Result.failure(IllegalStateException("启动队列已满，请稍后重试")))
            return job
        }
        val main = Handler(Looper.getMainLooper()); val done = AtomicBoolean()
        var job: Future<*>? = null
        val guard = object : Runnable {
            override fun run() {
                if (done.get()) return
                if (!currentSession() || activity.isFinishing || activity.isDestroyed) {
                    job?.cancel(true)
                    if (done.compareAndSet(false, true)) completed(Result.failure(IllegalStateException("页面已改变，启动已取消")))
                } else main.postDelayed(this, 80)
            }
        }
        job = SearchShellExecutor.submit {
            val outcome = runCatching {
                // A queued launch must pass a fresh UI-owned guard before creating any process.
                // Polling alone could otherwise race a paused page or a changed query.
                val gate = FutureTask<Boolean> { !done.get() && currentSession() && !activity.isFinishing && !activity.isDestroyed }
                main.post(gate)
                try { require(gate.get(2, TimeUnit.SECONDS)) { "页面已改变，未启动" } }
                finally { main.removeCallbacks(gate); gate.cancel(false) }
                if (Thread.currentThread().isInterrupted) throw java.util.concurrent.CancellationException("启动已取消")
                SearchShellExecutor.run(requireNotNull(route.rule.shellLaunch)).requireAccepted()
            }
            main.post {
                main.removeCallbacks(guard)
                if (done.compareAndSet(false, true)) {
                    if (!currentSession() || activity.isFinishing || activity.isDestroyed)
                        completed(Result.failure(IllegalStateException("页面已改变，请核对目标状态")))
                    else completed(outcome)
                }
            }
        }
        if (job == null) { done.set(true); completed(Result.failure(IllegalStateException("启动队列已满，请稍后重试"))) }
        else main.post(guard)
        return job
    }
    /** A user-tapped URL suggestion always opens this URL, regardless of default search source. */
    fun openWebUrlInSession(activity: Activity, url: String, currentSession: () -> Boolean) {
        require(SearchTextUrls.wholeWebAddress(url) == url) { "网页链接无效" }
        val target = Intent(Intent.ACTION_VIEW, Uri.parse(url).normalizeScheme())
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val resolved = activity.packageManager.resolveActivity(target, PackageManager.MATCH_DEFAULT_ONLY)
        require(resolved?.activityInfo?.packageName != activity.packageName) {
            "系统默认路由将返回 Search；请在系统设置中选择浏览器"
        }
        require(currentSession()) { "搜索内容或页面已改变，未打开链接" }
        activity.startActivity(target)
    }

    fun execute(activity: Activity, route: NativeRouteStore.Resolved, openInternal: (String) -> Unit) =
        executeChecked(activity, route, { true }, false, openInternal)

    fun executeInSession(activity: Activity, route: NativeRouteStore.Resolved,
                         currentSession: () -> Boolean, openInternal: (String) -> Unit) =
        executeChecked(activity, route, currentSession, true, openInternal)

    private fun executeChecked(activity: Activity, route: NativeRouteStore.Resolved,
                               currentSession: () -> Boolean, requireDeclaredStandard: Boolean,
                               openInternal: (String) -> Unit) {
        val rule=route.rule
        NativeRouteStore.validateAll(listOf(rule))
        require(rule.enabled) { "此搜索来源已停用" }
        require(!rule.advancedAction) { "高级动作必须通过可取消的executeAdvancedInSession入口执行" }
        if (rule.actionType == "app_search") {
            executeAppSearch(activity, route, currentSession, requireDeclaredStandard)
            return
        }
        if(rule.mode=="internalBrowser"){
            require(rule.actionType=="url"){"内置浏览器仅支持 URL 规则"}
            require(currentSession()) { "页面或应用偏好已改变，未执行搜索" }
            openInternal(route.url);return
        }
        val target=if(rule.actionType=="activity"){
            val pkg=rule.packageName?.takeIf{it.isNotBlank()}?:throw IllegalArgumentException("缺少应用包名")
            val cls=rule.targetClass?.takeIf{it.isNotBlank()}?:throw IllegalArgumentException("缺少 Activity 类名")
            Intent(Intent.ACTION_MAIN).setClassName(pkg,cls)
        }else{
            val uri=Uri.parse(route.url)
            Intent(Intent.ACTION_VIEW,uri).apply{
                if (rule.browsableShortcut) {
                    require(rule.mode=="specifiedApp" && !rule.packageName.isNullOrBlank() &&
                        rule.targetClass==null) { "Deep Link 必须绑定指定 App" }
                    // Only exported BROWSABLE handlers inside this exact package may receive it.
                    addCategory(Intent.CATEGORY_BROWSABLE)
                    setPackage(rule.packageName)
                } else if(rule.mode=="specifiedApp"){
                    require(!rule.packageName.isNullOrBlank()){"指定目标包名为空"}
                    if(rule.targetClass.isNullOrBlank())setPackage(rule.packageName)
                    else setClassName(rule.packageName!!,rule.targetClass)
                }
                if(rule.mode=="system"&&(uri.scheme=="http"||uri.scheme=="https")){
                    val resolved=activity.packageManager.resolveActivity(this,PackageManager.MATCH_DEFAULT_ONLY)
                    require(resolved?.activityInfo?.packageName!=activity.packageName){
                        "系统默认路由将返回 OmniFlow；请明确选择目标应用"}
                }
            }
        }
        target.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (rule.actionType == "deepLink") {
            val info = activity.packageManager.resolveActivity(target, 0)?.activityInfo
            if (info == null) {
                // Visibility-filtered queries are not proof that a package-bound URI cannot start.
                // Android still enforces export/access rules. Never remove the package or retry elsewhere.
                require(target.component == null && rule.mode == "specifiedApp" &&
                    !rule.packageName.isNullOrBlank() && target.`package` == rule.packageName &&
                    rule.packageName != activity.packageName) { "此公开链接入口已失效或不可见" }
            } else {
                require(info.packageName == rule.packageName && info.exported && info.enabled &&
                    info.applicationInfo?.enabled != false &&
                    (info.permission.isNullOrBlank() || activity.checkSelfPermission(info.permission) ==
                        PackageManager.PERMISSION_GRANTED)) { "此公开链接未由指定应用公开，或当前无权访问" }
            }
        }
        // No catch/retry/chooser or fallback. Caller reports the exact failure.
        require(currentSession()) { "页面或应用偏好已改变，未执行搜索" }
        activity.startActivity(target)
    }
    private fun executeAppSearch(activity: Activity, route: NativeRouteStore.Resolved,
                                 currentSession: () -> Boolean, requireDeclaredStandard: Boolean) {
        val rule = route.rule
        require(rule.enabled) { "应用搜索来源已停用" }
        val pkg = rule.packageName ?: throw IllegalArgumentException("目标应用包名为空")
        require(pkg != activity.packageName) { "应用搜索目标不能指向 Search 自身" }
        rule.fillTarget?.let { target ->
            require(currentSession()) { "搜索内容或页面已改变，请重新选择入口" }
            MessagingSearchAccessibilityService.open(activity, target, route.query)
            return
        }
        val pm = activity.packageManager
        val standardQuery = rule.intentAction.ifBlank { Intent.ACTION_SEARCH } == Intent.ACTION_SEARCH &&
            rule.queryKey == SearchManager.QUERY
        val target = when (rule.entryType) {
            "open_only" -> pm.getLaunchIntentForPackage(pkg)
                ?: throw IllegalArgumentException("目标 App 未安装或无可公开启动的入口")
            "search_page" -> Intent(Intent.ACTION_MAIN).setClassName(pkg, requireNotNull(rule.targetClass))
            "public_intent" -> keywordIntent(rule, route.query).setPackage(pkg)
            "public_deeplink" -> Intent(Intent.ACTION_VIEW, Uri.parse(route.url)).setPackage(pkg).apply {
                rule.targetClass?.let { setClassName(pkg, it) }
            }
            "public_activity" -> {
                val cls = rule.targetClass ?: throw IllegalArgumentException("缺少公开 Activity")
                val requested = ComponentName(pkg, cls)
                bindKeywordReceiver(activity, keywordIntent(rule, route.query), requested, standardQuery,
                    requireDeclaredStandard)
            }
            "public_web" -> Intent(Intent.ACTION_VIEW, Uri.parse(route.url))
            else -> throw IllegalArgumentException("不支持的应用内部搜索接口")
        }
        if (rule.entryType !in setOf("public_activity", "open_only", "search_page")) {
            val resolved = pm.resolveActivity(target, 0)?.activityInfo
            if (rule.entryType == "public_deeplink" && resolved == null) {
                // Android 11+ package visibility may filter resolveActivity even
                // though an explicit package-bound startActivity can work.
                // No implicit browser or other-app fallback is permitted.
                // The caller catches ActivityNotFoundException if it is absent.
                require(target.component == null && target.getPackage() == pkg) { "未找到指定的应用搜索页面或包名不匹配" }
            } else {
                require(resolved != null) { "未发现可处理该公开搜索接口的应用" }
                require(resolved.packageName != activity.packageName && resolved.exported && resolved.enabled &&
                    resolved.applicationInfo?.enabled != false &&
                    (resolved.permission.isNullOrBlank() || activity.checkSelfPermission(resolved.permission) ==
                        PackageManager.PERMISSION_GRANTED)) { "搜索入口未公开、已停用或当前无权访问" }
                if (rule.entryType != "public_web") {
                    require(resolved.packageName == pkg) {
                        "搜索接口未由指定 App 公开"
                    }
                    if (rule.entryType == "public_intent" && standardQuery) {
                        bindKeywordReceiver(activity, target, ComponentName(pkg, resolved.name), true,
                            requireDeclaredStandard)
                    }
                } else {
                    require(resolved.packageName != activity.packageName) {
                        "网页搜索目标不能指向 Search 自身"
                    }
                }
            }
        }
        target.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        require(currentSession()) { "页面或应用偏好已改变，未执行搜索" }
        activity.startActivity(target)
        if (rule.manualSearchPage) Toast.makeText(activity, "请在目标应用的搜索页输入关键词", Toast.LENGTH_SHORT).show()
    }

    private fun bindKeywordReceiver(activity: Activity, intent: Intent, requested: ComponentName,
                                    standardQuery: Boolean, requireDeclaredStandard: Boolean): Intent {
        if (standardQuery && requireDeclaredStandard) require(NativeAppSearchDiscovery.isAvailable(activity,
            requested.packageName, requested.className)) { "应用已撤销公开搜索声明，请重新搜索" }
        val receiver = if (standardQuery)
            NativeAppSearchDiscovery.standardTarget(activity, requested) else requested
        val info = activity.packageManager.getActivityInfo(receiver, 0)
        require(info.exported && info.enabled && info.applicationInfo.enabled &&
            (info.permission.isNullOrBlank() ||
                activity.checkSelfPermission(info.permission) == PackageManager.PERMISSION_GRANTED)) {
            "目标搜索页面未公开、已停用或无权访问"
        }
        return intent.setComponent(receiver)
    }

    private fun keywordIntent(rule: NativeRouteStore.Rule, query: String): Intent {
        val action = rule.intentAction.ifBlank { Intent.ACTION_SEARCH }
        return Intent(action).apply {
            for ((key, value) in NativeAppSearchDiscovery.keywordExtras(action, rule.queryKey, query))
                putExtra(key, value)
        }
    }
}
