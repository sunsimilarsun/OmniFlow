package dev.omniflow.omniflow

/**
 * Strict RFC 8259 JSON grammar guard before org.json, whose JSONTokener accepts
 * non-standard variants on some Android versions (single quotes, comments,
 * trailing commas, unquoted names). Duplicate object keys are always refused.
 *
 * Format keys must be plain ASCII literals, so an escaped spelling is rejected
 * rather than silently becoming an alias. This parser NEVER creates a second
 * task model or storage engine and works in bounded O(source.length) time.
 */
internal object PortableTodoJsonGuard {
    fun rejectDuplicateKeys(raw: String) = Parser(raw).parse()

    private class Parser(private val input: String) {
        private var i = 0
        private fun fail(code: String): Nothing = throw PortableTodoRejected(code)
        private fun skipSpace() {
            while (i < input.length && input[i] in " \t\r\n") ++i
        }
        private fun take(c: Char) {
            if (i >= input.length || input[i] != c) fail("INVALID_JSON_SYNTAX")
            ++i
        }
        fun parse() {
            skipSpace()
            value(0)
            skipSpace()
            if (i != input.length) fail("TRAILING_JSON")
        }
        private fun value(depth: Int) {
            if (depth > 64) fail("JSON_TOO_DEEP")
            skipSpace()
            if (i >= input.length) fail("INVALID_JSON_SYNTAX")
            when (input[i]) {
                '{' -> obj(depth + 1)
                '[' -> array(depth + 1)
                '"' -> quoted(false)
                't' -> literal("true")
                'f' -> literal("false")
                'n' -> literal("null")
                '-', in '0'..'9' -> number()
                else -> fail("INVALID_JSON_SYNTAX")
            }
        }
        private fun literal(word: String) {
            if (!input.startsWith(word, i)) fail("INVALID_JSON_SYNTAX")
            i += word.length
        }
        private fun number() {
            if (input[i] == '-') ++i
            if (i >= input.length) fail("INVALID_JSON_NUMBER")
            if (input[i] == '0') {
                ++i
                if (i < input.length && input[i].isDigit()) fail("INVALID_JSON_NUMBER")
            } else {
                if (input[i] !in '1'..'9') fail("INVALID_JSON_NUMBER")
                while (i < input.length && input[i] in '0'..'9') ++i
            }
            if (i < input.length && input[i] == '.') {
                ++i
                if (i >= input.length || input[i] !in '0'..'9') fail("INVALID_JSON_NUMBER")
                while (i < input.length && input[i] in '0'..'9') ++i
            }
            if (i < input.length && input[i] in "eE") {
                ++i
                if (i < input.length && input[i] in "+-") ++i
                if (i >= input.length || input[i] !in '0'..'9') fail("INVALID_JSON_NUMBER")
                while (i < input.length && input[i] in '0'..'9') ++i
            }
        }
        private fun quoted(key: Boolean): String {
            take('"')
            val start = i
            while (i < input.length) {
                val ch = input[i++]
                when {
                    ch == '"' -> return if (key) input.substring(start, i - 1) else ""
                    ch == '\\' -> {
                        if (key) fail("ESCAPED_JSON_KEY")
                        if (i >= input.length) fail("INVALID_JSON_ESCAPE")
                        when (input[i++]) {
                            '"', '\\', '/', 'b', 'f', 'n', 'r', 't' -> Unit
                            'u' -> {
                                repeat(4) {
                                    if (i >= input.length ||
                                        input[i] !in "0123456789abcdefABCDEF")
                                        fail("INVALID_JSON_ESCAPE")
                                    ++i
                                }
                            }
                            else -> fail("INVALID_JSON_ESCAPE")
                        }
                    }
                    ch.code < 0x20 -> fail("INVALID_JSON_CONTROL")
                    Character.isHighSurrogate(ch) -> {
                        if (i >= input.length || !Character.isLowSurrogate(input[i++]))
                            fail("INVALID_JSON_UNICODE")
                    }
                    Character.isLowSurrogate(ch) -> fail("INVALID_JSON_UNICODE")
                }
            }
            fail("INVALID_JSON_STRING")
        }
        private fun obj(depth: Int) {
            take('{')
            skipSpace()
            if (i < input.length && input[i] == '}') { ++i; return }
            val keys = mutableSetOf<String>()
            while (true) {
                skipSpace()
                if (i >= input.length || input[i] != '"') fail("INVALID_JSON_SYNTAX")
                val key = quoted(true)
                if (!keys.add(key)) fail("DUPLICATE_JSON_KEY")
                skipSpace()
                take(':')
                value(depth)
                skipSpace()
                if (i < input.length && input[i] == '}') { ++i; return }
                take(',')
                skipSpace()
                if (i >= input.length || input[i] == '}') fail("INVALID_JSON_SYNTAX")
            }
        }
        private fun array(depth: Int) {
            take('[')
            skipSpace()
            if (i < input.length && input[i] == ']') { ++i; return }
            while (true) {
                value(depth)
                skipSpace()
                if (i < input.length && input[i] == ']') { ++i; return }
                take(',')
                skipSpace()
                if (i >= input.length || input[i] == ']') fail("INVALID_JSON_SYNTAX")
            }
        }
    }
}
