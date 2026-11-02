package dev.omniflow.omniflow

/** Executable Android-free policy checks; not device/UI or SDK compilation tests. */
fun main() {
    val cases = linkedMapOf<String, () -> Boolean>(
        "keyboard defaults on" to { SearchProductPreferences().keyboard },
        "keyboard can be off" to { !SearchProductPreferences(keyboard = false).keyboard },
        "balanced is initial material" to { SearchProductPreferences().material == "balanced" },
        "three supported materials" to { SearchProductPreferences.MATERIALS.all { SearchProductPreferences(material = it).material == it } },
        "invalid material rejected" to { runCatching { SearchProductPreferences(material = "opaque-window") }.isFailure },
        "invalid font rejected" to { runCatching { SearchProductPreferences(textPercent = 200) }.isFailure },
        "font scaling" to { SearchProductPreferences(textPercent = 130).textScale == 1.3f },
        "labels dock" to { SearchProductPolicy.dockHeight(true, 100) == 75 },
        "icon dock" to { SearchProductPolicy.dockHeight(false, 100) == 60 },
        "large labels have room" to { SearchProductPolicy.dockHeight(true, 130) == 80 },
        "large icons do not shrink touches" to { SearchProductPolicy.dockHeight(false, 130) >= 48 },
        "blur absent uses readable fallback" to { SearchProductPolicy.MATERIALS_FOR_TEST().all { SearchProductPolicy.effectiveMaterial(it, false) == "highcontrast" } },
        "blur supported preserves choice" to { SearchProductPolicy.effectiveMaterial("thin", true) == "thin" },
        "unknown settings path fails safe" to { SearchProductPolicy.section("root-execute") == "settings" },
        "known settings paths" to { SearchProductPolicy.sections.all { SearchProductPolicy.section(it) == it } },
        "static provenance independent of kind" to { SearchProductPolicy.origin(true, "APP_FUNCTION") == "static" },
        "search protocol provenance" to { SearchProductPolicy.origin(false, "APP_SEARCH") == "protocol" },
        "launcher provenance" to { SearchProductPolicy.origin(false, "APP_LAUNCH") == "launcher" },
        "preset provenance" to { SearchProductPolicy.origin(false, "APP_FUNCTION") == "builtin" },
        "qualified search" to { SearchProductPolicy.qualified("@Bing  毛玻璃", mapOf("bing" to "bing-id")) == SearchProductPolicy.Qualified("bing-id", "毛玻璃") },
        "Chinese named target" to { SearchProductPolicy.qualified("@百度  空间向量", mapOf("百度" to "baidu"))?.query == "空间向量" },
        "unknown qualifier" to { SearchProductPolicy.qualified("@other foo", mapOf("bing" to "bing-id")) == null },
        "empty qualified payload" to { SearchProductPolicy.qualified("@Bing  ", mapOf("bing" to "bing-id")) == null },
        "plain query not commandeered" to { SearchProductPolicy.qualified("Bing foo", mapOf("bing" to "bing-id")) == null },
        "qualifier preserves raw payload" to { SearchProductPolicy.qualified("@g a+b & 中文", mapOf("g" to "google"))?.query == "a+b & 中文" },
        "static in shortcut filter" to { SearchResultScope.accepts(SearchResultScope.SHORTCUT, "static_shortcut") },
        "picked in shortcut filter" to { SearchResultScope.accepts(SearchResultScope.SHORTCUT, "picked_shortcut") },
        "contact not an app" to { !SearchResultScope.accepts(SearchResultScope.APP, "contact") },
        "unknown filter rejected" to { !SearchResultScope.valid("root") },
        "every result visible in all" to { listOf("app", "shortcut", "static_shortcut", "calendar", "contact").all { SearchResultScope.accepts("all", it) } },
        "touch and card contract" to { SearchProductPolicy.TOUCH_DP >= 48 && SearchProductPolicy.SEARCH_DP == 60 && SearchProductPolicy.RESULT_MIN_DP == 68 }
    )
    cases.forEach { (name, checkCase) -> check(checkCase()) { name }; println("PASS $name") }
    println("Product policy: ${cases.size}/${cases.size} PASS")
}
private fun SearchProductPolicy.MATERIALS_FOR_TEST() = SearchProductPreferences.MATERIALS
