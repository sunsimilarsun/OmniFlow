package dev.omniflow.omniflow

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.IOException

/** Runs the actual pure production policies. This is NOT an Android runtime or device test. */
internal object SearchCoreCompletionCases {
    private data class Row(val key: String, val title: String, val subtitle: String = "", val kind: String = "app",
                           val rank: Int = 100, val pin: Boolean = false, val alias: String = "")
    private fun order(rows: List<Row>, query: String, full: Set<Row> = emptySet(), limit: Int = 56) =
        UnifiedSearchRanking.order(rows, query, { it.key }, { it.kind }, { it.title }, { it.subtitle },
            { it.rank }, limit, full, { it.pin }, { it.alias })
    private fun equal(expected: Any?, actual: Any?) { check(expected == actual) { "expected=$expected actual=$actual" } }
    private fun rejects(block: () -> Unit) { check(runCatching(block).isFailure) { "Expected rejection" } }
    private class FakeProcess(output: InputStream = ByteArrayInputStream("0\n".toByteArray()),
                              stderr: String = "", private val code: Int = 0,
                              private val running: Boolean = false) : Process() {
        private val out = output
        private val err = ByteArrayInputStream(stderr.toByteArray())
        private val input = ByteArrayOutputStream()
        @Volatile var destroyed = false
        override fun getInputStream() = out
        override fun getErrorStream() = err
        override fun getOutputStream() = input
        override fun waitFor() = code
        override fun exitValue(): Int { if (running && !destroyed) throw IllegalThreadStateException(); return code }
        override fun destroy() { destroyed = true; out.close(); err.close() }
    }
    private fun fake(text: String, code: Int = 0) = FakeProcess(ByteArrayInputStream(text.toByteArray()), code = code)

    fun runAll(report: (String) -> Unit = {}): Int {
        val cases = linkedMapOf<String, () -> Unit>()
        fun case(name: String, test: () -> Unit) { check(cases.put(name, test) == null) }
        case("query.empty") { equal(SearchQueryParser.Kind.EMPTY, SearchQueryParser.parse(" \t").kind) }
        case("query.raw_preserved") { equal("Ｆｏｏ 中文", SearchQueryParser.parse(" Ｆｏｏ 中文 ").text) }
        case("query.nfkc_local") { equal(listOf("Foo", "中文"), SearchQueryParser.parse("Ｆｏｏ 中文").terms) }
        case("query.separators") { equal(listOf("甲", "乙", "丙", "丁", "戊", "己"), SearchQueryParser.parse("甲 乙，丙;丁；戊、己").terms) }
        case("query.quoted_phrase") { val p = SearchQueryParser.parse("\"foo bar\" 中文"); equal(listOf("foo bar", "中文"), p.terms); equal(setOf("foo bar"), p.quotedTerms) }
        case("query.chinese_quotes") { equal(setOf("直线 与 圆"), SearchQueryParser.parse("“直线 与 圆” 题目").quotedTerms) }
        case("query.escape_quotes") { equal(listOf("a\"b"), SearchQueryParser.parse("\"a\\\"b\"").terms) }
        case("query.escape_slash") { equal(listOf("a\\b"), SearchQueryParser.parse("a\\\\b").terms) }
        case("query.apostrophe_literal") { equal(listOf("don't"), SearchQueryParser.parse("don't").terms) }
        case("query.unclosed_reject") { check(SearchQueryParser.parse("\"foo").error != null) }
        case("query.too_many_reject") { check(SearchQueryParser.parse((1..17).joinToString(" ")).error != null) }
        case("query.sixteen_terms") { equal(16, SearchQueryParser.parse((1..16).joinToString(" ")).terms.size) }
        case("query.nul_reject") { check(SearchQueryParser.parse("hello\u0000").error != null) }
        case("query.length_reject") { check(SearchQueryParser.parse("a".repeat(8193)).error != null) }
        case("query.url_not_tokenized") { val p=SearchQueryParser.parse("https://example.org/?q=a,b"); equal(SearchQueryParser.Kind.URL,p.kind); check(p.terms.isEmpty()) }
        case("query.formula_passthrough") { equal(SearchQueryParser.Kind.FORMULA,SearchQueryParser.parse("2+3",looksLikeFormula={true}).kind) }
        case("query.known_alias") { val p=SearchQueryParser.parse("g 图片",mapOf("g" to "google")); equal(SearchQueryParser.Kind.COMMAND,p.kind); equal("google",p.sourceId); equal("图片",p.text) }
        case("query.alias_case") { equal("google",SearchQueryParser.parse("G 图片",mapOf("g" to "google")).sourceId) }
        case("query.alias_collision") { check(SearchQueryParser.parse("g 图片",mapOf("g" to "one","G" to "two")).error != null) }
        case("query.alias_same_target") { equal("one",SearchQueryParser.parse("g 图片",mapOf("g" to "one","G" to "one")).sourceId) }
        case("query.alias_no_payload") { equal(SearchQueryParser.Kind.SOURCE_SELECT,SearchQueryParser.parse("g",mapOf("g" to "google")).kind) }
        case("query.unknown_alias_is_text") { equal(SearchQueryParser.Kind.TEXT,SearchQueryParser.parse("xx 图片").kind) }
        case("query.named_longest") { equal("b",SearchQueryParser.parseNamed("@Google Maps 地点",sequenceOf("Google" to "a","Google Maps" to "b")).sourceId) }
        case("query.named_collision") { equal(null,SearchQueryParser.parseNamed("@百度 图片",sequenceOf("百度" to "a","百度" to "b")).sourceId) }
        case("query.named_boundary") { equal(null,SearchQueryParser.parseNamed("@百度图片",sequenceOf("百度" to "a")).sourceId) }
        case("query.named_empty_id") { equal(null,SearchQueryParser.parseNamed("@百度 图片",sequenceOf("百度" to "")).sourceId) }
        case("query.named_phrase") { equal(setOf("foo bar"),SearchQueryParser.parseNamed("@百度 \"foo bar\"",sequenceOf("百度" to "a")).quotedTerms) }
        case("rank.exact_before_pin") { equal(listOf("exact","prefix"),order(listOf(Row("prefix","bookshop",pin=true),Row("exact","book")),"book").map{it.key}) }
        case("rank.pin_tie") { equal("b",order(listOf(Row("a","foo app"),Row("b","foo app",pin=true)),"foo").first().key) }
        case("rank.alias") { equal("a",order(listOf(Row("a","微信",alias="工作")),"工作").single().key) }
        case("rank.and_across_fields") { equal(1,order(listOf(Row("a","foo","bar")),"foo bar").size) }
        case("rank.and_reject_one_term") { equal(0,order(listOf(Row("a","foo","baz",rank=0)),"foo bar").size) }
        case("rank.literal_phrase") { equal(1,order(listOf(Row("a","foo bar app")),"\"foo bar\"").size) }
        case("rank.phrase_contiguous") { equal(0,order(listOf(Row("a","foo other bar",rank=0)),"\"foo bar\"").size) }
        case("rank.phrase_not_across_fields") { equal(0,order(listOf(Row("a","foo","bar",rank=0)),"\"foo bar\"").size) }
        case("rank.full_pinyin_exception") { val r=Row("a","微信",rank=3); equal(1,order(listOf(r),"wei xin",setOf(r)).size) }
        case("rank.phrase_not_bypassed_by_pinyin") { val r=Row("a","微信",rank=3); equal(0,order(listOf(r),"\"wei xin\"",setOf(r)).size) }
        case("rank.dedupe_identity") { equal(1,order(listOf(Row("a","foo"),Row("a","foo app")),"foo").size) }
        case("rank.blank_identity") { equal(0,order(listOf(Row("","foo")),"foo").size) }
        case("rank.limit") { equal(2,order((1..10).map{Row("$it","foo $it")},"foo",limit=2).size) }
        case("rank.invalid_limit") { rejects{order(emptyList(),"foo",limit=0)} }
        case("rank.invalid_query") { equal(0,order(listOf(Row("a","foo",rank=0)),"\"foo").size) }
        case("rank.stable_identity_order") { equal(listOf("a","b"),order(listOf(Row("b","foo"),Row("a","foo")),"foo").map{it.key}) }
        case("history.normal") { check(SearchPersonalPolicy.canRemember("圆锥曲线 方法")) }
        case("history.empty") { check(!SearchPersonalPolicy.canRemember("  ")) }
        case("history.control") { check(!SearchPersonalPolicy.canRemember("a\nb")) }
        case("history.url") { check(!SearchPersonalPolicy.canRemember("https://example.com")) }
        case("history.email") { check(!SearchPersonalPolicy.canRemember("me@example.com")) }
        case("history.phone") { check(!SearchPersonalPolicy.canRemember("13800138000")) }
        case("history.secret") { check(!SearchPersonalPolicy.canRemember("api_key abcdef")) }
        case("history.sensitive_chinese") { check(!SearchPersonalPolicy.canRemember("验证码 123")) }
        case("history.long_token") { check(!SearchPersonalPolicy.canRemember("Abcd12Efgh34Ijkl56Mnop78")) }
        case("history.wifi") { check(!SearchPersonalPolicy.canRemember("WIFI:S:Network;")) }
        case("history.length") { check(!SearchPersonalPolicy.canRemember("a".repeat(161))) }
        case("history.expire_future") {
            val now=SearchPersonalPolicy.HISTORY_AGE_MS+1000
            val rows=listOf(SearchPersonalPolicy.HistoryEntry("a","old",0), SearchPersonalPolicy.HistoryEntry("b","current",now),SearchPersonalPolicy.HistoryEntry("c","future",now+1))
            equal(listOf("b"),SearchPersonalPolicy.trimHistory(rows,now).map{it.id})
        }
        case("history.nfkc_dedupe") {
            val r=listOf(SearchPersonalPolicy.HistoryEntry("a","Ｆｏｏ",1),SearchPersonalPolicy.HistoryEntry("b","foo",2))
            equal(listOf("b"),SearchPersonalPolicy.trimHistory(r,10).map{it.id})
        }
        case("history.cap") { equal(100,SearchPersonalPolicy.trimHistory((1..120).map{SearchPersonalPolicy.HistoryEntry("$it","item $it",it.toLong())},1000).size) }
        case("history.replace") { val old=SearchPersonalPolicy.HistoryEntry("a","foo",1);val new=SearchPersonalPolicy.HistoryEntry("b","foo",2);equal(listOf(new),SearchPersonalPolicy.appendHistory(listOf(old),new,2)) }
        case("history.disabled_ticket") { check(!SearchPersonalPolicy.acceptHistoryWrite(false,1,1)) }
        case("history.stale_ticket_after_clear") { check(!SearchPersonalPolicy.acceptHistoryWrite(true,2,1)) }
        case("history.current_ticket") { check(SearchPersonalPolicy.acceptHistoryWrite(true,2,2)) }
        case("history.invalid_ticket") { check(!SearchPersonalPolicy.acceptHistoryWrite(true,-1,-1)) }
        val choice=SearchPersonalPolicy.AppChoice("com.example.app","示例","work")
        case("app.valid") { SearchPersonalPolicy.validate(choice) }
        case("app.pin_hide_exclusive") { rejects{SearchPersonalPolicy.validate(choice.copy(pinned=true,hidden=true))} }
        case("app.invalid_package") { rejects{SearchPersonalPolicy.validate(choice.copy(packageName="com.example/evil"))} }
        case("app.invalid_alias") { rejects{SearchPersonalPolicy.validate(choice.copy(alias="x\ny"))} }
        case("app.alias_match") { check(SearchPersonalPolicy.aliasMatches(choice,"work")) }
        case("app.alias_and") { check(SearchPersonalPolicy.aliasMatches(choice.copy(alias="work mobile"),"work mobile")) }
        case("app.alias_hidden") { check(!SearchPersonalPolicy.aliasMatches(choice.copy(hidden=true),"work")) }
        case("app.alias_phrase") { check(!SearchPersonalPolicy.aliasMatches(choice.copy(alias="work then mobile"),"\"work mobile\"")) }
        case("app.cas_reject") { rejects{SearchPersonalPolicy.applyChoice(mapOf(choice.packageName to choice),null,choice.copy(alias="new"))} }
        case("app.cas_preserve_other") {
            val other=choice.copy(packageName="com.example.other")
            val result=SearchPersonalPolicy.applyChoice(mapOf(choice.packageName to choice,other.packageName to other),choice,choice.copy(alias="new"))
            equal(other,result[other.packageName]);equal("new",result[choice.packageName]?.alias)
        }
        case("app.reset") { equal(emptyMap<String,SearchPersonalPolicy.AppChoice>(),SearchPersonalPolicy.applyChoice(mapOf(choice.packageName to choice),choice,choice.copy(alias=""))) }
        case("app.cap") { val map=(1..256).associate { val c=choice.copy(packageName="com.example.p$it");c.packageName to c }; rejects{SearchPersonalPolicy.applyChoice(map,null,choice)} }
        case("pin.add_preserves_siblings") { equal(listOf("a","b","c"),SearchPinPolicy.withTarget(setOf("a","c"),"b")) }
        case("pin.idempotent") { equal(listOf("a","b"),SearchPinPolicy.withTarget(setOf("a","b"),"b")) }
        case("pin.remove_one") { equal(listOf("a","c"),SearchPinPolicy.withoutTarget(setOf("a","b","c"),"b")) }
        case("pin.missing_remove") { equal(listOf("a"),SearchPinPolicy.withoutTarget(setOf("a"),"b")) }
        case("pin.empty_invalid") { rejects{SearchPinPolicy.withTarget(emptySet(),"")} }
        case("pin.large_id_invalid") { rejects{SearchPinPolicy.withTarget(emptySet(),"x".repeat(1025))} }
        case("pin.cap_reject") { rejects{SearchPinPolicy.withTarget((1..2048).map{it.toString()}.toSet(),"new")} }
        case("pin.cap_existing_ok") { equal(2048,SearchPinPolicy.withTarget((1..2048).map{it.toString()}.toSet(),"1").size) }
        case("root.exact_success") { val p=fake("0\n");equal(SearchRootProbe.Status.GRANTED,SearchRootProbe.verify(500){p}.status);check(p.destroyed) }
        case("root.not_root") { equal(SearchRootProbe.Status.NOT_GRANTED,SearchRootProbe.verify(500){fake("2000\n")}.status) }
        case("root.nonzero_exit") { equal(SearchRootProbe.Status.NOT_GRANTED,SearchRootProbe.verify(500){fake("0",1)}.status) }
        case("root.trailing_garbage") { equal(SearchRootProbe.Status.NOT_GRANTED,SearchRootProbe.verify(500){fake("0\njunk")}.status) }
        case("root.partial_first_read") {
            val stream=object:InputStream(){ private val bytes="0\njunk".toByteArray();private var at=0
                override fun read()=if(at<bytes.size) bytes[at++].toInt() else -1
                override fun read(b:ByteArray,off:Int,len:Int):Int {val v=read();if(v<0)return -1;b[off]=v.toByte();return 1}
            }
            equal(SearchRootProbe.Status.NOT_GRANTED,SearchRootProbe.verify(500){FakeProcess(stream)}.status)
        }
        case("root.output_limit") { equal(SearchRootProbe.Status.INVALID_OUTPUT,SearchRootProbe.verify(500){fake("0".repeat(2048))}.status) }
        case("root.stderr_limit") { equal(SearchRootProbe.Status.INVALID_OUTPUT,SearchRootProbe.verify(500){FakeProcess(stderr="x".repeat(2048))}.status) }
        case("root.unavailable") { equal(SearchRootProbe.Status.UNAVAILABLE,SearchRootProbe.verify(500){throw IOException()}.status) }
        case("root.blocked") { equal(SearchRootProbe.Status.BLOCKED,SearchRootProbe.verify(500){throw SecurityException()}.status) }
        case("root.timeout") { val p=FakeProcess(running=true);equal(SearchRootProbe.Status.TIMEOUT,SearchRootProbe.verify(80){p}.status);check(p.destroyed) }
        case("root.cancelled_no_start") {
            var started=false;Thread.currentThread().interrupt()
            try {equal(SearchRootProbe.Status.CANCELLED,SearchRootProbe.verify(500){started=true;fake("0")}.status);check(!started)}finally{Thread.interrupted()}
        }
        case("root.invalid_timeout") { rejects{SearchRootProbe.verify(0){fake("0")}} }
        var count=0
        cases.forEach { (name,test) ->
            try {test();count++;report("PASS $name")}catch(error:Throwable){report("FAIL $name: ${error.message}");throw error}
        }
        report("RESULT $count/${cases.size} PASS — pure JVM policies, not Android/device")
        return count
    }
}
