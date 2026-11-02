package dev.omniflow.omniflow

/** Executable JVM checks; no Android mocks and no claim of testing framework APIs. */
fun main() {
    var checks = 0
    fun verify(name: String, condition: Boolean) {
        check(condition) { "FAIL: $name" }
        checks++
    }
    for (api in 24..36) {
        verify("cached boundary $api", SearchAccessPolicy.includeCached(api) == (api >= 30))
        verify("assistant pins boundary $api", SearchAccessPolicy.includeOtherLauncherPins(api, true) == (api >= 28))
        verify("non-assistant pins $api", !SearchAccessPolicy.includeOtherLauncherPins(api, false))
    }
    verify("standard", SearchAccessPolicy.effectiveMode(false, false) == "standard")
    verify("not granted by role", SearchAccessPolicy.effectiveMode(true, false) == "assistant_pending_host")
    verify("effective assistant", SearchAccessPolicy.effectiveMode(true, true) == "assistant_ready")
    verify("other host", SearchAccessPolicy.effectiveMode(false, true) == "shortcut_host")
    verify("single Han", SearchAccessPolicy.matches("扫", listOf("扫一扫", "应用")))
    verify("single Latin", SearchAccessPolicy.matches("a", listOf("Alpha")))
    verify("empty browse", SearchAccessPolicy.matches("", listOf("任意入口")))
    verify("cross-field AND", SearchAccessPolicy.matches("微信 扫", listOf("扫一扫", "微信")))
    verify("missing required term", !SearchAccessPolicy.matches("微信 电话", listOf("扫一扫", "微信")))
    verify("case normalization", SearchAccessPolicy.matches("ALPHA", listOf("alpha")))
    verify("NFKC", SearchAccessPolicy.matches("ＡＢＣ", listOf("abc")))
    verify("Chinese separators", SearchAccessPolicy.matches("微信，扫；码", listOf("微信扫码")))
    verify("package", SearchAccessPolicy.matches("com.example", listOf("快捷方式", "com.example.app")))
    verify("none", !SearchAccessPolicy.matches("不存在", listOf("打开应用")))
    for (n in listOf(0, 1, 8, 39, 40, 41, 80, 81, 512, 513)) {
        val items = (0 until n).toList()
        val first = SearchAccessPolicy.page(items, 0)
        verify("page size $n", first.items.size <= 40)
        verify("no negative page $n", SearchAccessPolicy.page(items, -1).page == 0)
        verify("clamp final page $n", SearchAccessPolicy.page(items, Int.MAX_VALUE).page == first.pages - 1)
        val reassembled = (0 until first.pages).flatMap { SearchAccessPolicy.page(items, it).items }
        verify("no lost or repeated entries $n", reassembled == items)
        verify("total reflects matches $n", first.total == n)
        verify("empty range or one-based $n", first.from == if (n == 0) 0 else 1)
    }
    verify("invalid zero page size", runCatching { SearchAccessPolicy.page(listOf(1), 0, 0) }.isFailure)
    verify("oversized page", runCatching { SearchAccessPolicy.page(listOf(1), 0, 101) }.isFailure)
    verify("directory capacity exceeds preview", SearchAccessPolicy.PAGE_SIZE > 8)
    verify("bounded window count", SearchAccessPolicy.MAX_GLASS_WINDOWS in 1..16)
    println("PASS: $checks JVM policy checks (framework, APK and device tests NOT RUN)")
}
