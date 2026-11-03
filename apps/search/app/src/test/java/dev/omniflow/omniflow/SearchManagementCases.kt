package dev.omniflow.omniflow

import java.io.ByteArrayInputStream

internal object SearchManagementCases {
    private data class Row(val id: String, val text: String)
    private data class Hit(val id: String, val kind: String, val title: String, val sub: String, val pkg: String = "", val rank: Int = 0)
    fun runAll(log: (String) -> Unit): Int {
        var count = 0
        fun test(name: String, body: () -> Unit) { body(); count++; log("PASS $name") }
        fun fails(body: () -> Unit) { check(runCatching(body).isFailure) }
        val old = listOf(Row("a", "first"), Row("b", "second"))
        fun plan(incoming: List<Row>, mode: SearchImportPolicy.Mode = SearchImportPolicy.Mode.KEEP_CURRENT, limit: Int = 10) =
            SearchImportPolicy.plan(old, incoming, { it.id }, mode, limit)
        test("merge adds without deleting existing") { check(plan(listOf(Row("c", "new"))).merged == old + Row("c", "new")) }
        test("equal identity and payload is SAME") { check(plan(listOf(old[0])).rows.single().change == SearchImportPolicy.Change.SAME) }
        test("conflict keep current") { check(plan(listOf(Row("a", "change"))).merged == old) }
        test("conflict replace preserves position") { check(plan(listOf(Row("a", "change")), SearchImportPolicy.Mode.REPLACE_CONFLICTS).merged == listOf(Row("a", "change"), old[1])) }
        test("incoming duplicates rejected") { fails { plan(listOf(Row("a", "one"), Row("a", "two"))) } }
        test("local duplicate rejected") { fails { SearchImportPolicy.plan(old + old[0], emptyList(), { it.id }, SearchImportPolicy.Mode.KEEP_CURRENT, 10) } }
        test("blank identity rejected") { fails { plan(listOf(Row("", "bad"))) } }
        test("capacity checked after union") { fails { plan(listOf(Row("c", "three")), limit = 2) } }
        test("empty import is no-op") { check(plan(emptyList()).merged == old) }
        test("preview CAS accepts unchanged") { SearchImportPolicy.requireUnchanged(old, old.toList()) }
        test("preview CAS rejects changed") { fails { SearchImportPolicy.requireUnchanged(old, old.reversed()) } }
        test("valid nested JSON shape") { SearchImportPolicy.checkShape("{\"x\":[{\"a\":1}]}") }
        test("brackets in string do not affect depth") { SearchImportPolicy.checkShape("{\"x\":\"[{}]\"}") }
        test("escaped quote followed by brace stays string") { SearchImportPolicy.checkShape("{\"x\":\"\\\"}a\"}") }
        test("too deep refused before JSONObject") { fails { SearchImportPolicy.checkShape("{\"x\":" + "[".repeat(21) + "0" + "]".repeat(21) + "}") } }
        test("mismatched bracket refused") { fails { SearchImportPolicy.checkShape("{\"x\":[1}}") } }
        test("unterminated string refused") { fails { SearchImportPolicy.checkShape("{\"x\":\"abc}") } }
        test("literal control in string refused") { fails { SearchImportPolicy.checkShape("{\"x\":\"a\nb\"}") } }
        test("BOM not silently accepted") { fails { SearchImportPolicy.checkShape("\ufeff{}") } }
        test("concatenated JSON objects refused") { fails { SearchImportPolicy.checkShape("{} {}") } }
        test("trailing garbage refused") { fails { SearchImportPolicy.checkShape("{} 0 {}") } }
        test("JSON whitespace outside root accepted") { SearchImportPolicy.checkShape(" \n{}\t") }
        test("UTF8 Chinese roundtrip") { check(SearchImportPolicy.readUtf8(ByteArrayInputStream("中文".toByteArray())) == "中文") }
        test("malformed UTF8 refused") { fails { SearchImportPolicy.readUtf8(ByteArrayInputStream(byteArrayOf(0xc3.toByte(), 0x28))) } }
        test("exact byte limit accepted") { check(SearchImportPolicy.readUtf8(ByteArrayInputStream("abc".toByteArray()), 3) == "abc") }
        test("byte limit exceeded refused") { fails { SearchImportPolicy.readUtf8(ByteArrayInputStream("abcd".toByteArray()), 3) } }
        test("zero byte read cannot spin") {
            val source = object : java.io.InputStream() {
                var position = 0
                override fun read(b: ByteArray, off: Int, len: Int): Int = if (position == 3) -1 else 0
                override fun read(): Int = if (position++ < 3) 'a'.code else -1
            }
            check(SearchImportPolicy.readUtf8(source, 3) == "aaa")
        }
        test("read cancellation propagates") {
            Thread.currentThread().interrupt()
            try { fails { SearchImportPolicy.readUtf8(ByteArrayInputStream(byteArrayOf())) } } finally { Thread.interrupted() }
        }
        val local = SearchPinAuditPolicy.Local("system:p/id", "label", "proof")
        val system = SearchPinAuditPolicy.SystemPin(local.key, local.label, "proof", true)
        fun audit(l: SearchPinAuditPolicy.Local? = local, s: SearchPinAuditPolicy.SystemPin? = system) =
            SearchPinAuditPolicy.inspect(listOfNotNull(l), listOfNotNull(s)).single()
        test("consistent pin is matched") { check(audit().state == SearchPinAuditPolicy.State.MATCHED) }
        test("orphan pin can recover") { check(SearchPinAuditPolicy.mayRecover(audit(null))) }
        test("missing receipt can recover") { check(SearchPinAuditPolicy.mayRecover(audit(local.copy(proof = null)))) }
        test("renamed pin can recover") { check(audit(s = system.copy(label = "new")).state == SearchPinAuditPolicy.State.CHANGED) }
        test("signer changed requires recovery") { check(audit(s = system.copy(proof = "other")).state == SearchPinAuditPolicy.State.CHANGED) }
        test("stale receipt can clear only local proof") { check(SearchPinAuditPolicy.mayClearProof(audit(s = null))) }
        test("reference without receipt is not stale") { check(audit(local.copy(proof = null), null).state == SearchPinAuditPolicy.State.UNPINNED) }
        test("disabled pin cannot recover") { check(!SearchPinAuditPolicy.mayRecover(audit(s = system.copy(enabled = false)))) }
        test("duplicate system pin rejected") { fails { SearchPinAuditPolicy.inspect(listOf(local), listOf(system, system)) } }
        test("duplicate local reference rejected") { fails { SearchPinAuditPolicy.inspect(listOf(local, local), listOf(system)) } }
        test("stable ordering") { check(SearchPinAuditPolicy.inspect(listOf(local.copy(key = "z"), local.copy(key = "a")), emptyList()).map { it.key } == listOf("a", "z")) }
        val h = SearchPersonalPolicy.HistoryEntry("x", "existing", 5000)
        test("history import respects capacity without eviction") {
            val full = (0 until 100).map { h.copy(id = "$it", query = "existing $it") }
            check(SearchPersonalPolicy.historyImportAdditions(full, listOf(h.copy(query = "new")), 6000).isEmpty())
        }
        test("history duplicate query preserved") {
            check(SearchPersonalPolicy.historyImportAdditions(listOf(h), listOf(h.copy(id = "other", usedAt = 5500)), 6000).isEmpty())
        }
        test("history filters future and secret") {
            check(SearchPersonalPolicy.historyImportAdditions(emptyList(), listOf(h.copy(usedAt = 10000), h.copy(query = "password abc")), 6000).isEmpty())
        }
        test("history import fills free slots only") {
            val rows = (0 until 99).map { h.copy(id = "$it", query = "existing $it") }
            check(SearchPersonalPolicy.historyImportAdditions(rows, listOf(h.copy(query = "new a"), h.copy(query = "new b")), 6000).size == 1)
        }
        fun ranked(rows: List<Hit>, query: String): List<Hit> {
            val evidence = SearchResultEvidence.contacts(rows, { it.kind }, { it.id }, { it.title }, { it.sub })
            return UnifiedSearchRanking.order(rows, query, { it.id }, { it.kind }, { it.title }, { it.sub }, { it.rank },
                extraSearchFields = { listOf(it.pkg) }, queryEvidence = evidence)
        }
        test("app name plus package combined") {
            val app = Hit("a", "app", "微信", "应用", "com.tencent.mm")
            check(ranked(listOf(app), "微信 com.tencent").single() == app)
        }
        test("quoted phrase cannot cross fields") {
            val app = Hit("a", "app", "hello", "world")
            check(ranked(listOf(app), "\"hello world\"").isEmpty())
        }
        test("contact evidence combined for same identity") {
            val a = Hit("one", "contact", "张三", "联系人 · 1234")
            check(ranked(listOf(a, a.copy(sub = "联系人 · 5678")), "1234 5678").size == 1)
        }
        test("different contacts never merged") {
            val a = Hit("one", "contact", "张三", "联系人 · 1234")
            check(ranked(listOf(a, a.copy(id = "two", sub = "联系人 · 5678")), "1234 5678").isEmpty())
        }
        test("changed observed name prevents evidence union") {
            val a = Hit("one", "contact", "张三", "1234")
            check(ranked(listOf(a, a.copy(title = "李四", sub = "5678")), "1234 5678").isEmpty())
        }
        test("no evidence reuse next query") {
            val a = Hit("one", "contact", "张三", "1234")
            ranked(listOf(a, a.copy(sub = "5678")), "1234 5678")
            check(ranked(listOf(a), "1234 5678").isEmpty())
        }
        test("empty identity omitted") { check(SearchResultEvidence.contacts(listOf(Hit("", "contact", "a", "b")), { it.kind }, { it.id }, { it.title }, { it.sub }).isEmpty()) }
        test("oversized candidate list refused") { fails { SearchResultEvidence.contacts(List(8193) { Hit("a", "contact", "a", "b") }, { it.kind }, { it.id }, { it.title }, { it.sub }) } }
        return count
    }
}
