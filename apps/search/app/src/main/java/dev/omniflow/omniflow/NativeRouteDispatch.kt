package dev.omniflow.omniflow

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri

/** Android handoff only. Successful startActivity never means search results were verified. */
object NativeRouteDispatch {
    fun execute(activity: Activity, route: NativeRouteStore.Resolved, openInternal: (String) -> Unit) {
        val rule = route.rule
        if (rule.mode == "internalBrowser") {
            require(rule.actionType == "url") { "内置浏览器仅支持 URL 规则" }
            openInternal(route.url)
            return
        }
        val target = when (rule.actionType) {
            "activity" -> {
                val pkg = rule.packageName?.takeIf { it.isNotBlank() }
                    ?: throw IllegalArgumentException("缺少应用包名")
                val cls = rule.targetClass?.takeIf { it.isNotBlank() }
                    ?: throw IllegalArgumentException("缺少 Activity 类名")
                Intent(Intent.ACTION_MAIN).setClassName(pkg, cls)
            }
            "appSearch" -> {
                val pkg = rule.packageName?.takeIf { it.isNotBlank() }
                    ?: throw IllegalArgumentException("缺少目标搜索应用")
                val cls = rule.targetClass?.takeIf { it.isNotBlank() }
                    ?: throw IllegalArgumentException("缺少目标搜索 Activity")
                require(NativeAppSearchDiscovery.isAvailable(activity, pkg, cls)) {
                    "目标应用已卸载、搜索入口已变更或不可访问，请重新扫描"
                }
                NativeAppSearchDiscovery.createIntent(pkg, cls, route.query)
            }
            else -> {
                val uri = Uri.parse(route.url)
                Intent(Intent.ACTION_VIEW, uri).apply {
                    if (rule.mode == "specifiedApp") {
                        require(!rule.packageName.isNullOrBlank()) { "指定目标包名为空" }
                        if (rule.targetClass.isNullOrBlank()) setPackage(rule.packageName)
                        else setClassName(rule.packageName!!, rule.targetClass)
                    }
                    if (rule.mode == "system" && (uri.scheme == "http" || uri.scheme == "https")) {
                        val resolved = activity.packageManager.resolveActivity(
                            this, PackageManager.MATCH_DEFAULT_ONLY)
                        require(resolved?.activityInfo?.packageName != activity.packageName) {
                            "系统默认路由将返回 OmniFlow；请明确选择目标应用"
                        }
                    }
                }
            }
        }
        target.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        // No automatic fallback, no accessibility, no access to private app data.
        activity.startActivity(target)
    }
}
