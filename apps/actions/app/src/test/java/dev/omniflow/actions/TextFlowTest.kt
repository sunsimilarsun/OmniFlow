package dev.omniflow.actions

import org.junit.Assert.*
import org.junit.Test

class TextFlowTest {
    private fun transform(raw: String, vararg choices: Operation) =
        TextFlow.run(raw, choices.map { Step(it) }).result

    @Test fun trimsWhitespaceNormalisesLineBreaksAndKeepsChineseAndEmoji() {
        val input = "  白鹭 🦢\r\n　\r\n 白鹭 🦢\t\r\n  芦苇  "
        assertEquals("白鹭 🦢\n芦苇",TextFlow.run(input,Presets.tidy.steps).result)
        assertEquals("  白鹭 🦢\r\n　\r\n 白鹭 🦢\t\r\n  芦苇  ", input)
    }

    @Test fun orderAndDisabledStepsChangeOnlyWhatWasSelected() {
        val input = "  A \nA\nA  \na"
        assertEquals("A\na",transform(input,Operation.TRIM,Operation.UNIQUE))
        assertEquals("A\nA\nA\na",transform(input,Operation.UNIQUE,Operation.TRIM))
        val output = TextFlow.run(input,listOf(Step(Operation.UNIQUE,enabled=false),Step(Operation.TRIM)))
        assertEquals("A\nA\nA\na",output.result)
        assertEquals(listOf(2),output.stages.map { it.ordinal })
        assertTrue(output.stages.single().changed)
    }

    @Test fun compactIsHorizontalAndListMarksRequireAnUnambiguousMarker() {
        assertEquals("a b\nc d",transform("a\t  b\nc　 d",Operation.COMPACT))
        assertEquals("苹果\n梨\n桃\n12.5\n-3°C\n鱼",transform(
            "  - [ ] 苹果\n2. 梨\n3、桃\n12.5\n-3°C\n☑ 鱼",Operation.LIST_MARKS))
    }

    @Test fun extractsUsableWebLinksWithoutOpeningAnyResource() {
        val raw = "详见https://example.org/a(b)； (http://example.org/a?q=2&v=3)。\n" +
            "https://example.org/a(b)。\n" +
            "ftp://example.org/end https://a:b@example.org/ https://bad:99999/x"
        assertEquals("https://example.org/a(b)\nhttp://example.org/a?q=2&v=3",
            transform(raw,Operation.LINKS,Operation.UNIQUE))
    }

    @Test fun emailExtractionPreservesCaseAvoidsMalformedFragments() {
        val raw = "甲<bird+news@example.org>，B@Wetland.test，B@Wetland.test。 a..b@ex.org x@y x@-bad.test"
        assertEquals("bird+news@example.org\nB@Wetland.test",transform(raw,Operation.EMAILS,Operation.UNIQUE))
    }

    @Test fun keywordIsLiteralAndNotAUserPattern() {
        val result = TextFlow.run("前缀.*X\n普通文字\n.*x",listOf(Step(Operation.KEEP,".*x")))
        assertEquals("前缀.*X\n.*x",result.result)
    }

    @Test fun noMatchOrAnEmptyIntermediateResultRefusesEntireFlow() {
        val session=Workspace()
        session.replaceInput("  没有链接   ")
        session.setSteps(listOf(Step(Operation.TRIM),Step(Operation.LINKS)))
        val failure=assertThrows(InvalidFlow::class.java) { session.preview() }
        assertTrue(failure.reason.contains("第 2 步"))
        assertEquals("  没有链接   ",session.editor.raw)
        assertNull(session.review)
        assertThrows(InvalidFlow::class.java) { transform("- [ ] ",Operation.LIST_MARKS) }
    }

    @Test fun boundariesAndUnsupportedParametersAreRejectedWithoutTruncating() {
        assertTrue(transform("x".repeat(16000),Operation.TRIM).length == 16000)
        val invalid = listOf("","  \r\n","a\u0000b","a".repeat(16001))
        invalid.forEach { value -> assertThrows(InvalidFlow::class.java) { transform(value,Operation.TRIM) } }
        listOf(
            emptyList(), List(9) { Step(Operation.TRIM) }, listOf(Step(Operation.COMPACT,enabled=false)),
            listOf(Step(Operation.KEEP,"  ")),listOf(Step(Operation.KEEP,"x".repeat(65))),
            listOf(Step(Operation.KEEP,"a\nb")),listOf(Step(Operation.LINKS,"not-supported"))
        ).forEach { steps -> assertThrows(InvalidFlow::class.java) { TextFlow.run("ok",steps) } }
        assertNull(Operation.fromKey("unknown"))
    }

    @Test fun largeUnmatchedValuesAndPunctuationStayBounded() {
        assertThrows(InvalidFlow::class.java) { transform("a".repeat(16000),Operation.EMAILS) }
        assertEquals("https://example.org",transform("https://example.org"+")".repeat(14000),Operation.LINKS))
        assertEquals("alpha",transform(("alpha\n".repeat(2500)).trimEnd(),Operation.UNIQUE))
    }

    @Test fun previewCancelApplyUndoRedoAndNewEdit() {
        val session = Workspace()
        val raw = "  A  \n\nA\n  B"
        session.replaceInput(raw)
        val original = session.editor
        val stale = session.preview()
        assertEquals(original,session.editor)
        session.cancel()
        assertFalse(session.apply(stale))
        val preview = session.preview()
        assertTrue(session.apply(preview))
        assertEquals("A\nB",session.editor.raw)
        assertFalse(session.apply(preview))
        assertTrue(session.undo())
        assertEquals(original,session.editor)
        assertTrue(session.redo())
        assertEquals("A\nB",session.editor.raw)
        session.undo()
        session.type("new")
        assertFalse(session.redo())
    }

    @Test fun changingTheTextOrRecipeInvalidatesOldReviewEvenAfterUndo() {
        val session=Workspace()
        session.replaceInput("  one ")
        val first = session.preview()
        val one = session.requestShare(first)!!
        session.setSteps(listOf(Step(Operation.NON_EMPTY)))
        session.undo()
        assertNull(session.consumeShare(one))
        assertFalse(session.apply(first))
        val second = session.preview()
        val two = session.requestShare(second)!!
        session.type("  two ")
        assertFalse(session.apply(second))
        assertNull(session.consumeShare(two))
    }

    @Test fun sharingRequiresAFreshOneUseApproval() {
        val session=Workspace()
        session.replaceInput("  hello  ")
        val review=session.preview()
        val first=session.requestShare(review)!!
        val second=session.requestShare(review)!!
        session.discardApproval(first)
        assertNull(session.consumeShare(first))
        assertEquals("hello",session.consumeShare(second))
        assertNull(session.consumeShare(second))
        val third=session.requestShare(review)!!
        session.cancel()
        assertNull(session.consumeShare(third))
        assertNull(session.requestShare(review))
    }

    @Test fun editingUndoGroupsTypingAndKeepsOnlyTwentySnapshots() {
        val session=Workspace()
        session.type("w")
        session.type("we")
        session.type("wetland")
        assertTrue(session.undo())
        assertEquals("",session.editor.raw)
        repeat(30) { session.replaceInput("文字 $it") }
        var steps=0
        while (session.undo()) steps++
        assertEquals(20,steps)
        assertEquals("文字 9",session.editor.raw)
    }

    @Test fun loadingARecipeIsUndoableAndDoesNotReplaceTheText() {
        val session=Workspace()
        session.replaceInput("网址 https://example.org")
        val before=session.editor
        session.load(Presets.choices[1])
        assertEquals(before.raw,session.editor.raw)
        assertEquals("https://example.org",session.preview().output.result)
        assertTrue(session.undo())
        assertEquals(before,session.editor)
    }

    @Test fun unchangedPreviewCannotBeReportedAsAReplacement() {
        val session=Workspace()
        session.replaceInput("不需要改动")
        val review=session.preview()
        assertFalse(session.apply(review))
        assertEquals("不需要改动",session.editor.raw)
    }
}
