package dev.omniflow.omniflow

import dev.omniflow.omniflow.content.ContentContract
import dev.omniflow.omniflow.content.ContentRejected
import dev.omniflow.omniflow.content.CoreTextPolicy

/** Pure Kotlin contract checks without Android/Flutter. */
internal object CoreTextPolicyChecks {
    fun runAll(): Int {
        var count = 0
        fun expect(value: Boolean) {
            check(value)
            count++
        }
        expect(CoreTextPolicy.MAX_SHARE_BYTES == ContentContract.MAX_BODY_BYTES)
        expect(CoreTextPolicy.sha256("abc") ==
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")
        for (raw in listOf("", "中文测试", "emoji 🌙", "a\nb", "\u0000")) {
            expect(CoreTextPolicy.sha256(raw) == ContentContract.sha256(raw))
        }
        val uuid = "A728B4ED-B1A3-4985-913A-6731B252BA11"
        expect(CoreTextPolicy.uuid(uuid) == ContentContract.uuid(uuid))
        expect(CoreTextPolicy.uuid(uuid) == uuid.lowercase())
        expect(runCatching { CoreTextPolicy.uuid("abc") }.isFailure)
        expect(runCatching { ContentContract.uuid("abc") }
            .exceptionOrNull() is ContentRejected)
        for (invalid in listOf("\uD800", "\uDC00", "ok\uD800last")) {
            expect(runCatching { CoreTextPolicy.requireUnicode(invalid) }.isFailure)
            expect(runCatching { ContentContract.requireUnicode(invalid) }
                .exceptionOrNull() is ContentRejected)
            expect(runCatching { CoreTextPolicy.sha256(invalid) }.isFailure)
        }
        expect(runCatching { CoreTextPolicy.requireUnicode("\uD83C\uDF19") }.isSuccess)
        return count
    }
}
