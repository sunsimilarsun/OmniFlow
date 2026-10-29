package dev.omniflow.omniflow

import android.app.Activity
import android.content.Context
import io.flutter.plugin.common.BinaryMessenger
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import java.util.concurrent.Future

/** Main-thread bridge leases are tied to the exact verified registration. */
internal class WorkspaceFeatureBridgeCache {
    private data class Lease(val registration: String, val bridge: WorkspaceFeatureBridge)
    private val opened = linkedMapOf<String, Lease>()
    fun peek(moduleId: String, registration: String): WorkspaceFeatureBridge? =
        opened[moduleId]?.takeIf { it.registration == registration }?.bridge
    fun obtain(moduleId: String, registration: String, create: () -> WorkspaceFeatureBridge): WorkspaceFeatureBridge {
        peek(moduleId, registration)?.let { return it }
        discard(moduleId)
        return create().also { opened[moduleId] = Lease(registration, it) }
    }
    fun discard(moduleId: String) { opened.remove(moduleId)?.let { runCatching { it.bridge.close() } } }
    fun close() { opened.keys.toList().forEach(::discard) }
}

/** Lazy Core channel shims; ZIP verification is on a bounded shared worker. */
internal class WorkspaceFeatureHost(
    private val activity: MainActivity,
    private val messenger: BinaryMessenger
) {
    private val channelShims = ArrayList<MethodChannel>()
    private val opened = WorkspaceFeatureBridgeCache()
    private val pending = ArrayList<Future<*>>()
    @Volatile private var closed = false
    private val preferenceObserver: (String) -> Unit = { moduleId ->
        activity.runOnUiThread {
            if (!closed) opened.discard(moduleId)
        }
    }

    init {
        ModulePreferences.observe(preferenceObserver)
        for (spec in WorkspaceFeatureContracts.specs) {
            val channelName = spec.channelName ?: continue
            val shim = MethodChannel(messenger, channelName)
            shim.setMethodCallHandler { call, result -> dispatch(spec, call, result) }
            channelShims.add(shim)
        }
    }

    fun dispatchRouterMedia(call: MethodCall, result: MethodChannel.Result) {
        val spec = WorkspaceFeatureContracts.forModule("media")
        if (spec == null) result.error("MODULE_NOT_INSTALLED", "媒体模块不可用", null)
        else dispatch(spec, call, result)
    }

    private fun unavailable(moduleId: String): String? = when {
        closed -> "FEATURE_HOST_DETACHED"
        !ModuleBuildProfile.isInstalled(activity, moduleId) -> "MODULE_NOT_INSTALLED"
        !ModulePreferences.isRequestedEnabled(activity, moduleId) -> "MODULE_DISABLED"
        !ModulePreferences.isEnabled(activity, moduleId) -> "MODULE_INCOMPATIBLE"
        else -> null
    }

    private fun reject(moduleId: String, code: String, result: MethodChannel.Result) {
        opened.discard(moduleId)
        result.error(code, "模块当前不可执行，请核对安装、启用和版本状态", null)
    }

    private fun dispatch(spec: WorkspaceFeatureSpec, call: MethodCall, result: MethodChannel.Result) {
        unavailable(spec.moduleId)?.let { reject(spec.moduleId, it, result); return }
        if (ModuleBuildProfile.isCoreOnlyHost(activity)) {
            verifyZip(spec.moduleId, { code -> reject(spec.moduleId, code, result) }) { verified ->
                val module = try {
                    opened.obtain(spec.moduleId, verified.registration) {
                        verified.entry.createWorkspaceBridge(activity, messenger)
                            ?: throw ModulePortFailure("MODULE_CAPABILITY_UNAVAILABLE")
                    }
                } catch (error: ModulePortFailure) {
                    reject(spec.moduleId, error.code, result); return@verifyZip
                } catch (_: Exception) {
                    reject(spec.moduleId, "MODULE_INIT_FAILED", result); return@verifyZip
                } catch (_: LinkageError) {
                    reject(spec.moduleId, "MODULE_INCOMPATIBLE", result); return@verifyZip
                } catch (_: AssertionError) {
                    reject(spec.moduleId, "MODULE_INIT_FAILED", result); return@verifyZip
                }
                execute(module, call, result)
            }
            return
        }
        val module = try { openBuiltIn(spec) }
        catch (_: ClassNotFoundException) { reject(spec.moduleId, "MODULE_NOT_INSTALLED", result); return }
        catch (_: LinkageError) { reject(spec.moduleId, "MODULE_INCOMPATIBLE", result); return }
        catch (_: Exception) { reject(spec.moduleId, "MODULE_INIT_FAILED", result); return }
        execute(module, call, result)
    }

    private fun verifyZip(
        moduleId: String, fail: (String) -> Unit,
        ready: (ZipProbeRuntime.VerifiedProvider) -> Unit
    ) {
        val app = activity.applicationContext
        pending.removeAll { it.isDone }
        val job = ModuleCapabilityWorker.submit {
            val loaded = try { Result.success(ZipProbeRuntime.loadProvider(app, moduleId)) }
                catch (error: ModulePortFailure) { Result.failure(error) }
                catch (_: Exception) { Result.failure(ModulePortFailure("MODULE_VERIFICATION_FAILED")) }
                catch (_: LinkageError) { Result.failure(ModulePortFailure("MODULE_INCOMPATIBLE")) }
            activity.runOnUiThread {
                val denied = unavailable(moduleId)
                if (denied != null) { fail(denied); return@runOnUiThread }
                val verified = loaded.getOrNull()
                if (verified == null) {
                    fail((loaded.exceptionOrNull() as? ModulePortFailure)?.code ?: "MODULE_VERIFICATION_FAILED")
                } else if (ZipProbeRuntime.registrationIdentity(app, moduleId) != verified.registration) {
                    fail("MODULE_CHANGED")
                } else ready(verified)
            }
        }
        if (job == null) fail("MODULE_BUSY") else pending.add(job)
    }

    private fun execute(module: WorkspaceFeatureBridge, call: MethodCall, result: MethodChannel.Result) {
        try { module.dispatch(call, result) }
        catch (_: IllegalArgumentException) { result.error("INVALID_ARGUMENTS", "模块请求参数无效", null) }
        catch (_: Exception) { result.error("MODULE_OPERATION_FAILED", "模块操作未完成，请核对状态", null) }
        catch (_: LinkageError) { result.error("MODULE_INCOMPATIBLE", "模块接口不兼容", null) }
        catch (_: AssertionError) { result.error("MODULE_OPERATION_FAILED", "模块自检或操作断言失败", null) }
    }

    private fun openBuiltIn(spec: WorkspaceFeatureSpec): WorkspaceFeatureBridge =
        opened.obtain(spec.moduleId, "built_in") {
            // Full development APK only: exact names are compiled into Core's allowlist.
            val cls = Class.forName(spec.className, true, activity.classLoader)
            if (!WorkspaceFeatureBridge::class.java.isAssignableFrom(cls))
                throw ReflectiveOperationException("Invalid built-in bridge interface")
            val ownerType = when {
                spec.genericActivityConstructor -> Activity::class.java
                spec.activityConstructor -> MainActivity::class.java
                else -> Context::class.java
            }
            cls.getDeclaredConstructor(ownerType, BinaryMessenger::class.java, java.lang.Boolean.TYPE)
                .newInstance(if (spec.activityConstructor || spec.genericActivityConstructor) activity
                    else activity.applicationContext, messenger, false) as WorkspaceFeatureBridge
        }

    /** Permission delivery never creates a previously unopened Todo bridge. */
    fun onPermissionResult(requestCode: Int) {
        if (closed) return
        if (!ModuleBuildProfile.isCoreOnlyHost(activity)) {
            opened.peek("todo", "built_in")?.onPermissionResult(requestCode)
            return
        }
        val registration = ZipProbeRuntime.registrationIdentity(activity, "todo") ?: return
        if (opened.peek("todo", registration) == null) { opened.discard("todo"); return }
        verifyZip("todo", { opened.discard("todo") }) { verified ->
            opened.peek("todo", verified.registration)?.onPermissionResult(requestCode)
        }
    }

    fun close() {
        if (closed) return
        closed = true
        ModulePreferences.removeObserver(preferenceObserver)
        channelShims.forEach { it.setMethodCallHandler(null) }
        channelShims.clear()
        pending.forEach { it.cancel(true) }
        pending.clear()
        opened.close()
    }
}
