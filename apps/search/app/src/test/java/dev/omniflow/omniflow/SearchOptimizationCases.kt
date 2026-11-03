package dev.omniflow.omniflow

import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.IOException

/** Actual JVM production-code tests; Android/system behavior is intentionally not simulated as proof. */
internal object SearchOptimizationCases {
    private fun equal(expected: Any?, actual: Any?) { check(expected == actual) { "expected=$expected actual=$actual" } }
    private fun rejects(action: () -> Unit) { check(runCatching(action).isFailure) { "Expected rejection" } }
    private fun await(latch: CountDownLatch) { check(latch.await(3, TimeUnit.SECONDS)) { "Timed out waiting for deterministic fixture" } }
    fun runAll(report: (String) -> Unit = {}): Int {
        val cases = mutableListOf<Pair<String, () -> Unit>>()
        fun case(name: String, run: () -> Unit) { cases += name to run }
        fun variants(value: String) = SearchQueryBatchPolicy.variants(SearchQueryParser.parse(value))
        case("batch.case_nfkc_dedup") { equal(listOf("foo"), variants("ＦＯＯ foo FOO")) }
        case("batch.whitespace_phrase") { equal(listOf("foo bar"), variants("\"foo   bar\"")) }
        case("batch.keep_all_distinct") { equal(16, variants((1..16).joinToString(" "){ "term$it" }).size) }
        case("batch.keep_order") { equal(listOf("b", "a", "c"), variants("B a C")) }
        case("batch.phrase_boundary") { equal(listOf("foo bar", "baz"), variants("\"foo bar\" baz")) }
        case("batch.url_not_local") { equal(emptyList<String>(), variants("https://example.invalid/")) }
        case("batch.empty_not_local") { equal(emptyList<String>(), variants("")) }
        case("batch.source_selection_not_local") { equal(emptyList<String>(), SearchQueryBatchPolicy.variants(SearchQueryParser.parse("g",mapOf("g" to "1")))) }
        case("batch.formula_not_text") { equal(emptyList<String>(), SearchQueryBatchPolicy.variants(SearchQueryParser.parse("2+3",looksLikeFormula={true}))) }
        case("batch.invalid_quote_not_local") { equal(emptyList<String>(), variants("\"bad")) }
        case("batch.empty_quote_error") { check(SearchQueryParser.parse("\"\"").error != null) }
        case("batch.empty_chinese_phrase_error") { check(SearchQueryParser.parse("“　”").error != null) }
        case("batch.empty_mixed_phrase_error") { check(SearchQueryParser.parse("hello \"\" world").error != null) }
        case("batch.raw_text_preserved") { equal("ＦＯＯ foo", SearchQueryParser.parse("ＦＯＯ foo").text) }
        case("batch.failure_isolated") {
            val r=SearchQueryBatchPolicy.collect(listOf("first", "bad", "last"), {}) { if(it=="bad") error("provider"); it }
            equal(listOf("first","last"),r.values); equal(1,r.failures)
        }
        case("batch.all_failed_counted") {
            val r=SearchQueryBatchPolicy.collect(listOf("a","b"), {}) { error("failed") }
            equal(2,r.failures); check(r.values.isEmpty())
        }
        case("batch.empty_no_query") { val r=SearchQueryBatchPolicy.collect(emptyList<String>(),{}) { error("not called") }; equal(0,r.failures) }
        case("batch.cancellation_during_read") {
            var calls=0
            val failure=runCatching { SearchQueryBatchPolicy.collect(listOf("a","b"),{}) { calls++; throw CancellationException() } }.exceptionOrNull()
            check(failure is CancellationException); equal(1,calls)
        }
        case("batch.platform_cancellation_propagates") {
            class PlatformCancellation: RuntimeException()
            val failure=runCatching { SearchQueryBatchPolicy.collect(listOf("a"),{}, {it is PlatformCancellation}) { throw PlatformCancellation() } }.exceptionOrNull()
            check(failure is PlatformCancellation)
        }
        case("batch.cancel_check_after_failed_read") {
            var cancelled=false;var calls=0
            val failure=runCatching { SearchQueryBatchPolicy.collect(listOf("a","b"),{if(cancelled) throw CancellationException()}) { calls++;cancelled=true;error("failed") } }.exceptionOrNull()
            check(failure is CancellationException);equal(1,calls)
        }
        case("batch.interruption_propagates") {
            try {
                val failure=runCatching { SearchQueryBatchPolicy.collect(listOf("a"),{}) { throw InterruptedException() } }.exceptionOrNull()
                check(failure is InterruptedException && Thread.currentThread().isInterrupted)
            } finally { Thread.interrupted() }
        }
        case("batch.errors_not_caught_as_success") {
            val failure=runCatching { SearchQueryBatchPolicy.collect(listOf("a"),{}) { throw AssertionError("fatal") } }.exceptionOrNull()
            check(failure is AssertionError)
        }
        case("status.later_failure_not_lost") { equal("query_failed",SearchQueryBatchPolicy.mergeStatus(listOf("available","query_failed"))) }
        case("status.revoke_wins") { equal("permission_denied",SearchQueryBatchPolicy.mergeStatus(listOf("available","permission_denied","query_failed"))) }
        case("status.short_and_available") { equal("available",SearchQueryBatchPolicy.mergeStatus(listOf("short_query","available"))) }
        case("status.no_queries_not_denial") { equal("not_searched",SearchQueryBatchPolicy.mergeStatus(emptyList())) }
        case("status.unknown_preserved") { equal("provider_crashed",SearchQueryBatchPolicy.mergeStatus(listOf("available","provider_crashed"))) }
        case("status.empty_success") { equal("empty",SearchQueryBatchPolicy.mergeStatus(listOf("empty","disabled"))) }
        case("status.null_no_error_message") { equal(null,SearchQueryBatchPolicy.problem("X",null)) }
        case("status.failure_has_message") { check(SearchQueryBatchPolicy.problem("X","query_failed")?.contains("X") == true) }
        case("value.string_no_coercion") { rejects { SearchValuePolicy.text(123,"ID",12) } }
        case("value.boolean_no_coercion") { rejects { SearchValuePolicy.text(true,"ID",12) } }
        case("value.blank_rejected") { rejects { SearchValuePolicy.text(" ","ID",12) } }
        case("value.empty_alias_allowed") { equal("",SearchValuePolicy.text("","alias",80,true)) }
        case("value.control_rejected") { rejects { SearchValuePolicy.text("a\nb","ID",12) } }
        case("value.length_rejected") { rejects { SearchValuePolicy.text("abcd","ID",3) } }
        case("value.int") { equal(20L,SearchValuePolicy.nonNegativeLong(20,"version")) }
        case("value.long") { equal(Long.MAX_VALUE,SearchValuePolicy.nonNegativeLong(Long.MAX_VALUE,"epoch")) }
        case("value.double_rejected") { rejects { SearchValuePolicy.nonNegativeLong(1.0,"version") } }
        case("value.decimal_rejected") { rejects { SearchValuePolicy.nonNegativeLong(1.9,"version") } }
        case("value.numeric_text_rejected") { rejects { SearchValuePolicy.nonNegativeLong("1","version") } }
        case("value.negative_rejected") { rejects { SearchValuePolicy.nonNegativeLong(-1,"epoch") } }
        case("value.version_one") { SearchValuePolicy.versionOne(1); SearchValuePolicy.versionOne(1L) }
        case("value.version_unknown_rejected") { rejects { SearchValuePolicy.versionOne(2) } }
        case("value.short_uuid_rejected") { rejects { SearchValuePolicy.uuid("1-1-1-1-1") } }
        case("value.uuid_roundtrip") { val id="00000001-0001-0001-0001-000000000001";equal(id,SearchValuePolicy.uuid(id)) }
        case("pin.prevent_receipt_orphan") { rejects { SearchPinPolicy.requireRemovable(true) };SearchPinPolicy.requireRemovable(false) }
        case("pin.exact_confirmation") { SearchPinPolicy.requireExactReceipt(setOf("a","b"),setOf("b","a")) }
        case("pin.unexpected_pin_rejected") { rejects { SearchPinPolicy.requireExactReceipt(setOf("a"),setOf("a","other")) } }
        case("pin.missing_sibling_rejected") { rejects { SearchPinPolicy.requireExactReceipt(setOf("a","b"),setOf("a")) } }
        case("rank.whitespace_phrase_consistent") {
            equal(listOf("foo   bar"), UnifiedSearchRanking.order(listOf("foo   bar"),"\"foo bar\"",{it},{"app"},{it},{""},{100}))
        }
        case("load.cancel_marks_current_false") {
            val runner=SearchLoadCoordinator("fixture-cancel");val started=CountDownLatch(1);val done=CountDownLatch(1)
            val currentAfter=AtomicBoolean(true)
            try {
                check(runner.submit { current -> started.countDown(); try { Thread.sleep(5000) } catch(_:InterruptedException) {}
                    currentAfter.set(current());done.countDown() })
                await(started);runner.cancel();await(done);check(!currentAfter.get())
            } finally { runner.close() }
        }
        case("load.latest_queue_only") {
            val runner=SearchLoadCoordinator("fixture-latest");val first=CountDownLatch(1);val release=CountDownLatch(1);val last=CountDownLatch(1)
            val stale=AtomicInteger();val threads=java.util.Collections.synchronizedSet(mutableSetOf<Long>())
            try {
                check(runner.submit { current -> threads.add(Thread.currentThread().id);first.countDown()
                    while(release.count > 0) { try { release.await(20,TimeUnit.MILLISECONDS) } catch(_:InterruptedException) {} }
                    check(!current()) })
                await(first)
                repeat(30) { check(runner.submit { stale.incrementAndGet() }) }
                check(runner.submit { threads.add(Thread.currentThread().id);last.countDown() })
                release.countDown();await(last);equal(0,stale.get());equal(1,threads.size)
            } finally { release.countDown();runner.close() }
        }
        case("load.close_rejects_new_work") { val runner=SearchLoadCoordinator("fixture-closed");runner.close();check(!runner.submit { error("not called") });runner.close() }
        case("load.failure_does_not_break_next") {
            val runner=SearchLoadCoordinator("fixture-error");val failed=CountDownLatch(1);val done=CountDownLatch(1)
            try { check(runner.submit { failed.countDown();error("fixture") });await(failed);check(runner.submit { done.countDown() });await(done) }
            finally { runner.close() }
        }
        case("root.stderr_failure_not_granted") {
            val process=object:Process() {
                override fun getInputStream()=ByteArrayInputStream("0\n".toByteArray())
                override fun getErrorStream()=object:InputStream(){override fun read():Int=throw IOException("fixture")}
                override fun getOutputStream()=ByteArrayOutputStream()
                override fun exitValue()=0
                override fun waitFor()=0
                override fun destroy() {}
            }
            equal(SearchRootProbe.Status.INVALID_OUTPUT,SearchRootProbe.verify(500){process}.status)
        }
        for((name,run) in cases) { run();report("PASS $name") }
        report("Optimization JVM cases: ${cases.size}/${cases.size} PASS")
        return cases.size
    }
}
