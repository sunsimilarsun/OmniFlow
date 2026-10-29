package dev.omniflow.omniflow

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.MotionEvent
import android.widget.TextView
import java.util.concurrent.Executors

/**
 * Core's single predeclared UI Activity for native ZIP screens.
 *
 * Routes are fixed in ModuleHostContractV1. A module gets a real Activity
 * Context but never supplies a platform Activity class name or a manifest.
 */
class ModuleHostActivity : Activity() {
    companion object {
        const val EXTRA_MODULE_ID = "omniflow.host.moduleId"
        const val EXTRA_ROUTE = "omniflow.host.route"
        /** Core-validated WorkspaceLaunch.toWire JSON, never copied from Dart arguments. */
        const val EXTRA_WORKSPACE_LAUNCH = "omniflow.host.workspaceLaunch"

        fun intentFor(context: android.content.Context, id: String, route: String): Intent {
            require(ModuleHostContractV1.acceptsScreen(id, route)) { "UNSUPPORTED_MODULE_ROUTE" }
            return Intent(context, ModuleHostActivity::class.java)
                .putExtra(EXTRA_MODULE_ID, id).putExtra(EXTRA_ROUTE, route)
        }
    }

    private var screen: HostedModuleScreen? = null
    private var resumed = false
    private var moduleId: String? = null
    private var route: String? = null
    private var loadedRegistration: String? = null
    private val preferenceObserver: (String) -> Unit = { changed ->
        if (changed == moduleId) runOnUiThread {
            if (!ModulePreferences.isEnabled(this, changed) ||
                ZipProbeRuntime.registrationIdentity(this, changed) != loadedRegistration) finish()
        }
    }
    private val worker = Executors.newSingleThreadExecutor { job ->
        Thread(job, "omniflow-hosted-screen").apply { isDaemon = true }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Android restores Intent extras on recreation. A restored navigation
        // envelope may reopen its draft, but can never restore a fresh send grant.
        if (savedInstanceState != null) {
            intent?.getStringExtra(EXTRA_WORKSPACE_LAUNCH)?.let { raw ->
                try {
                    val envelope = org.json.JSONObject(raw)
                    if (envelope.has("aiAutoSendAllowed")) {
                        envelope.put("aiAutoSendAllowed", false)
                        intent.putExtra(EXTRA_WORKSPACE_LAUNCH, envelope.toString())
                    }
                } catch (_: org.json.JSONException) {
                    intent.removeExtra(EXTRA_WORKSPACE_LAUNCH)
                }
            }
        }
        val id = intent?.getStringExtra(EXTRA_MODULE_ID)
        val target = intent?.getStringExtra(EXTRA_ROUTE)
        if (!ModuleHostContractV1.acceptsScreen(id, target)) {
            fail("MODULE_ROUTE_UNSUPPORTED：没有此模块页面")
            return
        }
        moduleId = id
        route = target
        ModulePreferences.observe(preferenceObserver)
        if (!ModuleBuildProfile.isCoreOnlyHost(this) ||
            !ModulePreferences.isEnabled(this, id!!)) {
            fail("MODULE_NOT_INSTALLED：模块未安装或已停用")
            return
        }
        fail("正在验证模块签名…")
        val app = applicationContext
        loadedRegistration = ZipProbeRuntime.registrationIdentity(app, id)
        worker.execute {
            val verified = runCatching { ZipProbeRuntime.loadHostedModule(app, id) }
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                verified.fold({ entry ->
                    if (!ModulePreferences.isEnabled(this, id) ||
                        loadedRegistration != ZipProbeRuntime.registrationIdentity(this, id)) {
                        fail("MODULE_CHANGED：模块已停用或更新，请重新打开")
                        return@fold
                    }
                    try { attach(entry.createScreen(this, target!!), savedInstanceState) }
                    catch (_: Exception) { fail("MODULE_SCREEN_FAILED：无法打开模块页面") }
                    catch (_: LinkageError) { fail("MODULE_INCOMPATIBLE：模块页面与 Core 接口不兼容") }
                }, { fail("MODULE_VERIFY_FAILED：请在模块中心重新验证或回退 ZIP") })
            }
        }
    }

    private fun attach(value: HostedModuleScreen, state: Bundle?) {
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
        setContentView(TextView(this).apply {
            text = message
            textSize = 16f
            setPadding(24, 48, 24, 24)
        })
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        if (moduleId != null && !ModulePreferences.isEnabled(this, moduleId!!)) {
            finish()
            return
        }
        screen?.onResume()
    }

    override fun onPause() {
        resumed = false
        screen?.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        ModulePreferences.removeObserver(preferenceObserver)
        try { screen?.onDestroy() }
        finally {
            screen = null
            worker.shutdownNow()
            super.onDestroy()
        }
    }

    override fun onNewIntent(value: Intent) {
        super.onNewIntent(value)
        if (value.getStringExtra(EXTRA_MODULE_ID) != moduleId ||
            value.getStringExtra(EXTRA_ROUTE) != route) {
            fail("MODULE_ROUTE_CONFLICT：不能复用此页面打开其他模块")
            finish()
            return
        }
        setIntent(value)
        screen?.onNewIntent(value)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        screen?.onSaveInstanceState(outState)
        super.onSaveInstanceState(outState)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        screen?.onActivityResult(requestCode, resultCode, data)
    }

    override fun onBackPressed() {
        screen?.onBackPressed() ?: super.onBackPressed()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean =
        screen?.dispatchTouchEvent(event) ?: super.dispatchTouchEvent(event)

    fun dispatchHostTouch(event: MotionEvent): Boolean = super.dispatchTouchEvent(event)
}
