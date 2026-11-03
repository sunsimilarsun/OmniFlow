package dev.omniflow.omniflow

/** Executed production-policy checks. No Android mocks and no device/UI claims. */
fun main() {
    var count = 0
    fun checkCase(label: String, block: () -> Boolean) {
        check(block()) { label }; count++; println("PASS $count: $label")
    }
    checkCase("web kind") { SearchProductPolicy.kind("url", "") == "web" }
    for (entry in listOf("public_intent", "public_activity", "public_deeplink", "public_web")) {
        checkCase("app search $entry") { SearchProductPolicy.kind("app_search", entry) == "appsearch" }
    }
    for ((action, entry) in listOf("activity" to "", "deepLink" to "", "app_search" to "open_only")) {
        checkCase("action classification $action/$entry") { SearchProductPolicy.kind(action, entry) == "action" }
    }
    checkCase("full width / case normalization") { SearchProductPolicy.matches("ＧＯＯＧＬＥ", listOf("Google")) }
    checkCase("multiword AND") { SearchProductPolicy.matches("微信 扫码", listOf("微信扫一扫", "扫码")) }
    checkCase("partial AND rejected") { !SearchProductPolicy.matches("微信 天气", listOf("微信扫一扫", "扫码")) }
    checkCase("punctuation separators") { SearchProductPolicy.matches("微信，扫码；公开", listOf("微信扫码公开")) }
    checkCase("blank filter") { SearchProductPolicy.matches("  ", emptyList()) }
    checkCase("name and package fields") { SearchProductPolicy.matches("微信 tencent", listOf("微信", "com.tencent.mm")) }
    checkCase("source identities namespaced") { setOf(SearchProductPolicy.routeKey("x"), SearchProductPolicy.pickedKey("x"), SearchProductPolicy.staticKey("x")).size == 3 }
    for (n in listOf(0, 1, 39, 40, 41, 79, 80, 81, 512, 2048)) {
        val pages = SearchProductPolicy.pageCount(n)
        val rows = (0 until n).toList()
        val covered = (0 until pages).flatMap { page -> rows.drop(SearchProductPolicy.pageStart(n, page)).take(SearchProductPolicy.PAGE_SIZE) }
        checkCase("pagination preserves $n rows") { covered == rows }
    }
    checkCase("negative page clamped") { SearchProductPolicy.pageStart(100, -99) == 0 }
    checkCase("stale page clamped after shrink") { SearchProductPolicy.pageStart(3, 99) == 0 }
    checkCase("large count no overflow") { SearchProductPolicy.pageCount(Int.MAX_VALUE) == 53687092 }
    checkCase("invalid font reset") { SearchProductPolicy.fontScale(Float.NaN) == 1f }
    checkCase("large font retained") { SearchProductPolicy.fontScale(1.3f) == 1.3f }
    checkCase("material whitelist") { SearchProductPolicy.material("unrecognized") == "balanced" }
    checkCase("thin material") { SearchProductPolicy.material("thin") == "thin" }
    checkCase("static result in shortcut scope") { SearchResultScope.accepts("shortcut", "static_shortcut") }
    checkCase("static result not app scope") { !SearchResultScope.accepts("app", "static_shortcut") }
    checkCase("all six local filters") { SearchResultScope.choices.map { it.first }.toSet() == setOf("all", "app", "shortcut", "contact", "calendar", "setting") }
    checkCase("invalid scope rejects") { !SearchResultScope.accepts("invalid", "app") }
    checkCase("raw input untouched by matching") { val q = "  设 计，Ａ  "; SearchProductPolicy.matches(q, listOf("设计a")); q == "  设 计，Ａ  " }
    val before = listOf(SearchSourcePolicy.Entry("g", "url", "", true), SearchSourcePolicy.Entry("b", "url", "", true))
    val pinned = SearchProductPolicy.preservedDefault(null, SearchSourcePolicy.defaultId(null, before))
    checkCase("initial implicit default pinned") { pinned == "g" }
    checkCase("disable default no silent fallback") { SearchSourcePolicy.defaultId(pinned, before.map { if (it.id == "g") it.copy(enabled = false) else it }) == null }
    checkCase("delete default no silent fallback") { SearchSourcePolicy.defaultId(pinned, before.drop(1)) == null }
    checkCase("reorder retains default") { SearchSourcePolicy.defaultId(pinned, before.reversed()) == "g" }
    checkCase("concurrent explicit choice preserved") { SearchProductPolicy.preservedDefault("b", "g") == "b" }
    checkCase("unavailable explicit choice preserved") { SearchProductPolicy.preservedDefault("missing", null) == "missing" }
    checkCase("no candidate no invented default") { SearchProductPolicy.preservedDefault(null, null) == null }
    checkCase("open-only never dock target") { !SearchSourcePolicy.showInDock("app_search", "open_only", true, true) }
    println("TOTAL $count production-policy checks passed; Android/device tests NOT RUN")
}
