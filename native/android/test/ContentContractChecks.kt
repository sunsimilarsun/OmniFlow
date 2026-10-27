package dev.omniflow.omniflow.content

import java.util.Base64
import java.util.Locale

/** Same deterministic checks can later be invoked from an Android JVM test wrapper. */
internal object ContentContractChecks {
    private val cases = linkedMapOf<String, () -> Unit>()
    private fun case(name: String, test: () -> Unit) { check(cases.put(name, test) == null) }
    private fun fail(code: String, action: () -> Any?) {
        try { action() } catch (e: ContentRejected) {
            check(e.code == code) { "Expected $code, got ${e.code}" }; check(e.message == code); return
        }
        error("Expected $code")
    }
    private fun same(expected: Any?, actual: Any?) { check(expected == actual) { "Expected $expected, got $actual" } }
    private const val ID = "550e8400-e29b-41d4-a716-446655440000"
    private fun note() = ContentDraft(ContentKind.NOTE, "笔记", "保留原文\n第二行", BodyState.USER_AUTHORED, BodyCoverage.FULL)
    private fun link() = ContentDraft(ContentKind.WEB, "网页", "", BodyState.LINK_ONLY, BodyCoverage.NONE, "https://example.com/a?token=one#tab")
    private fun row() = ContentContract.create(ID, note(), 10L)

    init {
        case("uuid.case_is_normalized") { same(ID, ContentContract.uuid(ID.uppercase(Locale.ROOT))) }
        case("uuid.short_java_uuid_is_rejected") { fail("INVALID_ITEM_ID") { ContentContract.uuid("1-1-1-1-1") } }
        case("uuid.extra_whitespace_is_rejected") { fail("INVALID_ITEM_ID") { ContentContract.uuid(" $ID") } }
        case("text.high_surrogate_rejected") { fail("INVALID_UNICODE") { ContentContract.validate(note().copy(body="\ud800")) } }
        case("text.low_surrogate_rejected") { fail("INVALID_UNICODE") { ContentContract.validate(note().copy(title="\udc00")) } }
        case("text.supplementary_unicode_kept") { same("😀", ContentContract.validate(note().copy(body="😀")).body) }
        case("text.control_rejected") { fail("CONTROL_CHARACTER") { ContentContract.validate(note().copy(body="a\u0000b")) } }
        case("text.line_breaks_and_tabs_preserved") { same(" a\r\n\tb ", ContentContract.validate(note().copy(body=" a\r\n\tb ")).body) }
        case("title.blank_rejected") { fail("EMPTY_TITLE") { ContentContract.validate(note().copy(title="  ")) } }
        case("title.max_300_unicode_codepoints") { same(600, ContentContract.validate(note().copy(title="😀".repeat(300))).title.length) }
        case("title.301_rejected") { fail("TITLE_TOO_LARGE") { ContentContract.validate(note().copy(title="中".repeat(301))) } }
        case("body.utf8_limit_not_character_count") { fail("BODY_TOO_LARGE") { ContentContract.validate(note().copy(body="中".repeat(700000))) } }
        case("body.ascii_exact_limit_accepted") { same(ContentContract.MAX_BODY_BYTES, ContentContract.validate(note().copy(body="a".repeat(ContentContract.MAX_BODY_BYTES))).body.length) }
        case("body.hash_original_not_normalized") { check(ContentContract.sha256("Ａ") != ContentContract.sha256("A")) }
        case("body.sha256_standard_vector") { same("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", ContentContract.sha256("abc")) }
        case("body.link_only_remains_empty") { same("", ContentContract.validate(link()).body) }
        case("body.link_requires_url") { fail("LINK_REQUIRED") { ContentContract.validate(link().copy(originUrl=null)) } }
        case("body.link_cannot_claim_text") { fail("BODY_STATE_MISMATCH") { ContentContract.validate(link().copy(body="摘要")) } }
        case("body.link_cannot_claim_full") { fail("BODY_STATE_MISMATCH") { ContentContract.validate(link().copy(coverage=BodyCoverage.FULL)) } }
        case("body.rss_excerpt_is_explicit") {
            same(BodyCoverage.EXCERPT, ContentContract.validate(link().copy(kind=ContentKind.RSS,
                body="只有摘要",bodyState=BodyState.EXTRACTED,coverage=BodyCoverage.EXCERPT)).coverage)
        }
        case("body.empty_extracted_rejected") { fail("BODY_STATE_MISMATCH") { ContentContract.validate(link().copy(bodyState=BodyState.EXTRACTED,coverage=BodyCoverage.FULL)) } }
        case("body.note_generated_rejected") { fail("KIND_STATE_MISMATCH") { ContentContract.validate(note().copy(bodyState=BodyState.GENERATED)) } }
        case("body.summary_must_be_generated") { fail("KIND_STATE_MISMATCH") { ContentContract.validate(note().copy(kind=ContentKind.AI_SUMMARY)) } }
        case("body.generated_accepted") { same(BodyState.GENERATED, ContentContract.validate(note().copy(kind=ContentKind.AI_SUMMARY,bodyState=BodyState.GENERATED)).bodyState) }
        case("body.web_cannot_claim_authored") { fail("KIND_STATE_MISMATCH") { ContentContract.validate(note().copy(kind=ContentKind.WEB,originUrl="https://example.org")) } }
        case("body.note_coverage_must_be_full") { fail("BODY_STATE_MISMATCH") { ContentContract.validate(note().copy(coverage=BodyCoverage.EXCERPT)) } }
        case("body.unavailable_is_empty") { same(BodyState.UNAVAILABLE, ContentContract.validate(link().copy(bodyState=BodyState.UNAVAILABLE)).bodyState) }
        case("url.normalize_only_origin_and_default_port") { same("https://example.com/A%2fb?q=a%2Fb&x=1#X", ContentContract.canonicalUrl("HTTPS://EXAMPLE.COM:443/A%2fb?q=a%2Fb&x=1#X")) }
        case("url.query_signatures_not_merged") { check(ContentContract.canonicalUrl("https://x.test/a?s=1") != ContentContract.canonicalUrl("https://x.test/a?s=2")) }
        case("url.fragment_not_dropped") { same("https://x.test/#tab", ContentContract.canonicalUrl("https://x.test/#tab")) }
        case("url.raw_encoding_not_decoded") { check(ContentContract.canonicalUrl("https://x.test/%41") != ContentContract.canonicalUrl("https://x.test/A")) }
        case("url.path_dot_segments_not_rewritten") { same("https://x.test/a/../b", ContentContract.canonicalUrl("https://x.test/a/../b")) }
        case("url.empty_path_not_collapsed_with_slash") { check(ContentContract.canonicalUrl("https://x.test") != ContentContract.canonicalUrl("https://x.test/")) }
        case("url.nondefault_port_preserved") { same("https://x.test:08443/a", ContentContract.canonicalUrl("HTTPS://X.TEST:08443/a")) }
        case("url.ipv6_preserved") { same("https://[2001:db8::1]:8443/a", ContentContract.canonicalUrl("https://[2001:DB8::1]:8443/a")) }
        case("url.credentials_rejected") { fail("URL_CREDENTIALS_NOT_ALLOWED") { ContentContract.canonicalUrl("https://user:password@example.com/a") } }
        case("url.javascript_rejected") { fail("UNSUPPORTED_URL_SCHEME") { ContentContract.canonicalUrl("javascript:alert(1)") } }
        case("url.relative_rejected") { fail("UNSUPPORTED_URL_SCHEME") { ContentContract.canonicalUrl("/a") } }
        case("url.invalid_escape_rejected") { fail("INVALID_URL") { ContentContract.canonicalUrl("https://example.com/%zz") } }
        case("url.whitespace_rejected") { fail("INVALID_URL") { ContentContract.canonicalUrl("https://example.com/a b") } }
        case("url.backslash_rejected") { fail("INVALID_URL") { ContentContract.canonicalUrl("https://example.com\\evil") } }
        case("url.port_zero_rejected") { fail("INVALID_URL_PORT") { ContentContract.canonicalUrl("https://example.com:0/a") } }
        case("url.port_range_rejected") { fail("INVALID_URL_PORT") { ContentContract.canonicalUrl("https://example.com:65536/a") } }
        case("url.empty_port_rejected") { fail("INVALID_URL_PORT") { ContentContract.canonicalUrl("https://example.com:/a") } }
        case("url.limit_rejected") { fail("URL_TOO_LARGE") { ContentContract.canonicalUrl("https://example.com/"+"a".repeat(8192)) } }
        case("url.identity_not_network_authorization") { same("http://127.0.0.1/a", ContentContract.canonicalUrl("http://127.0.0.1/a")) }
        case("source.partitioned_by_owner") { check(ContentContract.sourceFingerprint("rss","key") != ContentContract.sourceFingerprint("browser","key")) }
        case("source.explicit_key_not_title_hash") { check(ContentContract.sourceFingerprint("rss","one") != ContentContract.sourceFingerprint("rss","two")) }
        case("source.empty_key_rejected") { fail("INVALID_SOURCE_KEY") { ContentContract.sourceFingerprint("rss","  ") } }
        case("source.owner_rejected") { fail("INVALID_SOURCE_OWNER") { ContentContract.sourceFingerprint("RSS!","key") } }
        case("source.separator_injection_rejected") { fail("INVALID_SOURCE_KEY") { ContentContract.sourceFingerprint("rss","a\u0000b") } }
        case("tags.normalized_unique_preserve_display") { val t=ContentContract.validate(note().copy(tags=listOf("ＡＩ","ai","工作"))).tags; same(2,t.size);same("ＡＩ",t[0].display);same("ai",t[0].normalized) }
        case("tags.unicode_spaces_fold") { same("foo bar", ContentContract.tag("Foo　Bar").normalized) }
        case("tags.empty_rejected") { fail("EMPTY_TAG") { ContentContract.tag(" ") } }
        case("tags.count_bounded_before_dedup") { fail("TOO_MANY_TAGS") { ContentContract.validate(note().copy(tags=List(33){"tag"})) } }
        case("create.revision_and_times") { same(1L,row().revision);same(10L,row().createdAt);same(null,row().readAt) }
        case("create.invalid_time") { fail("INVALID_TIME") { ContentContract.create(ID,note(),-1) } }
        case("edit.cas_conflict") { fail("REVISION_CONFLICT") { ContentContract.edit(row(),2,note(),20) } }
        case("edit.idempotent_noop") { check(ContentContract.edit(row(),1,note(),20) == row()) }
        case("edit.body_changes_revision_not_id") { val r=ContentContract.edit(row(),1,note().copy(body="新正文"),20);same(ID,r.itemId);same(2L,r.revision);same(10L,r.createdAt);same(20L,r.updatedAt) }
        case("edit.clock_rollback_does_not_reverse_time") { same(10L,ContentContract.edit(row(),1,note().copy(body="新"),0).updatedAt) }
        case("edit.exhausted_revision") { fail("REVISION_EXHAUSTED") { ContentContract.edit(row().copy(revision=Long.MAX_VALUE),Long.MAX_VALUE,note().copy(body="新"),20) } }
        case("edit.deleted_rejected") { fail("ITEM_DELETED") { ContentContract.edit(row().copy(deletedAt=15),1,note(),20) } }
        case("flags.favorite_does_not_mark_read") { val r=ContentContract.setFlags(row(),1,20,favorite=true);same(true,r.favorite);same(null,r.readAt) }
        case("flags.read_does_not_clear_favorite") { val r=ContentContract.setFlags(row().copy(favorite=true),1,20,read=true);same(true,r.favorite);same(20L,r.readAt) }
        case("flags.repeated_read_keeps_timestamp") { val r=ContentContract.setFlags(row(),1,20,read=true);same(r,ContentContract.setFlags(r,2,30,read=true)) }
        case("flags.unread_independent") { val r=ContentContract.setFlags(row().copy(readAt=10,favorite=true),1,20,read=false);same(null,r.readAt);same(true,r.favorite) }
        case("flags.inbox_is_independent") {
            val changed=ContentContract.setFlags(row(),1,20,inboxPending=true)
            same(true,changed.inboxPending);same(false,changed.favorite);same(null,changed.readAt)
        }
        case("flags.complete_inbox_preserves_read_and_favorite") {
            val old=row().copy(readAt=15L,favorite=true,inboxPending=true)
            val changed=ContentContract.setFlags(old,1,20,inboxPending=false)
            same(false,changed.inboxPending);same(15L,changed.readAt);same(true,changed.favorite)
            same(2L,changed.revision)
        }
        case("flags.unchanged_inbox_is_noop") {
            val old=row().copy(inboxPending=true)
            same(old,ContentContract.setFlags(old,1,20,inboxPending=true))
        }
        case("flags.bad_record_rejected") { fail("INVALID_RECORD") { ContentContract.setFlags(row().copy(updatedAt=9),1,20) } }
        case("codec.han_index_and_query") { same(setOf("c4e2d","c6587","b4e2dz6587"),CjkTokenCodec.index("中文").split(' ').toSet());same("\"b4e2dz6587\"",CjkTokenCodec.query("中文").matchArgument) }
        case("codec.single_han") { same("\"c4e2d\"",CjkTokenCodec.query("中").matchArgument) }
        case("codec.latin_full_token") { same("w666c7574746572",CjkTokenCodec.index("Flutter"));same("\"w666c7574746572\"",CjkTokenCodec.query("FLUTTER").matchArgument) }
        case("codec.nfkc_digits") { same(CjkTokenCodec.index("API123"),CjkTokenCodec.index("ＡＰＩ１２３")) }
        case("codec.not_simplified_conversion") { check(CjkTokenCodec.index("汉")!=CjkTokenCodec.index("漢")) }
        case("codec.punctuation_separates_runs") { same(setOf("c4e2d","c6587"),CjkTokenCodec.index("中，文").split(' ').toSet()) }
        case("codec.supplementary_han") { same("c20000",CjkTokenCodec.index("𠀀")) }
        case("codec.emoji_only_query_unavailable") { fail("QUERY_NO_TERMS") { CjkTokenCodec.query("😀") } }
        case("codec.blank_query_unavailable") { fail("QUERY_NO_TERMS") { CjkTokenCodec.query("   ") } }
        case("codec.query_bound") { fail("QUERY_TOO_LARGE") { CjkTokenCodec.query("中".repeat(129)) } }
        case("codec.unpaired_surrogate") { fail("INVALID_UNICODE") { CjkTokenCodec.index("\ud800") } }
        case("codec.match_never_contains_raw_operators") { val q=CjkTokenCodec.query("%_'\" OR");same("\"w6f72\"",q.matchArgument) }
        case("codec.phrase_postfilter_rejects_unordered_pairs") { check(!CjkTokenCodec.verifies(CjkTokenCodec.query("中国人"),listOf("国人和中国"))) }
        case("codec.phrase_postfilter_accepts_contiguous") { check(CjkTokenCodec.verifies(CjkTokenCodec.query("中国人"),listOf("一位中国人"))) }
        case("codec.phrase_not_joined_across_fields") { check(!CjkTokenCodec.verifies(CjkTokenCodec.query("中国人"),listOf("中国","国人"))) }
        case("codec.whitespace_terms_can_match_separate_fields") { check(CjkTokenCodec.verifies(CjkTokenCodec.query("中文 Flutter"),listOf("中文文章","Flutter正文"))) }
        case("codec.version_mismatch_not_silent") { fail("TOKENIZER_VERSION_MISMATCH") { CjkTokenCodec.verifies(CjkTokenCodec.query("中").copy(version=2),listOf("中")) } }
        case("codec.empty_fragments_rejected") { fail("INVALID_QUERY") { CjkTokenCodec.verifies(CjkTokenCodec.Query(1,"",emptyList()),listOf("内容")) } }
        case("codec.huge_word_fails_not_silent_truncation") { fail("INDEX_TOO_LARGE") { CjkTokenCodec.index("a".repeat(CjkTokenCodec.MAX_WORD_UTF8_BYTES+1)) } }
        case("codec.repeated_han_index_is_bounded") { same(2,CjkTokenCodec.index("中".repeat(100000)).split(' ').size) }
        case("codec.turkish_locale_does_not_change_tokens") {
            val old=Locale.getDefault();try {Locale.setDefault(Locale.forLanguageTag("tr-TR"));same("w69",CjkTokenCodec.index("I"))}finally{Locale.setDefault(old)}
        }
        case("codec.generated_terms_are_ascii") { check(CjkTokenCodec.index("中文 Test １２３ 𠀀 café").split(' ').all { Regex("[a-z0-9]+").matches(it) }) }
    }
    fun runAll() {
        for ((name,test) in cases) { try {test();println("PASS $name")}catch(e:Throwable){throw AssertionError("FAILED $name",e)} }
        println("CONTENT_CONTRACT_PASS ${cases.size}")
    }
    fun vectors() {
        val inputs=listOf("中文", "中国人", "国人和中国", "Flutter Android", "ＡＰＩ１２３", "中，文", "𠀀研究", "café", "内容 ' OR 1", "保留原文\n第二行", "中文 Flutter")
        fun b64(s:String)=Base64.getEncoder().encodeToString(s.toByteArray(Charsets.UTF_8))
        for (s in inputs) println("VECTOR\t${b64(s)}\t${b64(CjkTokenCodec.index(s))}\t${b64(CjkTokenCodec.query(s).matchArgument)}")
    }
}
fun main() { ContentContractChecks.runAll(); ContentContractChecks.vectors() }
