package dev.omniflow.ai

import org.junit.Assert.*
import org.junit.Test

class PatternTest {
    @Test fun orderedRepeatedAndLiteralValuesAreNotReinterpreted() {
        val pattern = Pattern.parse("写给{{ 姓名 }}\n{{资料}}  {{姓名}}")
        assertEquals(listOf("姓名", "资料"), pattern.names)
        val raw = "  {{姓名}} / \$5 \\n 🐾\n"
        assertEquals("写给Ada\n" + raw + "  Ada",
            pattern.expand(mapOf("姓名" to "Ada", "资料" to raw)))
    }

    @Test fun syntaxAndMissingFieldsGiveActionableErrors() {
        listOf("{{}}", "{{未闭合", "  ", "{{:}}", "{{a/b}}","{{" + "a".repeat(33) + "}}").forEach {
            assertEquals(Document.BODY, assertThrows(Problem::class.java) { Pattern.parse(it) }.field)
        }
        val p = Pattern.parse("{{甲}} {{乙}}")
        assertEquals("乙", assertThrows(Problem::class.java) { p.expand(mapOf("甲" to "1", "乙" to "\t\n")) }.field)
    }

    @Test fun fixedTextAndEscapedBraces() {
        assertEquals("""{"a":{"b":1}}""", Pattern.parse("""{"a":{"b":1}}""").expand(emptyMap()))
        assertEquals("{{literal}} X", Pattern.parse("\\{{literal}} {{x}}").expand(mapOf("x" to "X")))
    }

    @Test fun incompleteDraftDoesNotBecomeAnExecutableTemplate() {
        val draft = Document(Kind.DRAFT, title = "未完成", pattern = "{{半句")
        draft.validateForSave()
        assertThrows(Problem::class.java) { draft.asTemplate().validateForSave() }
        assertThrows(Problem::class.java) { draft.render() }
    }

    @Test fun builtinsAreIndependentSnapshots() {
        assertEquals(4, Presets.templates.size)
        for (t in Presets.templates) {
            t.validateForSave()
            val values = Pattern.parse(t.pattern).names.associateWith { "样例" }
            val a = t.asDraft().copy(inputs = values)
            assertNotEquals(a.id, t.asDraft().id)
            assertEquals(t.id, a.originId)
            assertEquals(t.revision, a.originRevision)
            assertTrue(a.render().contains("样例"))
            assertFalse(a.render().contains("{{"))
            assertTrue(a.asTemplate().inputs.isEmpty())
        }
    }

    @Test fun limitsAreCheckedBeforeAnyTruncation() {
        val twenty = (1..20).joinToString { "{{v$it}}" }
        assertEquals(20, Pattern.parse(twenty).names.size)
        assertThrows(Problem::class.java) { Pattern.parse("$twenty {{v21}}") }
        assertThrows(Problem::class.java) { Pattern.parse("a".repeat(32001)) }
        assertEquals(128000, Pattern.parse("{{x}}{{x}}").expand(mapOf("x" to "a".repeat(64000))).length)
        assertThrows(Problem::class.java) {
            Pattern.parse("{{x}}{{x}}!").expand(mapOf("x" to "a".repeat(64000)))
        }
        assertThrows(Problem::class.java) {
            Document(Kind.DRAFT, title = "草稿", inputs = mapOf("x" to "b".repeat(64001))).validateForSave()
        }
    }

    @Test fun digestAndHistoryCorruptionProtection() {
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", Document.sha256("abc"))
        val bad = Document(Kind.HISTORY, title = "记录", expanded = "abc", digest = "bad", receipt = "d/1")
        assertThrows(Problem::class.java) { bad.validateForSave() }
    }
}
