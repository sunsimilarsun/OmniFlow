package dev.omniflow.omniflow

/** Executable JVM policy checks; not Android gesture injection or device UI acceptance. */
internal object SearchCompactChecks {
    fun run(): Int {
        var count = 0
        fun case(name: String, block: () -> Unit) {
            try { block(); count++ } catch (error: Throwable) { throw AssertionError(name, error) }
        }
        fun swipe(x: Float, y: Float, duration: Long = 100, edge: Boolean = false,
                  pointers: Int = 1): Int {
            val p = SearchSwipePolicy(8f, 48f, 500)
            p.start(150f, 150f, 0, edge)
            p.move(150f + x, 150f + y, duration, pointers)
            return p.finish(150f + x, 150f + y, duration + 1, pointers)
        }
        val choose = SearchCompactPolicy.LeftAction.CHOOSE
        case("empty chooses") { check(SearchCompactPolicy.leftAction(false, true, "", true) == choose) }
        case("whitespace chooses") { check(SearchCompactPolicy.leftAction(false, true, " \t\n", true) == choose) }
        case("invalid default chooses") { check(SearchCompactPolicy.leftAction(false, true, "数学", false) == choose) }
        case("input dispatches") { check(SearchCompactPolicy.leftAction(false, true, "数学", true) == SearchCompactPolicy.LeftAction.SEARCH) }
        case("loading has priority") { check(SearchCompactPolicy.leftAction(true, true, "数学", true) == SearchCompactPolicy.LeftAction.LOADING) }
        case("failed config never guesses") { check(SearchCompactPolicy.leftAction(false, false, "", true) == SearchCompactPolicy.LeftAction.UNAVAILABLE) }
        case("query source allowed") { check(SearchCompactPolicy.canChoose(true, true)) }
        case("disabled source excluded") { check(!SearchCompactPolicy.canChoose(false, true)) }
        case("fixed action excluded") { check(!SearchCompactPolicy.canChoose(true, false)) }
        case("web is search") { check(SearchCompactPolicy.group("WEB") == "search") }
        case("app search is search") { check(SearchCompactPolicy.group("APP_SEARCH") == "search") }
        case("function is shortcut") { check(SearchCompactPolicy.group("APP_FUNCTION") == "shortcuts") }
        case("launch is shortcut subtype") { check(SearchCompactPolicy.group("APP_LAUNCH") == "shortcuts") }
        case("static is fixed even with extras") { check(SearchCompactPolicy.group("APP_SEARCH", true) == "shortcuts") }
        case("unknown not falsely supported") { check(SearchCompactPolicy.group("UNRECOGNIZED") == null) }
        case("left next") { check(swipe(-90f, 5f) == 1) }
        case("right previous") { check(swipe(90f, 5f) == -1) }
        case("tap preserved") { check(swipe(3f, 2f) == 0) }
        case("short drag no switch") { check(swipe(20f, 1f) == 0) }
        case("vertical no switch") { check(swipe(5f, 90f) == 0) }
        case("diagonal not horizontal") { check(swipe(70f, 60f) == 0) }
        case("system edge preserved") { check(swipe(90f, 0f, edge = true) == 0) }
        case("long press preserved") { check(swipe(90f, 0f, duration = 600) == 0) }
        case("multiple pointers cancel") { check(swipe(90f, 0f, pointers = 2) == 0) }
        case("cancel sticky") {
            val p = SearchSwipePolicy(8f, 48f, 500)
            p.start(100f, 0f, 0, false); p.move(80f, 0f, 10, 1); p.cancel()
            check(p.finish(0f, 0f, 50, 1) == 0)
        }
        case("vertical cannot turn into page swipe") {
            val p = SearchSwipePolicy(8f, 48f, 500)
            p.start(100f, 0f, 0, false); p.move(100f, 30f, 10, 1)
            check(p.finish(0f, 30f, 50, 1) == 0)
        }
        case("one gesture one page") {
            val p = SearchSwipePolicy(8f, 48f, 500)
            p.start(100f, 0f, 0, false)
            check(p.finish(0f, 0f, 50, 1) == 1)
            check(p.finish(0f, 0f, 60, 1) == 0)
        }
        case("first no wrap") { check(SearchCompactPolicy.nextIndex(0, -1, 6) == 0) }
        case("last no wrap") { check(SearchCompactPolicy.nextIndex(5, 1, 6) == 5) }
        case("one step clamped") { check(SearchCompactPolicy.nextIndex(2, 5, 6) == 3) }
        case("search subtype isolated") { check(SearchCompactPolicy.validCategory("search", 3) == 0) }
        case("shortcut subtype isolated") { check(SearchCompactPolicy.validCategory("shortcuts", 2) == 0) }
        case("independent page state") {
            val search = SearchCompactPolicy.Page(1, "builtin", 2, 123)
            val shortcut = SearchCompactPolicy.Page(3, "static", 1, 321)
            shortcut.page = 0
            check(search.page == 2 && search.scroll == 123 && shortcut.origin == "static")
        }
        case("all six result scopes retained") { check(SearchResultScope.choices.size == 6) }
        case("shortcut kinds retained") { for (kind in listOf("shortcut", "picked_shortcut", "configured_shortcut", "static_shortcut")) check(SearchResultScope.accepts("shortcut", kind)) }
        case("calculator remains settings") { check(SearchResultScope.accepts("setting", "calculator")) }
        case("scope isolation") { check(!SearchResultScope.accepts("contact", "app")) }
        case("first input still immediate") { check(SearchPerformancePolicy.queryDelayMs(null, 5) == 0L) }
        case("burst still coalesced") { check(SearchPerformancePolicy.queryDelayMs(10, 30) == 48L) }
        case("switch cancels stale frame and completion") {
            val queue = mutableListOf<Runnable>(); val result = mutableListOf<Int>()
            var oldComplete = false; var newComplete = false
            val batcher = SearchFrameBatcher({ queue.add(it) }, { queue.remove(it) }, { 0L })
            batcher.submit((1..20).toList(), { result.add(it) }, { oldComplete = true })
            val stale = queue.single()
            result.clear()
            batcher.submit(listOf(100, 101), { result.add(it) }, { newComplete = true })
            stale.run()
            check(result == listOf(100, 101) && newComplete && !oldComplete)
        }
        case("cancel on pause stops delivered callback") {
            val queue = mutableListOf<Runnable>(); val result = mutableListOf<Int>()
            val batcher = SearchFrameBatcher({ queue.add(it) }, { queue.remove(it) }, { 0L })
            batcher.submit((1..20).toList(), { result.add(it) })
            val stale = queue.single(); batcher.cancel(); val before = result.toList(); stale.run()
            check(result == before && queue.isEmpty())
        }
        return count
    }
}
