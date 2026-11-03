package dev.omniflow.omniflow

import java.util.concurrent.CancellationException

internal object SearchRetrievalCases {
    fun runAll(report: (String) -> Unit): Int {
        var count = 0
        fun test(name: String, work: () -> Unit) { work(); count++; report("PASS $name") }
        fun fails(work: () -> Unit) { check(runCatching(work).isFailure) }
        fun score(query: String, vararg fields: String): Int? =
            SearchCandidatePolicy.rank(SearchCandidatePolicy.plan(query), fields.toList(), { null })
        data class Row(val id: String, val name: String, val pkg: String = "example.app", val rank: Int = 5)
        val target = Row("target", "工具 数学")
        val candidates = (0..70).map { Row("item$it", "工具 $it") } + target
        test("joint match precedes former top12 cap") {
            val plan = SearchCandidatePolicy.plan("工具 数学")
            val selected = SearchCandidatePolicy.select(candidates,
                { SearchCandidatePolicy.rank(plan, listOf(it.name, it.pkg), { null }) }, compareBy { it.id }, limit = 12)
            check(selected.items == listOf(target) && selected.matched == 1 && !selected.truncated)
        }
        test("candidate selection reports real post-match truncation") {
            val chosen = SearchCandidatePolicy.select(candidates, { 1 }, compareBy { it.id }, limit = 3)
            check(chosen.items.size == 3 && chosen.matched == 72 && chosen.truncated)
        }
        test("candidate order stable on shuffled input") {
            val a = SearchCandidatePolicy.select(candidates, { 1 }, compareBy { it.id }, 10)
            val b = SearchCandidatePolicy.select(candidates.reversed(), { 1 }, compareBy { it.id }, 10)
            check(a == b)
        }
        test("candidate empty") { check(SearchCandidatePolicy.select(emptyList<Row>(), { 0 }, compareBy { it.id }).matched == 0) }
        test("invalid candidate cap rejected") { fails { SearchCandidatePolicy.select(candidates, { 0 }, compareBy { it.id }, 0) } }
        test("candidate cancellation is propagated") {
            var visited = 0
            val error = runCatching { SearchCandidatePolicy.select(candidates, { 0 }, compareBy { it.id },
                checkCancelled = { if (++visited == 8) throw CancellationException() }) }.exceptionOrNull()
            check(error is CancellationException && visited == 8)
        }
        test("all terms can use independent real fields") { check(score("数学 example", "数学工具", "example.app") != null) }
        test("missing term excludes candidate") { check(score("数学 财务", "数学工具", "example.app") == null) }
        test("quoted phrase cannot cross fields") { check(score("\"数学 工具\"", "数学", "工具") == null) }
        test("quoted phrase within field") { check(score("“数学 工具”", "高阶 数学 工具") != null) }
        test("quoted phrase plus independent term") { check(score("\"数学 工具\" app", "数学 工具", "example.app") != null) }
        test("normalized literals") { check(score("ＡＰＰ 数学", "数学", "example.app") != null) }
        test("equivalent terms queried once") { check(SearchCandidatePolicy.plan("APP app ＡＰＰ").terms == listOf("app")) }
        test("named-source marker not parsed as alias implicitly") {
            check(SearchCandidatePolicy.plan("alias 词语").terms == listOf("alias", "词语"))
        }
        test("malformed quote rejected before candidate read") { fails { SearchCandidatePolicy.plan("\"数学") } }
        test("empty query rejected") { fails { SearchCandidatePolicy.plan(" ") } }
        test("URL cannot become candidate plan") { fails { SearchCandidatePolicy.plan("https://example.com") } }
        test("phonetic verified individually") {
            val plan = SearchCandidatePolicy.plan("wei xin")
            check(SearchCandidatePolicy.rank(plan, listOf("微信"), { if (it in setOf("wei", "xin")) 8 else null }) == 8)
        }
        test("full name fallback allowed for unquoted plan only") {
            check(SearchCandidatePolicy.rank(SearchCandidatePolicy.plan("wei xin"), listOf("微信"), { null }, { 4 }) == 4)
            check(SearchCandidatePolicy.rank(SearchCandidatePolicy.plan("\"wei xin\""), listOf("微信"), { 4 }, { 4 }) == null)
        }
        test("rank callback cannot bypass quoted punctuation") {
            check(SearchCandidatePolicy.rank(SearchCandidatePolicy.plan("\"!!!\" app"), listOf("app"), { 0 }) == null)
        }
        test("cursor budget includes every attempted useful row") {
            val budget = SearchCandidatePolicy.RowBudget(2)
            check(budget.consume() && budget.consume() && !budget.consume() && budget.used == 2 && budget.remaining == 0)
        }
        test("cursor budget never underflows") {
            val budget = SearchCandidatePolicy.RowBudget(1)
            repeat(100) { budget.consume() }; check(budget.used == 1 && budget.remaining == 0)
        }
        test("invalid cursor budget rejected") { fails { SearchCandidatePolicy.RowBudget(0) }; fails { SearchCandidatePolicy.RowBudget(4097) } }
        test("calendar conjunction carries separate bound arguments") {
            val selection = SearchCandidatePolicy.titleSelection("title", listOf("数学", "复习"))
            check(selection.sql == "title LIKE ? ESCAPE '\\' AND title LIKE ? ESCAPE '\\'")
            check(selection.args == listOf("%数学%", "%复习%"))
        }
        test("SQL wildcard and escape are literal") {
            check(SearchCandidatePolicy.titleSelection("title", listOf("50%_\\x")).args == listOf("%50\\%\\_\\\\x%"))
        }
        test("SQL payload never interpolated") {
            val text = "' OR 1=1 --"
            val result = SearchCandidatePolicy.titleSelection("title", listOf(text))
            check(text !in result.sql && result.args == listOf("%$text%"))
        }
        test("SQL column not user supplied") { fails { SearchCandidatePolicy.titleSelection("title;drop", listOf("x")) } }
        test("SQL no empty clauses") { fails { SearchCandidatePolicy.titleSelection("title", emptyList()) }; fails { SearchCandidatePolicy.titleSelection("title", listOf("")) } }
        test("SQL term cap explicit") { fails { SearchCandidatePolicy.titleSelection("title", List(17) { "x" }) } }
        test("legacy hidden preference keeps shortcuts visible") {
            val choice = SearchPersonalPolicy.AppChoice("example.app", "工具", hidden = true)
            check(!SearchPersonalPolicy.visible(choice, "app") && SearchPersonalPolicy.visible(choice, "shortcut"))
        }
        for (kind in listOf("shortcut", "picked_shortcut", "static_shortcut", "configured_shortcut")) {
            test("expanded hide covers $kind") {
                val choice = SearchPersonalPolicy.AppChoice("example.app", "工具", hidden = true, hideShortcuts = true)
                check(!SearchPersonalPolicy.visible(choice, kind))
            }
        }
        test("unready prefs fail closed for all shortcut kinds") {
            check(!SearchPersonalPolicy.visible(null, "app", false))
            check(!SearchPersonalPolicy.visible(null, "shortcut", false))
            check(SearchPersonalPolicy.visible(null, "contact", false))
        }
        test("expanded hide leaves explicit search sources alone") {
            val choice = SearchPersonalPolicy.AppChoice("example.app", "工具", hidden = true, hideShortcuts = true)
            check(SearchPersonalPolicy.visible(choice, "app_search") && SearchPersonalPolicy.visible(choice, "web"))
        }
        test("expanded hide requires app hide") { fails { SearchPersonalPolicy.validate(SearchPersonalPolicy.AppChoice("example.app", "工具", hideShortcuts = true)) } }
        test("expanded hide not mistaken for no-op preference") {
            val choice = SearchPersonalPolicy.AppChoice("example.app", "工具", hidden = true, hideShortcuts = true)
            check(SearchPersonalPolicy.applyChoice(emptyMap(), null, choice)[choice.packageName] == choice)
        }
        test("restoring default removes override") {
            val choice = SearchPersonalPolicy.AppChoice("example.app", "工具", hidden = true, hideShortcuts = true)
            check(SearchPersonalPolicy.applyChoice(mapOf(choice.packageName to choice), choice,
                choice.copy(hidden = false, hideShortcuts = false)).isEmpty())
        }
        test("app schema backwards compatible") { SearchPersonalPolicy.appSchema(1); SearchPersonalPolicy.appSchema(2) }
        test("future wrong or coerced schema rejected") {
            for (version in listOf(null, 0, 3, 2L, 2.0, "2", true)) fails { SearchPersonalPolicy.appSchema(version) }
        }
        test("alias can combine with package field") {
            check(SearchPersonalPolicy.aliasMatches(SearchPersonalPolicy.AppChoice("example.app", "工具", alias = "数学"), "数学 example"))
        }
        test("hidden alias remains absent") {
            check(!SearchPersonalPolicy.aliasMatches(SearchPersonalPolicy.AppChoice("example.app", "工具", alias = "数学", hidden = true), "数学"))
        }
        test("joint phonetic result survives cross-provider ranking") {
            val row = Row("wechat", "微信")
            val ranked = UnifiedSearchRanking.order(listOf(row), "wei xin", { it.id }, { "shortcut" },
                { it.name }, { "系统入口" }, { it.rank }, verifiedTermMatches = setOf(row))
            check(ranked == listOf(row))
        }
        test("verified shortcut cannot bypass phrase gate") {
            val row = Row("wechat", "微信")
            check(UnifiedSearchRanking.order(listOf(row), "\"wei xin\"", { it.id }, { "shortcut" },
                { it.name }, { "系统入口" }, { it.rank }, verifiedTermMatches = setOf(row)).isEmpty())
        }
        test("unverified multi term phonetic stays rejected") {
            val row = Row("wechat", "微信")
            check(UnifiedSearchRanking.order(listOf(row), "wei xin", { it.id }, { "shortcut" },
                { it.name }, { "系统入口" }, { it.rank }).isEmpty())
        }
        test("truncation is not empty-state label") {
            check(SearchQueryBatchPolicy.problem("日程", "truncated")!!.contains("上限"))
        }
        return count
    }
}
