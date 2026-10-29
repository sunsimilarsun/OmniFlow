package dev.omniflow.omniflow

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.MotionEvent
import android.widget.TextView
import java.util.concurrent.Executors

/** Declared, private Android host. No reflection into Activity internals or unverified code. */
open class BrowserHostActivity : Activity() {
    private var screen: HostedBrowserScreen? = null
    private var resumed = false
    private var loadedRegistration: String? = null
    private val worker = Executors.newSingleThreadExecutor { job ->
        Thread(job, "omniflow-browser-host").apply { isDaemon = true }
    }
    private val preferenceObserver: (String) -> Unit = { changed ->
        if (changed == "browser") runOnUiThread {
            if (!ModulePreferences.isEnabled(this, "browser") ||
                ZipProbeRuntime.registrationIdentity(this, "browser") != loadedRegistration) finish()
        }
    }
    protected open fun builtInScreen(): HostedBrowserScreen? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ModulePreferences.observe(preferenceObserver)
        if (!ModulePreferences.isEnabled(this, "browser")) { fail("浏览器未安装或已停用"); return }
        builtInScreen()?.let { attach(it, savedInstanceState); return }
        setContentView(TextView(this).apply { text = "正在验证浏览器 ZIP…"; setPadding(24, 48, 24, 24) })
        val app = applicationContext
        loadedRegistration = ZipProbeRuntime.registrationIdentity(app, "browser")
        worker.execute {
            val result = runCatching { ZipProbeRuntime.loadBrowser(app) }
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                result.fold({ entry ->
                    if (!ModulePreferences.isEnabled(this, "browser") ||
                        loadedRegistration != ZipProbeRuntime.registrationIdentity(this, "browser")) {
                        fail("浏览器已停用或更新，请重新打开"); return@fold
                    }
                    try { attach(entry.create(this), savedInstanceState) }
                    catch (_: Exception) { fail("浏览器界面无法启动，请回到模块中心重新验证或回退 ZIP") }
                    catch (error: LinkageError) {
                        val message = browserLinkageFailureMessage(error)
                        // LinkageError messages can contain paths or module-provided text.
                        // Keep diagnostics useful without recording URLs or launch payloads.
                        Log.e("OmniFlowBrowserHost", "ZIP_BROWSER_LINKAGE_FAILURE: $message")
                        fail(message)
                    }
                }, { fail("浏览器 ZIP 验证或加载失败，请到模块中心重新安装或回退") })
            }
        }
    }
    private fun attach(value: HostedBrowserScreen, state: Bundle?) {
        screen = value
        try {
            value.onCreate(state)
            if (resumed && !isFinishing) value.onResume()
        } catch (error: Throwable) {
            screen = null
            runCatching { value.onDestroy() }
            throw error
        }
    }
    private fun fail(message: String) {
        setContentView(TextView(this).apply { text = message; textSize = 18f; setPadding(24, 48, 24, 24) })
    }
    override fun onResume() {
        super.onResume(); resumed = true
        if (!ModulePreferences.isEnabled(this, "browser")) { finish(); return }
        screen?.onResume()
    }
    override fun onPause() { resumed = false; screen?.onPause(); super.onPause() }
    override fun onDestroy() {
        ModulePreferences.removeObserver(preferenceObserver)
        try { screen?.onDestroy() }
        finally {
            screen = null
            worker.shutdownNow()
            super.onDestroy()
        }
    }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); screen?.onNewIntent(intent) }
    override fun onSaveInstanceState(outState: Bundle) { screen?.onSaveInstanceState(outState); super.onSaveInstanceState(outState) }
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data); screen?.onActivityResult(requestCode, resultCode, data)
    }
    override fun onBackPressed() { screen?.onBackPressed() ?: super.onBackPressed() }
    override fun dispatchTouchEvent(event: MotionEvent): Boolean = screen?.dispatchTouchEvent(event) ?: super.dispatchTouchEvent(event)
    fun dispatchHostTouch(event: MotionEvent): Boolean = super.dispatchTouchEvent(event)
}

/** A bounded diagnostic: never expose an exception message or its cause. */
internal fun browserLinkageFailureMessage(error: LinkageError): String {
    val type = when (error) {
        is VerifyError -> "VerifyError"
        is IllegalAccessError -> "IllegalAccessError"
        is NoSuchMethodError -> "NoSuchMethodError"
        is NoSuchFieldError -> "NoSuchFieldError"
        is AbstractMethodError -> "AbstractMethodError"
        is NoClassDefFoundError -> "NoClassDefFoundError"
        is UnsupportedClassVersionError -> "UnsupportedClassVersionError"
        is ClassFormatError -> "ClassFormatError"
        is ExceptionInInitializerError -> "ExceptionInInitializerError"
        is IncompatibleClassChangeError -> "IncompatibleClassChangeError"
        else -> "LinkageError"
    }
    return "浏览器接口不兼容（$type），请更新 Core 或回退 ZIP"
}
