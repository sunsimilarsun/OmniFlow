package dev.omniflow.actions

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [24,35])
class LocalBookTest {
    private lateinit var context: Context
    private lateinit var book: LocalBook

    @Before fun start() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(LocalBook.FILE)
        book = LocalBook(context)
    }

    @After fun finish() { book.close(); context.deleteDatabase(LocalBook.FILE) }

    @Test fun saveReopenCopyRenameDeleteRestore() {
        val steps = listOf(Step(Operation.TRIM),Step(Operation.KEEP,"浅滩"),Step(Operation.UNIQUE,enabled=false))
        val original = book.save(Preset("  自然笔记  ",steps))
        book.close()
        book=LocalBook(context)
        assertEquals("自然笔记",book.list().single().preset.name)
        assertEquals(steps,book.lookup(original.id)!!.preset.steps)
        val renamed = book.save(original.preset.copy(name="湿地观察"),original.id,original.version)
        val duplicate = book.save(renamed.preset.copy(name="观察副本"))
        assertEquals(2,book.list().size)
        assertNotEquals(duplicate.id,renamed.id)
        book.remove(duplicate)
        assertNull(book.lookup(duplicate.id))
        val restored=book.save(duplicate.preset)
        assertNotEquals(duplicate.id,restored.id)
        assertEquals(steps,restored.preset.steps)
        assertEquals(emptyList<LogEntry>(),book.history())
    }

    @Test fun duplicateNamesAndStaleRevisionsNeverOverwriteOrDeleteOtherEdits() {
        val a=book.save(Preset("第一份",Presets.tidy.steps))
        val b=book.save(Preset("第二份",Presets.tidy.steps))
        assertThrows(InvalidFlow::class.java) { book.save(b.preset.copy(name=" 第一份 ")) }
        assertThrows(InvalidFlow::class.java) { book.save(b.preset.copy(name="第一份"),b.id,b.version) }
        val newer=book.save(Preset("第一份",Presets.choices[1].steps),a.id,a.version)
        assertThrows(InvalidFlow::class.java) { book.save(a.preset,a.id,a.version) }
        assertThrows(InvalidFlow::class.java) { book.remove(a) }
        assertEquals(newer,book.lookup(a.id))
        assertEquals(b,book.lookup(b.id))
    }

    @Test fun definitionCodecRefusesUnknownTypesAndUnsupportedFields() {
        val raw = listOf(
            "[]", "not-json",
            """[{"type":"unknown","keyword":"","enabled":true}]""",
            """[{"type":"trim","keyword":"","enabled":true,"package":"other"}]""",
            """[{"type":"keep","keyword":42,"enabled":true}]""",
            """[{"type":"trim","keyword":"","enabled":"true"}]""",
            """[{"type":"trim","keyword":"foreign","enabled":true}]"""
        )
        raw.forEach { assertThrows(InvalidFlow::class.java) { StepCodec.decode(it) } }
        assertThrows(InvalidFlow::class.java) { book.save(Preset(" ",Presets.tidy.steps)) }
        assertThrows(InvalidFlow::class.java) { book.save(Preset("坏\n名称",Presets.tidy.steps)) }
        assertThrows(InvalidFlow::class.java) { book.save(Preset("x".repeat(31),Presets.tidy.steps)) }
        assertTrue(book.list().isEmpty())
    }

    @Test fun oneTimeHandoffRecordsDoNotReopenOrAssumeCompletion() {
        val token="same"
        assertTrue(book.record(RecordType.REQUEST,listOf(Operation.KEEP),token))
        book.close()
        book=LocalBook(context)
        assertEquals(RecordType.REQUEST,book.history().single().kind)
        assertFalse(book.record(RecordType.REQUEST,emptyList(),token))
        assertTrue(book.concludeRequest(token,RecordType.CHOOSER))
        assertFalse(book.concludeRequest(token,RecordType.UNAVAILABLE))
        assertEquals(RecordType.CHOOSER,book.history().single().kind)
        assertFalse(book.history().single().kind.title.contains("成功"))
    }

    @Test fun historyIsBoundedAndIndependentFromTemplates() {
        val saved=book.save(Presets.tidy)
        repeat(55) { book.record(RecordType.UNDONE,emptyList(),"id-$it") }
        val log=book.history()
        assertEquals(50,log.size)
        assertEquals("id-54",log.first().id)
        assertEquals("id-5",log.last().id)
        book.clearHistory()
        assertTrue(book.history().isEmpty())
        assertEquals(saved,book.lookup(saved.id))
    }

    @Test fun capacityRejectsANewDefinitionButAllowsAnEdit() {
        repeat(TextFlow.MAX_SAVED) { book.save(Presets.tidy.copy(name="流程$it")) }
        assertThrows(InvalidFlow::class.java) { book.save(Presets.tidy.copy(name="上限")) }
        val old=book.list().first()
        val changed=book.save(Presets.tidy.copy(name="修订"),old.id,old.version)
        assertEquals(old.version+1,changed.version)
        assertEquals(TextFlow.MAX_SAVED,book.list().size)
    }
}
