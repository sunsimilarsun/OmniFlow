package dev.omniflow.notes

import dev.omniflow.omniflow.content.ContentRejected
import dev.omniflow.omniflow.content.OpenNotePortableReader
import dev.omniflow.omniflow.content.OpenNotePrimaryChain
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.Callable
import java.util.concurrent.Executors

class NoteStoreTest {
    @get:Rule val temporary = TemporaryFolder()
    private val root get() = File(temporary.root, "Notes")
    private var time = 10_000L
    private val store get() = NoteStore(root, clock = { time })
    private val draft = Draft(" 春日 📗 ", "# 读书\n**很喜欢**\n- [ ] 编写笔记\n\n", "阅读，外出, 阅读")
    private fun dir(n: Note) = File(root, (if (n.ref.trashed) "Trash/" else "Fresh/") + n.ref.id)
    private fun file(n: Note, ext: String) = dir(n).listFiles()!!.single { it.extension == ext }

    @Test fun cleanStartIsEmptyAndDoesNotCreateDirectories() {
        assertEquals(Catalog(emptyList(),0),store.catalog())
        assertFalse(root.exists())
    }

    @Test fun savesCanonicalFileAndReopensWithFreshEngine() {
        val n = store.create(draft)
        assertEquals("春日 📗", n.title)
        assertEquals(listOf("阅读","外出"),n.tags)
        assertEquals(draft.body,n.body)
        val raw = file(n,"md").readText()
        val record = OpenNotePortableReader.parse(raw)
        assertEquals(n.ref.id, record.id)
        assertEquals(draft.body,record.body)
        val m = file(n,"json")
        val commit = OpenNotePrimaryChain.decode(OpenNotePrimaryChain.File(m.name,m.readText()))
        assertEquals(n.ref.head,commit.sha256)
        assertEquals(record.bodyHash,commit.record.bodySha256)
        assertEquals(n, NoteStore(root).read(n.ref))
        assertEquals(n.ref, NoteStore(root).catalog().rows.single().ref)
    }

    @Test fun immutableRevisionChainAndStaleEditProtection() {
        val n = store.create(draft)
        val old = file(n,"md")
        val bytes = old.readBytes()
        time -= 1500L
        val m = store.update(n.ref,Draft("新名","变化","生活"))
        assertEquals(n.ref.id,m.ref.id)
        assertNotEquals(n.ref.head,m.ref.head)
        assertEquals(2L,m.revision)
        assertTrue(m.updated>n.updated)
        assertEquals(n.created,m.created)
        assertArrayEquals(bytes,old.readBytes())
        assertThrows(Conflict::class.java) { store.update(n.ref,draft) }
        assertThrows(Conflict::class.java) { store.moveToTrash(n.ref) }
        assertEquals(m,store.read(m.ref))
        assertEquals(4,dir(m).listFiles()!!.size)
    }

    @Test fun unchangedSaveDoesNotIssueNewVersion() {
        val n=store.create(draft)
        assertEquals(n,store.update(n.ref,n.draft()))
        assertEquals(2,dir(n).listFiles()!!.size)
    }

    @Test fun searchTitleTextTagMultipleTermsAndLatinCase() {
        val a=store.create(draft)
        val b=store.create(Draft("旅行","北线 Memory","随笔"))
        assertEquals(a.ref,store.catalog("很喜欢").rows.single().ref)
        assertEquals(a.ref,store.catalog("📗 阅读 编写").rows.single().ref)
        assertEquals(b.ref,store.catalog("MEMORY 随笔").rows.single().ref)
        assertEquals(b.ref,store.catalog("旅行").rows.single().ref)
        assertTrue(store.catalog("旅行 外出").rows.isEmpty())
        assertTrue(store.catalog(".*").rows.isEmpty())
        assertThrows(IllegalArgumentException::class.java) { store.catalog("b".repeat(129)) }
        assertThrows(IllegalArgumentException::class.java) { store.catalog(("x ").repeat(13)) }
    }

    @Test fun searchDoesNotBreakSurrogatesAtSnippetEdge() {
        store.create(Draft("标题","x".repeat(159)+"📗"+"尾部"))
        val s=store.catalog().rows.single().summary
        assertFalse(s.last().isHighSurrogate())
        assertTrue(store.catalog("尾部").rows.single().summary.contains("尾部"))
    }

    @Test fun lowercaseExpansionDoesNotMasqueradeAsADamagedNote() {
        store.create(Draft("异文","İ".repeat(200)+"终点"))
        val result = store.catalog("终点")
        assertEquals(0,result.unreadable)
        assertTrue(result.rows.single().summary.contains("终点"))
    }

    @Test fun trashSurvivesRestartAndRestoresSameMarkdownAndIdentity() {
        val n=store.create(draft)
        val bytes=file(n,"md").readBytes()
        val t=store.moveToTrash(n.ref)
        assertFalse(dir(n).exists())
        assertArrayEquals(bytes,file(t,"md").readBytes())
        val row=NoteStore(root).catalog("春日").rows.single()
        assertTrue(row.inScope(Scope.TRASH))
        assertFalse(row.inScope(Scope.ACTIVE))
        assertThrows(Conflict::class.java) { store.update(t.ref,draft) }
        assertThrows(Conflict::class.java) { store.moveToTrash(n.ref) }
        assertEquals(n,NoteStore(root).restore(row.ref))
        assertThrows(Conflict::class.java) { store.restore(row.ref) }
        assertArrayEquals(bytes,file(n,"md").readBytes())
    }

    @Test fun archiveAndPinRemainIndependentOfTrash() {
        val a=store.create(draft)
        val p=store.change(a.ref,Change.PIN)
        val r=store.change(p.ref,Change.ARCHIVE)
        assertTrue(store.catalog().rows.single().inScope(Scope.ARCHIVED))
        assertFalse(store.catalog().rows.single().inScope(Scope.PINNED))
        val t=store.moveToTrash(r.ref)
        val u=store.restore(t.ref)
        assertTrue(u.pinned && u.archived)
        assertThrows(Conflict::class.java) { store.update(u.ref,draft) }
        val restored=store.change(u.ref,Change.ARCHIVE)
        assertTrue(restored.pinned)
        assertTrue(store.catalog().rows.single().inScope(Scope.PINNED))
        assertTrue(store.catalog().rows.single().inScope(Scope.ACTIVE))
        assertEquals(4L,restored.revision)
    }

    @Test fun noOldDatabaseOrUnrelatedFilesRead() {
        File(temporary.root,"old.db").writeText("旧资料")
        root.mkdirs()
        File(root,"untouched.md").writeText("旧资料")
        assertTrue(store.catalog("旧资料").rows.isEmpty())
        assertEquals("旧资料", File(root,"untouched.md").readText())
    }

    @Test fun rejectsBlanksOversizedAndMalformedInputWithoutPublication() {
        for (d in listOf(Draft(" ", "text"), Draft("标题","  "),Draft("t".repeat(301),"body"),
            Draft("a","x","x".repeat(65)),Draft("标题","\uD800"),Draft("标题","x","a,".repeat(35)))) {
            assertThrows(ContentRejected::class.java) { store.create(d) }
        }
        assertThrows(IllegalArgumentException::class.java) { store.create(Draft("ok","a".repeat(30001))) }
        assertEquals(Catalog(emptyList(),0),store.catalog())
        assertTrue(File(root,"Fresh").listFiles()!!.isEmpty())
    }

    @Test fun corruptBodyRemainsUntouchedDoesNotHideGoodNote() {
        val bad=store.create(draft)
        val good=store.create(Draft("继续","完整资料"))
        val file=file(bad,"md")
        file.appendText("外部改动")
        val before=file.readBytes()
        val result=store.catalog()
        assertEquals(1,result.unreadable)
        assertEquals(good.ref,result.rows.single().ref)
        assertThrows(IllegalArgumentException::class.java) { store.update(bad.ref,draft) }
        assertArrayEquals(before,file.readBytes())
        assertEquals(1,store.catalog("无匹配").unreadable)
    }

    @Test fun brokenMarkerAndUnsafeIdentifiersNeverFallBack() {
        val n=store.create(draft)
        file(n,"json").writeText("{}")
        assertEquals(1,store.catalog().unreadable)
        assertThrows(IllegalArgumentException::class.java) { store.read(NoteRef("../old","",false)) }
        assertThrows(IllegalArgumentException::class.java) { store.moveToTrash(n.ref) }
    }

    @Test fun interruptedPublicationKeepsOldRevisionAndAllowsRetry() {
        val n=store.create(draft)
        val changed=Draft("修改","正文")
        val full=NoteStore(root,publisher=Publisher { from,to ->
            if (to.extension=="json") throw IOException("synthetic failure")
            check(from.renameTo(to))
        })
        assertThrows(IOException::class.java) { full.update(n.ref,changed) }
        assertEquals(n,store.read(n.ref))
        assertEquals(n.ref,store.catalog().rows.single().ref)
        val recovered=store.update(n.ref,changed)
        assertEquals(2L,recovered.revision)
        assertEquals(changed.body,store.read(recovered.ref).body)
    }

    @Test fun failedDeletePublishesNothing() {
        val n=store.create(draft)
        val blocked=NoteStore(root,publisher=Publisher { _,_ -> throw IOException("synthetic full disk") })
        assertThrows(IOException::class.java) { blocked.moveToTrash(n.ref) }
        assertEquals(n, store.read(n.ref))
        assertThrows(IOException::class.java) { blocked.create(draft) }
        assertEquals(1, store.catalog().rows.size)
    }

    @Test fun singleWinnerWhenTwoWindowsSaveAgainstSameRevision() {
        val n=store.create(draft)
        val pool=Executors.newFixedThreadPool(2)
        try {
            val outcomes=pool.invokeAll((1..2).map { i -> Callable {
                try { store.update(n.ref,Draft("窗口 $i","同一份草稿")); "won" }
                catch (_: Conflict) { "conflict" }
            }}).map { it.get() }
            assertEquals(listOf("conflict","won"),outcomes.sorted())
            assertEquals(1,store.catalog().rows.size)
        } finally { pool.shutdownNow() }
    }
}
