package dev.omniflow.omniflow.content

import android.content.ContextWrapper
import io.flutter.plugin.common.BinaryMessenger
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class OpenNotePrimaryChainTest {
    private val id = "550e8400-e29b-41d4-a716-446655440000"
    private val one = "a".repeat(64)
    private val two = "b".repeat(64)

    @Test fun singleNoteAndUpdatesAreRecoverableFromFilesAlone() {
        val first = OpenNotePrimaryChain.next(id, null, one, two)
        val f1 = OpenNotePrimaryChain.File(
            OpenNotePrimaryChain.markerName(first), OpenNotePrimaryChain.encode(first))
        val resolved1 = OpenNotePrimaryChain.resolve(id, listOf(f1))
        assertEquals(1L, resolved1?.record?.noteRevision)
        val second = OpenNotePrimaryChain.next(id, resolved1, two, one)
        val f2 = OpenNotePrimaryChain.File(
            OpenNotePrimaryChain.markerName(second), OpenNotePrimaryChain.encode(second))
        val resolved = OpenNotePrimaryChain.resolve(id, listOf(f2, f1))
        assertEquals(2L, resolved?.record?.generation)
        assertEquals(resolved1?.sha256, resolved?.record?.parentSha256)
    }

    @Test fun orphanAndForkCannotBecomeActivePrimaryNotes() {
        assertNull(OpenNotePrimaryChain.resolve(id, emptyList()))
        val first = OpenNotePrimaryChain.next(id, null, one, two)
        val f1 = OpenNotePrimaryChain.File(
            OpenNotePrimaryChain.markerName(first), OpenNotePrimaryChain.encode(first))
        val altered = first.copy(bodySha256 = one)
        val fork = OpenNotePrimaryChain.File(
            OpenNotePrimaryChain.markerName(altered), OpenNotePrimaryChain.encode(altered))
        assertThrows(IllegalArgumentException::class.java) {
            OpenNotePrimaryChain.resolve(id, listOf(f1, fork))
        }
        assertThrows(IllegalArgumentException::class.java) {
            OpenNotePrimaryChain.resolve(id, listOf(fork.copy(
                content = fork.content + " ")))
        }
    }

    @Test fun nextMustFollowParentAndImmutableSha() {
        val first = OpenNotePrimaryChain.next(id, null, one, two)
        assertThrows(IllegalArgumentException::class.java) {
            OpenNotePrimaryChain.next("not-a-uuid", null, one, two)
        }
        assertThrows(IllegalArgumentException::class.java) {
            OpenNotePrimaryChain.decode(OpenNotePrimaryChain.File(
                "note-$id-primary-g1-incorrect.json",
                OpenNotePrimaryChain.encode(first)))
        }
    }

    @Test fun primarySearchIsLiteralUnicodeAndNeverGuessesPinyin() {
        val terms = PrimaryNoteSearchPolicy.terms("  数学   函数  ")
        assertEquals(listOf("数学", "函数"), terms)
        assertEquals(true, PrimaryNoteSearchPolicy.matches(
            "数学复习", "# 函数单调性\n含导数", listOf("重点"), terms))
        assertEquals(true, PrimaryNoteSearchPolicy.matches(
            "中文笔记", "正文", listOf("KaTeX"), PrimaryNoteSearchPolicy.terms("KATEX")))
        assertEquals(false, PrimaryNoteSearchPolicy.matches(
            "数学复习", "函数", listOf("复习"), PrimaryNoteSearchPolicy.terms("shu xue")))
        assertEquals(false, PrimaryNoteSearchPolicy.matches(
            "无关", "函数", listOf("数学"), PrimaryNoteSearchPolicy.terms("数学 几何")))
        val snippet = PrimaryNoteSearchPolicy.snippet(
            "第一行\n函数单调性\t第二行", PrimaryNoteSearchPolicy.terms("单调性"))
        assertEquals(true, snippet.contains("函数单调性"))
        assertEquals(false, snippet.contains('\n'))
        assertEquals(false, snippet.contains('\t'))
    }

    @Test fun primarySearchRejectsInvalidOrUnboundedQueries() {
        for (text in listOf("", "  ", "a\nb", "x\u0000y", "a".repeat(129),
                List(13) { "term$it" }.joinToString(" "))) {
            assertEquals("PRIMARY_SEARCH_QUERY_INVALID",
                assertThrows(IllegalArgumentException::class.java) {
                    PrimaryNoteSearchPolicy.terms(text)
                }.message)
        }
        val astral = "\uD83D\uDCDA".repeat(128)
        assertEquals(1, PrimaryNoteSearchPolicy.terms(astral).size)
        assertThrows(IllegalArgumentException::class.java) {
            PrimaryNoteSearchPolicy.terms(astral + "\uD83D\uDCDA")
        }
    }

    @Test fun searchSnippetsAreBoundedAndDoNotLeakFullFileBody() {
        val body = "p".repeat(400) + "关键词" + "s".repeat(400)
        val output = PrimaryNoteSearchPolicy.snippet(body,
            PrimaryNoteSearchPolicy.terms("关键词"))
        assertEquals(true, output.contains("关键词"))
        assertEquals(true, output.length <= PrimaryNoteSearchPolicy.MAX_SNIPPET_CHARS)
        assertEquals("", PrimaryNoteSearchPolicy.snippet("", listOf("a")))
    }

    @Test fun allLegacyRoomAndMigrationRpcNamesAreRetiredBeforeIo() {
        val messenger = Proxy.newProxyInstance(BinaryMessenger::class.java.classLoader,
            arrayOf(BinaryMessenger::class.java)) { _, _, _ ->
                throw AssertionError("Lazy bridge must not register a channel")
            } as BinaryMessenger
        val bridge = DocumentsWorkspaceBridge(ContextWrapper(null), messenger, autoRegister = false)
        val worker = DocumentsWorkspaceBridge::class.java.getDeclaredField("worker")
            .apply { isAccessible = true }
        val retired = listOf("get", "list", "search", "create", "update",
                "setFlags", "setNoteArchived", "delete", "linkSource",
                "relate", "receipt") + listOf(
                "groupPrepareFromNote", "groupWriteNoteCandidate",
                "groupReadRestoredNoteCandidate", "inspectStableExportRecovery",
                "captureExternalNoteSnapshot", "inspectExternalNoteSnapshots",
                "publishNote", "stageNoteMigration", "inspectNoteMigration",
                "scanNoteMigrationCandidates", "recoverStagedNoteMigration",
                "attestNoteCandidate", "commitNoteCandidate",
                "listPortableNoteCatalog", "publishCopy")
        try {
            for (method in retired) {
                var failure: String? = null
                bridge.dispatch(MethodCall(method, emptyMap<String, Any>()), object : MethodChannel.Result {
                    override fun success(result: Any?) { throw AssertionError("Retired RPC succeeded: $method") }
                    override fun error(code: String, message: String?, details: Any?) { failure = code }
                    override fun notImplemented() { throw AssertionError("Missing explicit retirement result: $method") }
                })
                assertEquals("Retired RPC: $method", "FEATURE_REMOVED", failure)
                assertNull("Retired RPC must not start an IO worker: $method", worker.get(bridge))
            }
        } finally {
            bridge.close()
        }
    }

}
