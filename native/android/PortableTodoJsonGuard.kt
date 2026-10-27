package dev.omniflow.omniflow

/**
 * org.json may accept repeated object keys by retaining the last value.
 * For a user-editable authoritative JSON candidate, that would silently
 * discard the first value. Scan key tokens before handing off to org.json.
 *
 * File schema keys are known ASCII and are intentionally required UNESCAPED;
 * escaping a property name is not equivalent to a new portable field.
 */
internal object PortableTodoJsonGuard {
    private data class Frame(val closesWith: Char, val keys: MutableSet<String>?)
    private fun reject(code: String): Nothing = throw PortableTodoRejected(code)

    fun rejectDuplicateKeys(raw: String) {
        val frames = ArrayDeque<Frame>()
        var i = 0
        while (i < raw.length) {
            when (raw[i]) {
                '{', '[' -> {
                    if (frames.size >= 64) reject("JSON_TOO_DEEP")
                    val obj = raw[i] == '{'
                    frames.addLast(Frame(if (obj) '}' else ']',
                        if (obj) mutableSetOf() else null))
                }
                '}', ']' -> {
                    if (frames.isEmpty() || frames.removeLast().closesWith != raw[i])
                        reject("INVALID_JSON_NESTING")
                }
                '"' -> {
                    val start = ++i
                    var escaped = false
                    var ended = false
                    while (i < raw.length) {
                        if (raw[i] == '\\') {
                            escaped = true
                            i += 2 // org.json validates escape syntax later
                        } else if (raw[i] == '"') {
                            ended = true
                            break
                        } else {
                            ++i
                        }
                    }
                    if (!ended) reject("INVALID_JSON_STRING")
                    var after = i + 1
                    while (after < raw.length && raw[after].isWhitespace()) after++
                    if (after < raw.length && raw[after] == ':' &&
                        frames.lastOrNull()?.keys != null) {
                        if (escaped) reject("ESCAPED_JSON_KEY")
                        val key = raw.substring(start, i)
                        if (!frames.last().keys!!.add(key)) reject("DUPLICATE_JSON_KEY")
                    }
                }
            }
            ++i
        }
        if (frames.isNotEmpty()) reject("INVALID_JSON_NESTING")
    }
}
