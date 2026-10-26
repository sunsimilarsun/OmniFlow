package dev.omniflow.omniflow

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri

/** Shared dispatch for Router and Browser. Resolve/validate with NativeRouteStore
 * first. Success means Android accepted the handoff, NOT task completion. */
internal object NativeRouteDispatch {
    fun execute(activity: Activity, route: NativeRouteStore.Resolved, openInternal: (String) -> Unit) {
        val rule=route.rule
        if(rule.mode=="internalBrowser"){
            require(rule.actionType=="url"){"内置浏览器仅支持 URL 规则"}
            openInternal(route.url);return
        }
        val target=if(rule.actionType=="activity"){
            val pkg=rule.packageName?.takeIf{it.isNotBlank()}?:throw IllegalArgumentException("缺少应用包名")
            val cls=rule.targetClass?.takeIf{it.isNotBlank()}?:throw IllegalArgumentException("缺少 Activity 类名")
            Intent(Intent.ACTION_MAIN).setClassName(pkg,cls)
        }else{
            val uri=Uri.parse(route.url)
            Intent(Intent.ACTION_VIEW,uri).apply{
                if(rule.mode=="specifiedApp"){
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
        // No catch/retry/chooser or fallback. Caller reports the exact failure.
        activity.startActivity(target)
    }
}
