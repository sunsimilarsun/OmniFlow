package dev.omniflow.omniflow

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.pm.PackageManager
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.WebStorage
import android.webkit.WebView
import android.widget.Toast

/** Browser-owned website permission broker. Never grants unknown WebView resources. */
internal class BrowserSiteAccess(private val activity: Activity, private val activePage: () -> String?) {
    companion object { const val REQUEST_RUNTIME = 5302 }
    private val prefs = activity.getSharedPreferences("browser_site_grants_v1", Context.MODE_PRIVATE)
    private data class Pending(val origin: String, val resources: List<String>,
        val web: PermissionRequest? = null, val geo: GeolocationPermissions.Callback? = null)
    private var pending: Pending? = null
    private var runtimePending: Pending? = null
    private var dialog: AlertDialog? = null

    fun request(request: PermissionRequest) {
        if (runtimePending != null) { request.deny(); return }
        cancelPending()
        val origin = BrowserSitePolicy.origin(request.origin.toString())
        val resources = BrowserSitePolicy.allowedResources(request.resources)
        if (origin == null || resources.isEmpty() || !BrowserSitePolicy.canRequest(origin, activePage())) {
            request.deny(); return
        }
        begin(Pending(origin, resources, web = request))
    }
    fun geolocation(raw: String, callback: GeolocationPermissions.Callback) {
        if (runtimePending != null) { callback.invoke(raw, false, false); return }
        cancelPending()
        val origin = BrowserSitePolicy.origin(raw)
        if (origin == null || !BrowserSitePolicy.canRequest(origin, activePage())) {
            callback.invoke(raw, false, false); return
        }
        begin(Pending(origin, listOf(BrowserSitePolicy.LOCATION), geo = callback))
    }
    private fun begin(value: Pending) {
        pending = value
        val choices = value.resources.map { prefs.getString(key(value.origin, it), "ask") }
        if (choices.any { it == "deny" }) { finish(false); return }
        if (choices.all { it == "allow" }) { requestRuntime(value); return }
        dialog = AlertDialog.Builder(activity).setTitle("网站权限")
            .setMessage("${value.origin}\n\n请求：${value.resources.joinToString("、", transform = ::label)}\n仅对当前 HTTPS 网站授权，可在站点权限中撤销。")
            .setPositiveButton("允许") { _, _ ->
                if (pending === value && BrowserSitePolicy.canRequest(value.origin, activePage())) requestRuntime(value)
                else finish(false)
            }
            .setNegativeButton("拒绝") { _, _ ->
                if (pending === value) {
                    value.resources.forEach { prefs.edit().putString(key(value.origin, it), "deny").apply() }
                    finish(false)
                }
            }.setOnCancelListener { finish(false) }.show()
    }
    private fun runtime(resource: String): String = when (resource) {
        BrowserSitePolicy.VIDEO -> Manifest.permission.CAMERA
        BrowserSitePolicy.AUDIO -> Manifest.permission.RECORD_AUDIO
        else -> Manifest.permission.ACCESS_COARSE_LOCATION
    }
    private fun requestRuntime(value: Pending) {
        if (pending !== value) return
        val missing = value.resources.map(::runtime).distinct().filter {
            activity.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) finish(true)
        else {
            runtimePending = value
            try { activity.requestPermissions(missing.toTypedArray(), REQUEST_RUNTIME) }
            catch (_: RuntimeException) { runtimePending = null; finish(false) }
        }
    }
    fun onPermissionsResult(requestCode: Int): Boolean {
        if (requestCode != REQUEST_RUNTIME) return false
        val value = runtimePending ?: return true
        runtimePending = null
        if (pending !== value) return true
        finish(value.resources.all { activity.checkSelfPermission(runtime(it)) == PackageManager.PERMISSION_GRANTED })
        return true
    }
    private fun finish(allow: Boolean) {
        val value = pending ?: return
        pending = null
        dialog?.setOnCancelListener(null); dialog?.dismiss(); dialog = null
        val granted = allow && !activity.isFinishing && !activity.isDestroyed &&
            BrowserSitePolicy.canRequest(value.origin, activePage())
        if (granted) value.resources.forEach { prefs.edit().putString(key(value.origin, it), "allow").apply() }
        if (granted) value.web?.grant(value.resources.toTypedArray()) else value.web?.deny()
        value.geo?.invoke(value.origin, granted, false)
    }
    fun cancel(request: PermissionRequest) { if (pending?.web === request) cancelPending() }
    fun cancelPending() { finish(false) }
    private fun key(origin: String, resource: String) = "$origin|$resource"
    private fun label(resource: String) = when (resource) {
        BrowserSitePolicy.VIDEO -> "摄像头"
        BrowserSitePolicy.AUDIO -> "麦克风"
        else -> "大致位置"
    }
    private fun clearGrants(origin: String) {
        val editor = prefs.edit()
        prefs.all.keys.filter { it.startsWith("$origin|") }.forEach { editor.remove(it) }
        editor.apply(); GeolocationPermissions.getInstance().clear(origin)
    }
    fun showControls(page: String?, webViews: List<WebView>) {
        cancelPending()
        val origin = BrowserSitePolicy.origin(page)
        val resources = listOf(BrowserSitePolicy.VIDEO, BrowserSitePolicy.AUDIO, BrowserSitePolicy.LOCATION)
        val labels = resources.map { label(it) + "：" + when (prefs.getString(key(origin.orEmpty(), it), "ask")) {
            "allow" -> "允许（仍需系统权限）"; "deny" -> "拒绝"; else -> "每次询问"
        } } + listOf("重置此站权限", "清理此站存储与权限（保留 Cookie）", "清理 Browser 全部站点数据")
        AlertDialog.Builder(activity).setTitle(origin ?: "站点权限与数据")
            .setItems(labels.toTypedArray()) { _, index ->
                if (index < 5 && origin == null) { notice("请先打开网页"); return@setItems }
                when {
                    index < 3 -> AlertDialog.Builder(activity).setTitle(label(resources[index]))
                        .setItems(arrayOf("下次询问", "拒绝")) { _, choice ->
                            prefs.edit().putString(key(origin!!, resources[index]), if (choice == 0) "ask" else "deny").apply()
                            // Reload to stop any currently granted camera/microphone stream.
                            webViews.filter { BrowserSitePolicy.origin(it.url) == origin }.forEach { it.reload() }
                        }.show()
                    index == 3 -> {
                        clearGrants(origin!!)
                        webViews.filter { BrowserSitePolicy.origin(it.url) == origin }.forEach { it.reload() }
                        notice("已重置并重新加载该站页面")
                    }
                    index == 4 -> AlertDialog.Builder(activity).setTitle("清理此站存储与权限？")
                        .setMessage("清除 $origin 的 WebStorage 和已记住的权限。WebView 没有完整的逐站 Cookie 清除接口；退出登录请使用下方的全部站点数据清理。")
                        .setPositiveButton("清除") { _, _ ->
                            WebStorage.getInstance().deleteOrigin(origin!!); clearGrants(origin)
                            webViews.filter { BrowserSitePolicy.origin(it.url) == origin }.forEach { it.reload() }
                            notice("已请求清除该站网页存储与权限；Cookie 保留")
                        }.setNegativeButton("取消", null).show()
                    else -> AlertDialog.Builder(activity).setTitle("清除 Browser 全部站点数据？")
                        .setMessage("将停止已打开的网页，清理本应用的所有站点 Cookie、网页存储、缓存和权限。收藏、历史、过滤订阅、用户脚本和站点偏好保留。此操作不删除系统下载或 Media 任务。")
                        .setPositiveButton("清除") { _, _ ->
                            webViews.forEach { it.stopLoading(); it.loadUrl("about:blank"); it.clearCache(true) }
                            prefs.edit().clear().apply()
                            GeolocationPermissions.getInstance().clearAll()
                            WebStorage.getInstance().deleteAllData()
                            CookieManager.getInstance().removeAllCookies {
                                CookieManager.getInstance().flush(); notice("Cookie 已清除；已请求清理网页存储、缓存与权限")
                            }
                        }.setNegativeButton("取消", null).show()
                }
            }.setNegativeButton("关闭", null).show()
    }
    private fun notice(value: String) = Toast.makeText(activity, value, Toast.LENGTH_LONG).show()
}
