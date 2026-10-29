package dev.omniflow.omniflow

import android.app.Activity
import android.content.Context
import io.flutter.plugin.common.BinaryMessenger
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import java.lang.reflect.InvocationTargetException

/**
 * Core owns only bounded, lazy MethodChannel shims. A feature's native bridge is
 * created on the FIRST explicit Dart call for its channel; merely opening
 * Settings/Router/AI does not initialize Notes/Todo/Actions/Media or open files.
 *
 * All class names come from a compiled allowlist and are never taken from an
 * Intent, user file, network response or external plugin. Does not load DEX.
 *
 * The installed split may require process restart before its classes become
 * visible to the current class loader. This host reports absence explicitly.
 */
internal class WorkspaceFeatureHost(
    private val activity: MainActivity,
    private val messenger: BinaryMessenger
) {
    private val channelShims = ArrayList<MethodChannel>()
    private val opened = linkedMapOf<String, WorkspaceFeatureBridge>()
    @Volatile private var closed = false

    init {
        for (spec in WorkspaceFeatureContracts.specs) {
            val channelName = spec.channelName ?: continue
            val shim = MethodChannel(messenger, channelName)
            shim.setMethodCallHandler { call, result -> dispatch(spec, call, result) }
            channelShims.add(shim)
        }
    }

    /** Called by MainActivity's existing router MethodChannel for Media methods. */
    fun dispatchRouterMedia(call: MethodCall, result: MethodChannel.Result) {
        val spec = WorkspaceFeatureContracts.forModule("media")
        if (spec == null) {
            result.error("MODULE_NOT_INSTALLED", "媒体模块不可用", null)
            return
        }
        dispatch(spec, call, result)
    }

    private fun dispatch(
        spec: WorkspaceFeatureSpec,
        call: MethodCall,
        result: MethodChannel.Result
    ) {
        if (closed) {
            result.error("FEATURE_HOST_DETACHED", "工作区已关闭", null)
            return
        }
        if (spec.moduleId !in ModuleBuildProfile.installedIds(activity)) {
            result.error("MODULE_NOT_INSTALLED", "功能模块尚未安装", null)
            return
        }
        if (!ModulePreferences.isEnabled(activity, spec.moduleId)) {
            result.error("MODULE_DISABLED", "该功能模块已停用", null)
            return
        }
        val module = try {
            open(spec)
        } catch (_: ClassNotFoundException) {
            result.error("MODULE_NOT_INSTALLED", "功能模块尚未安装或需要重启 OmniFlow", null)
            return
        } catch (_: LinkageError) {
            result.error("MODULE_INCOMPATIBLE", "功能模块与当前 Core 不兼容", null)
            return
        } catch (_: ReflectiveOperationException) {
            result.error("MODULE_INIT_FAILED", "模块注册失败，未执行请求", null)
            return
        } catch (_: IllegalStateException) {
            result.error("FEATURE_HOST_DETACHED", "工作区已关闭，未执行请求", null)
            return
        } catch (_: SecurityException) {
            result.error("MODULE_INIT_FAILED", "模块注册被系统拒绝", null)
            return
        }
        try {
            module.dispatch(call, result)
        } catch (_: IllegalArgumentException) {
            result.error("INVALID_ARGUMENTS", "模块请求参数无效", null)
        } catch (_: Exception) {
            result.error("MODULE_OPERATION_FAILED", "模块操作未完成，请重新核对状态", null)
        }
    }

    @Synchronized
    @Throws(ClassNotFoundException::class, ReflectiveOperationException::class)
    private fun open(spec: WorkspaceFeatureSpec): WorkspaceFeatureBridge {
        if (closed) throw IllegalStateException("FEATURE_HOST_DETACHED")
        opened[spec.moduleId]?.let { return it }

        val cls = Class.forName(spec.className, true, activity.classLoader)
        if (!WorkspaceFeatureBridge::class.java.isAssignableFrom(cls)) {
            throw ReflectiveOperationException("Untrusted module bridge interface")
        }
        val ownerType = when {
            spec.genericActivityConstructor -> Activity::class.java
            spec.activityConstructor -> MainActivity::class.java
            else -> Context::class.java
        }
        val constructor = cls.getDeclaredConstructor(
            ownerType, BinaryMessenger::class.java, java.lang.Boolean.TYPE)
        // No feature is allowed to replace the Core-installed shim handler.
        val created = try {
            constructor.newInstance(
                if (spec.activityConstructor || spec.genericActivityConstructor) activity else activity.applicationContext,
                messenger, false
            ) as WorkspaceFeatureBridge
        } catch (cause: InvocationTargetException) {
            throw ReflectiveOperationException("Feature constructor refused", cause)
        }
        if (closed) {
            created.close()
            throw IllegalStateException("FEATURE_HOST_DETACHED")
        }
        opened[spec.moduleId] = created
        return created
    }

    /** Never initializes Todo on permission callbacks alone. */
    fun onPermissionResult(requestCode: Int) {
        if (!closed) opened["todo"]?.onPermissionResult(requestCode)
    }

    @Synchronized
    fun close() {
        if (closed) return
        closed = true
        channelShims.forEach { it.setMethodCallHandler(null) }
        channelShims.clear()
        opened.values.toList().forEach { runCatching { it.close() } }
        opened.clear()
    }
}
