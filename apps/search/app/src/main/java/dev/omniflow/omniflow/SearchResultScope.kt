package dev.omniflow.omniflow

/** Local presentation filter only. Never changes source defaults, query text or authorization. */
internal object SearchResultScope {
    const val ALL = "all"
    const val APP = "app"
    const val SHORTCUT = "shortcut"
    const val CONTACT = "contact"
    const val CALENDAR = "calendar"
    const val SETTING = "setting"
    val choices = listOf(ALL to "全部", APP to "应用", SHORTCUT to "快捷入口",
        CONTACT to "联系人", CALENDAR to "日程", SETTING to "设置")
    fun valid(value: String) = choices.any { it.first == value }
    fun accepts(scope: String, kind: String): Boolean = when (scope) {
        ALL -> true
        APP -> kind == "app"
        SHORTCUT -> kind in setOf("shortcut", "configured_shortcut", "picked_shortcut", "static_shortcut")
        CONTACT -> kind == "contact"
        CALENDAR -> kind == "calendar"
        SETTING -> kind in setOf("setting", "calculator")
        else -> false
    }
}
