package dev.omniflow.omniflow

import java.util.concurrent.CancellationException

/** Pure production-policy cases; no Android/device behavior is implied. */
internal object SearchWindowCases {
    private data class Row(val id: String, val kind: String, val title: String = "工具", val rank: Int = 1)
    fun runAll(report: (String) -> Unit): Int {
        var count = 0
        fun test(name: String, work: () -> Unit) { work(); count++; report("PASS $name") }
        fun order(rows: List<Row>, limit: Int = 56, cancel: () -> Unit = {}) =
            UnifiedSearchRanking.order(rows, "工具", { it.id }, { it.kind }, { it.title }, { "" },
                { it.rank }, limit = limit, checkCancelled = cancel)
        fun windows(rows: List<Row>, limit: Int = 56) = SearchResultWindow.build(rows, { it.kind }, limit)
        fun failure(work: () -> Unit) { check(runCatching(work).isFailure) }
        test("window contacts survive more than 56 higher-ranked apps") {
            val rows = List(90) { Row("a$it", "app") } + Row("contact", "contact")
            val result = windows(order(rows, 4096))
            check(result.all.items.size == 56 && result.all.items.none { it.kind == "contact" })
            check(result.page("contact").items.single().id == "contact")
            check(result.all.matched == 91 && result.page("app").matched == 90)
        }
        test("window independent category caps and accurate batch counts") {
            val result = windows(List(80) { Row("a$it", "app") } + List(70) { Row("c$it", "contact") })
            check(result.all.items.size == 56 && result.page("app").items.size == 56 && result.page("contact").items.size == 56)
            check(result.page("app").matched == 80 && result.page("contact").matched == 70)
            check(result.all.truncated && result.page("contact").truncated)
        }
        test("window exact cap not truncated") { check(!windows(List(56) { Row("a$it", "app") }).all.truncated) }
        test("window retains sorted relative order") {
            val rows = listOf(Row("c2", "contact"), Row("a1", "app"), Row("c1", "contact"))
            check(windows(rows).page("contact").items.map { it.id } == listOf("c2", "c1"))
        }
        test("window shortcut types and calculator categories") {
            val kinds = listOf("shortcut", "static_shortcut", "configured_shortcut", "picked_shortcut", "calculator", "setting")
            val result = windows(kinds.map { Row(it, it) })
            check(result.page("shortcut").matched == 4 && result.page("setting").matched == 2 && result.page("app").matched == 0)
        }
        test("window calendar survives other groups") {
            check(windows(List(56) { Row("a$it", "app") } + Row("event", "calendar")).page("calendar").items.single().id == "event")
        }
        test("window empty and unknown category") {
            val result = windows(emptyList()); check(result.all.items.isEmpty() && result.all.matched == 0 && !result.all.truncated)
            check(result.page("invalid").matched == 0)
        }
        test("window unknown result remains only in all") {
            val result = windows(listOf(Row("unknown", "future")))
            check(result.all.matched == 1 && result.groups.values.all { it.matched == 0 })
        }
        test("window immutable input snapshot") {
            val rows = mutableListOf(Row("a", "app")); val result = windows(rows); rows.clear()
            check(result.all.items.size == 1 && result.page("app").items.size == 1 && result.page("all") === result.all)
        }
        test("window retained references bounded to 336") {
            val kinds = listOf("app", "shortcut", "contact", "calendar", "setting")
            val result = windows(kinds.flatMap { kind -> List(700) { Row("$kind$it", kind) } })
            check(result.all.items.size + result.groups.values.sumOf { it.items.size } == 336)
        }
        test("window custom and invalid caps") {
            check(windows(List(100) { Row("a$it", "app") }, 3).page("app").items.size == 3)
            failure { windows(emptyList(), 0) }; failure { windows(emptyList(), 257) }
            failure { windows(List(4097) { Row("a$it", "app") }) }
        }
        test("window cancellation during projection") {
            var checkpoints = 0
            val error = runCatching { SearchResultWindow.build(List(100) { Row("a$it", "app") }, { it.kind }, checkCancelled = {
                if (++checkpoints == 10) throw CancellationException()
            }) }.exceptionOrNull()
            check(error is CancellationException && checkpoints == 10)
        }
        test("window repeated category switch uses same snapshot") {
            val result = windows(listOf(Row("a", "app"), Row("c", "contact")))
            repeat(100) { check(result.page("contact").items.single().id == "c"); check(result.page("app").items.size == 1) }
        }
        test("ranking candidates beyond former 256 and default cap unchanged") {
            val rows = List(400) { Row("a$it", "app") }
            check(order(rows, 4096).size == 400 && order(rows).size == 56)
            failure { order(rows, 4097) }
        }
        test("ranking deduplicates before category counts") {
            val result = windows(order(listOf(Row("same", "shortcut"), Row("same", "static_shortcut")), 4096))
            check(result.all.matched == 1 && result.page("shortcut").matched == 1)
        }
        test("ranking cancellation before parsing") {
            check(runCatching { order(emptyList(), cancel = { throw CancellationException() }) }.exceptionOrNull() is CancellationException)
        }
        test("ranking cancellation during row extraction") {
            var checkpoints = 0
            val error = runCatching { order(List(100) { Row("a$it", "app") }, cancel = {
                if (++checkpoints == 12) throw CancellationException()
            }) }.exceptionOrNull()
            check(error is CancellationException && checkpoints == 12)
        }
        test("ranking cancellation during sorting") {
            val rows = List(180) { Row("a${(it * 73) % 181}", "app") }; var checkpoints = 0
            check(runCatching { order(rows, 4096) {
                if (++checkpoints == rows.size + 3) throw CancellationException()
            } }.exceptionOrNull() is CancellationException)
        }
        test("ranking ties stable across shuffled input") {
            val rows = List(200) { Row("a$it", "app") }
            check(order(rows, 4096) == order(rows.reversed(), 4096))
        }
        test("ranking phrase cannot span static fields") {
            val row = Row("s", "static_shortcut", "数学")
            check(UnifiedSearchRanking.order(listOf(row), "\"数学 工具\"", { it.id }, { it.kind }, { it.title },
                { "" }, { 0 }, extraSearchFields = { listOf("工具") }, verifiedTermMatches = setOf(row)).isEmpty())
        }
        test("ranking literal phrase in static parent allowed") {
            val row = Row("s", "static_shortcut", "扫一扫")
            check(UnifiedSearchRanking.order(listOf(row), "\"支付 工具\" 扫", { it.id }, { it.kind }, { it.title },
                { "" }, { 2 }, extraSearchFields = { listOf("支付 工具", "example.app") }, verifiedTermMatches = setOf(row)) == listOf(row))
        }
        test("ranking quoted normalized whitespace") {
            val row = Row("s", "static_shortcut", "FOO   BAR")
            check(UnifiedSearchRanking.order(listOf(row), "“ｆｏｏ ｂａｒ”", { it.id }, { it.kind }, { it.title }, { "" }, { 0 }) == listOf(row))
        }
        test("window all retains original ranking priority") {
            val rows = listOf(Row("c", "contact", "工具1"), Row("a", "app", "工具"))
            val result = windows(order(rows, 4096), 1)
            check(result.all.items.single().id == "a" && result.page("contact").items.single().id == "c")
        }
        return count
    }
}
