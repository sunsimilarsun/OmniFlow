package dev.omniflow.omniflow

/**
 * S08M B1 bounded JSON grammar inspection performed BEFORE org.json parsing.
 *
 * Android's org.json implementations differ in duplicate-key handling: the
 * last duplicate can silently replace the first on some implementations.
 * Nested and escaped duplicate keys would otherwise lose source identity,
 * linked-note relations, file checksums or permission-related metadata.
 * This is a guard, not an alternative JSON object serializer or data store.
 */
internal object MediaPortableJsonGuard {
    fun rejectDuplicateKeys(raw: String) {
        Parser(raw).parse()
    }

    private class Parser(private val raw: String) {
        private var cursor = 0
        private val maxDepth = 24

        fun parse() {
            value(0)
            whitespace()
            require(cursor == raw.length) { "Trailing JSON data" }
        }

        private fun whitespace() {
            while (cursor < raw.length && raw[cursor] in " \t\r\n") cursor++
        }

        private fun take(char: Char): Boolean {
            if (cursor >= raw.length || raw[cursor] != char) return false
            cursor++
            return true
        }

        private fun expect(char: Char) {
            require(take(char)) { "Invalid JSON punctuation" }
        }

        private fun value(depth: Int) {
            require(depth <= maxDepth) { "JSON nesting exceeds portable limit" }
            whitespace()
            require(cursor < raw.length) { "Truncated JSON" }
            when (raw[cursor]) {
                '{' -> obj(depth + 1)
                '[' -> array(depth + 1)
                '"' -> quoted()
                't' -> literal("true")
                'f' -> literal("false")
                'n' -> literal("null")
                else -> number()
            }
        }

        private fun obj(depth: Int) {
            expect('{')
            whitespace()
            if (take('}')) return
            val keys = HashSet<String>()
            while (true) {
                whitespace()
                val key = quoted()
                require(keys.add(key)) { "Duplicate JSON object key" }
                whitespace()
                expect(':')
                value(depth)
                whitespace()
                if (take('}')) return
                expect(',')
            }
        }

        private fun array(depth: Int) {
            expect('[')
            whitespace()
            if (take(']')) return
            while (true) {
                value(depth)
                whitespace()
                if (take(']')) return
                expect(',')
            }
        }

        private fun literal(expected: String) {
            require(raw.regionMatches(cursor, expected, 0, expected.length)) {
                "Invalid JSON literal"
            }
            cursor += expected.length
        }

        private fun number() {
            if (take('-')) require(cursor < raw.length) { "Truncated number" }
            require(cursor < raw.length) { "Truncated number" }
            if (!take('0')) {
                require(raw[cursor] in '1'..'9') { "Invalid JSON number" }
                cursor++
                while (cursor < raw.length && raw[cursor] in '0'..'9') cursor++
            }
            if (take('.')) {
                require(cursor < raw.length && raw[cursor] in '0'..'9') { "Invalid decimal" }
                while (cursor < raw.length && raw[cursor] in '0'..'9') cursor++
            }
            if (take('e') || take('E')) {
                take('+').takeIf { it } ?: take('-')
                require(cursor < raw.length && raw[cursor] in '0'..'9') { "Invalid exponent" }
                while (cursor < raw.length && raw[cursor] in '0'..'9') cursor++
            }
        }

        private fun quoted(): String {
            expect('"')
            val text = StringBuilder()
            while (cursor < raw.length) {
                val char = raw[cursor++]
                when (char) {
                    '"' -> return text.toString()
                    '\\' -> {
                        require(cursor < raw.length) { "Truncated JSON escape" }
                        when (val escaped = raw[cursor++]) {
                            '"', '\\', '/' -> text.append(escaped)
                            'b' -> text.append('\b')
                            'f' -> text.append('\u000C')
                            'n' -> text.append('\n')
                            'r' -> text.append('\r')
                            't' -> text.append('\t')
                            'u' -> {
                                require(cursor + 4 <= raw.length) { "Short unicode escape" }
                                val unit = raw.substring(cursor, cursor + 4)
                                    .toIntOrNull(16)
                                    ?: throw IllegalArgumentException("Invalid unicode escape")
                                text.append(unit.toChar())
                                cursor += 4
                            }
                            else -> throw IllegalArgumentException("Invalid JSON escape")
                        }
                    }
                    else -> {
                        require(char.code >= 32) { "Control code in JSON text" }
                        text.append(char)
                    }
                }
            }
            throw IllegalArgumentException("Unterminated JSON string")
        }
    }
}
