package dev.omniflow.omniflow

import android.content.Context

/** Resolves saved identities on demand, never enumerates apps while a query is typed. */
internal object SearchQuickActionTargets {
    data class Target(val row: SearchQuickActionStore.Entry, val rule: NativeRouteStore.Rule? = null,
                      val item: NativeLocalSearch.Item? = null, val system: NativeSystemShortcutStore.Ref? = null)
    fun prepare(context: Context, expected: SearchQuickActionStore.Entry): Target {
        require(expected.enabled && SearchQuickActionStore.read(context).any { it == expected }) { "动作已改变或移除，请重新打开搜索" }
        return when (expected.kind) {
            "rule" -> Target(expected, rule = NativeRouteStore.loadAll(context).firstOrNull { it.id == expected.target && it.enabled }
                ?: error("引用的入口不存在或已停用，请在动作区重新选择"))
            "app" -> Target(expected, item = NativeLocalSearch.Item("app", expected.name, "快捷动作", packageName = expected.target))
            "static" -> {
                val ref = NativeStaticShortcutStore.load(context).firstOrNull { it.key == expected.target && it.owner == expected.owner }
                    ?: error("静态入口引用已失效，请重新添加")
                Target(expected, item = NativeStaticShortcutStore.item(ref))
            }
            "picked" -> {
                val ref = NativePickedShortcutStore.load(context).firstOrNull { it.id == expected.target && it.owner == expected.owner }
                    ?: error("创建器入口引用已失效，请重新添加")
                Target(expected, item = NativeLocalSearch.Item("picked_shortcut", ref.label, "快捷动作", packageName = ref.owner, shortcutId = ref.id))
            }
            "system" -> {
                val ref = NativeSystemShortcutStore.load(context).firstOrNull { it.id == expected.target && it.owner == expected.owner }
                    ?: error("系统入口引用已失效，请重新添加")
                Target(expected, item = NativeLocalSearch.Item("shortcut", ref.label, "快捷动作", packageName = ref.owner, shortcutId = ref.id), system = ref)
            }
            in SearchQuickActionStore.tools -> Target(expected)
            else -> error("未知动作")
        }
    }
}
