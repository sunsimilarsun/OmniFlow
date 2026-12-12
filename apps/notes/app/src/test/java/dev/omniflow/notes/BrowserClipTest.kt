package dev.omniflow.notes

import dev.omniflow.omniflow.content.OpenNotePortableReader
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.Callable
import java.util.concurrent.Executors

class BrowserClipTest {
    @get:Rule val temp = TemporaryFolder()
    private val root get() = File(temp.root,"Notes")
    private val store get() = NoteStore(root)
    private val key = "clip_0123abcdefab"
    private val good = """{"schema":"omniflow.clip/v1","id":"clip_0123abcdefab","title":"标题","text":"正文","source":{"label":"示例"}}"""
    private fun parse(json: String): BrowserClip = BrowserClip.read(json.byteInputStream())
    private fun invalid(json: String, issue: ClipIssue = ClipIssue.FORMAT) {
        assertEquals(issue,assertThrows(ClipFailure::class.java) { parse(json) }.reason)
    }
    private fun tree() = if (!root.isDirectory) emptyMap() else root.walkTopDown().filter { it.isFile }.associate {
        it.relativeTo(root).path to Pair(it.lastModified(),it.readBytes().toList())
    }

    @Test fun sampleAndReorderedEscapedValuesRetainOriginalText() {
        val sample = requireNotNull(javaClass.getResourceAsStream("/browser-sample.json"))
            .use { BrowserClip.read(it) }
        assertEquals("山野手记 · 第一缕光",sample.title)
        assertEquals("林间散步 · 合成阅读页",sample.origin.label)
        assertTrue(sample.text.contains("<b>山路</b>"))
        val other = parse("\uFEFF\r\n" + """{"source":{"label":"第\u4e00页"},"text":"\ud83d\udcd7\n\u0022a\u0022","id":"clip_0123abcdefab","schema":"omniflow.clip\/v1","title":"t"}""")
        assertEquals("📗\n\"a\"",other.text)
        assertEquals("第一页",other.origin.label)
        assertEquals(key,other.origin.key)
        assertFalse(root.exists())
    }

    @Test fun exactKeysAndExactStringsOnlyIncludingEscapedDuplicates() {
        for (bad in listOf(
            good.replace("\"id\":","\"id\":null,\"id\":"),
            good.replace("\"id\":","\"\\u0069d\":\"$key\",\"id\":"),
            good.replace("\"source\":","\"extra\":false,\"source\":"),
            good.replace("\"label\":","\"url\":\"x\",\"label\":"),
            good.replace("\"label\":","\"label\":\"y\",\"label\":"),
            good.replace("\"text\":\"正文\",",""),
            good.replace("\"正文\"","3"),good.replace("\"示例\"","null"),
            good.replace("\"标题\"","[\"标题\"]"),
            good.replace("{\"label\":\"示例\"}","\"示例\""),
            good.replace("{\"label\":\"示例\"}","{}"),
            good.replace("\"schema\"","schema"),good.replace('"','\''),
            good.dropLast(1)+",}",good.dropLast(1),good+good,good+"//comment","[]","",
            good.replace("正文","a\nb"),good.replace("正文","\\q"),
            good.replace("标题","\\uD800"),good.replace("示例","\\uDC00"),
            good.replace("标题","\\u１a12"),good.replace("正文","\\u00"),
            "[".repeat(16000)+"]".repeat(16000)
        )) invalid(bad)
        assertFalse(root.exists())
    }

    @Test fun versionIdentifierBlankAndCodePointBoundaries() {
        invalid(good.replace("v1","v2"),ClipIssue.VERSION)
        for (id in listOf("clip_"+ "0".repeat(11),"clip_"+"a".repeat(65),key.uppercase(),
            "clip_0123abcdefaG","clip_0123abcdefa/","clip_0123abcdefab\\n","../$key"))
            invalid(good.replace(key,id),ClipIssue.ID)
        assertEquals(69,parse(good.replace(key,"clip_"+"b".repeat(64))).origin.key.length)
        for ((token,max) in listOf("正文" to 4000,"标题" to 120,"示例" to 120)) {
            for (blank in listOf("", "    ","\\t\\n\\r","\\u00a0\\ufeff"))
                invalid(good.replace(token,blank),ClipIssue.LENGTH)
            parse(good.replace(token,"📗".repeat(max)))
            invalid(good.replace(token,"📗".repeat(max+1)),ClipIssue.LENGTH)
        }
    }

    @Test fun invalidUtf8StrictByteCeilingAndOneByteReads() {
        val binary = good.toByteArray()
        binary[binary.indexOf('v'.code.toByte())] = 0xFF.toByte()
        assertEquals(ClipIssue.ENCODING,
            assertThrows(ClipFailure::class.java) { BrowserClip.read(binary.inputStream()) }.reason)
        val exact = good+" ".repeat(BrowserClip.LIMIT-good.toByteArray().size)
        assertEquals(BrowserClip.LIMIT,exact.toByteArray().size)
        assertEquals(key,parse(exact).origin.key)
        invalid(exact+" ",ClipIssue.SIZE)
        val infinite = object : InputStream() {
            var n = 0
            override fun read(): Int { n++; check(n <= BrowserClip.LIMIT+1); return 32 }
        }
        assertEquals(ClipIssue.SIZE,
            assertThrows(ClipFailure::class.java) { BrowserClip.read(infinite) }.reason)
        assertEquals(32769,infinite.n)
        val tiny = object : ByteArrayInputStream(good.toByteArray()) {
            override fun read(b: ByteArray, off: Int, len: Int) = super.read(b,off,minOf(len,1))
        }
        assertEquals(key,BrowserClip.read(tiny).origin.key)
        assertFalse(root.exists())
    }

    @Test fun importKeepsSourceInPrimaryFileAndNeverConvertsToMarkdown() {
        val raw = "  # 标题\n**文字**\n<img src=\"about:blank\">\r\nhttps://example.invalid\n  "
        val clip = parse(good.replace("\"正文\"",JSONObject.quote(raw))
            .replaceFirst("标题","  手记  ").replace("示例","<em>来源</em>"))
        assertNull(store.original(clip))
        assertFalse(root.exists())
        val n = store.importClip(clip)
        assertEquals("  手记  ",n.title)
        assertEquals(raw,n.body)
        assertEquals(clip.origin,n.origin)
        assertEquals(n,store.original(clip))
        val md = File(root,"Fresh/"+n.ref.id).listFiles()!!.single { it.extension == "md" }
        val portable = OpenNotePortableReader.parse(md.readText())
        assertEquals("plain",portable.bodyFormat)
        assertEquals("<em>来源</em>",portable.metadata["sourceLabel"])
        assertNull(portable.metadata["originUrl"])
        val entry = (portable.metadata["sources"] as List<*>).single() as Map<*,*>
        assertEquals("browser",entry["owner"])
        assertEquals(key,entry["sourceKey"])
        assertEquals(BrowserClip.SCHEMA,entry["sourceRevision"])
        assertNull(entry["originalUrl"])
        assertTrue(store.catalog("标题").rows.single().imported)
    }

    @Test fun repeatedIdAfterRenameArchiveTrashAndRestartNeverRewritesFiles() {
        val original = parse(good)
        val renamed = parse(good.replace("标题","伪装新标题").replace("示例","改动来源").replace("正文","其它字"))
        var n = store.importClip(original)
        fun duplicate() {
            val before = tree()
            assertEquals(n,store.original(renamed))
            val error = assertThrows(AlreadyImported::class.java) { store.importClip(renamed) }
            assertEquals(n,error.original)
            assertEquals(before,tree())
            assertEquals(original.origin,n.origin)
        }
        duplicate()
        n = store.update(n.ref,Draft("已编辑","原始资料的修订版","山野"))
        duplicate()
        n = store.change(n.ref,Change.PIN)
        n = store.change(n.ref,Change.ARCHIVE)
        duplicate()
        n = store.moveToTrash(n.ref)
        duplicate()
        n = store.restore(n.ref)
        duplicate()
        assertEquals("已编辑",store.original(original)!!.title)
        assertEquals(1,store.catalog().rows.size)
        val another = store.importClip(parse(good.replace(key,key+"ab")))
        assertNotEquals(n.ref.id,another.ref.id)
        assertEquals(2,store.catalog().rows.size)
    }

    @Test fun concurrentConfirmationsCreateOnlyOnce() {
        val clip = parse(good)
        val pool=Executors.newFixedThreadPool(2)
        try {
            val results=pool.invokeAll((1..2).map { Callable {
                try { store.importClip(clip); "created" }
                catch (_: AlreadyImported) { "duplicate" }
            }}).map { it.get() }
            assertEquals(listOf("created","duplicate"),results.sorted())
            assertEquals(1,store.catalog().rows.size)
            assertEquals(2,tree().size)
        } finally { pool.shutdownNow() }
    }

    @Test fun failedPublicationMayRetryAndDamagedOriginalCannotBeBypassed() {
        val clip = parse(good)
        val full = NoteStore(root,publisher=Publisher { _,_ -> throw IOException("synthetic failure") })
        assertThrows(IOException::class.java) { full.importClip(clip) }
        assertNull(store.original(clip))
        assertTrue(tree().isEmpty())
        val n = store.importClip(clip)
        File(root,"Fresh/"+n.ref.id).listFiles()!!.single { it.extension=="md" }.appendText("损坏")
        val before = tree()
        assertEquals(ClipIssue.DAMAGED,
            assertThrows(ClipFailure::class.java) { store.importClip(clip) }.reason)
        assertEquals(before,tree())
    }
}
