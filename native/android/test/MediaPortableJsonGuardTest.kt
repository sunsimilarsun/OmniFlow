package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test

class MediaPortableJsonGuardTest {
    private fun refuses(raw: String) {
        try {
            MediaPortableJsonGuard.rejectDuplicateKeys(raw)
            fail("JSON guard must reject malformed, duplicate or ambiguous input")
        } catch (_: IllegalArgumentException) {
            // Expected
        }
    }

    @Test fun acceptsNestedUnicodeAndScientificPrimitiveInGeneralJson() {
        MediaPortableJsonGuard.rejectDuplicateKeys(
            """{"root":{"item":[null,true,false,0,3.5,-2.1e+4,"中文","\u4e2d"]}}"""
        )
    }

    @Test fun rejectsDuplicateRootAndDeepEscapedKeys() {
        refuses("""{"schema":"v1","schema":"v2","playlists":[]}""")
        refuses("""{"root":{"sourceRef":{"module":"media","\u006dodule":"b05"}}}""")
        refuses("""{"playlists":[{"id":"playlist1","id":"playlist2"}]}""")
        refuses("""{"x":null,"x":false}""")
    }

    @Test fun rejectsCorruptTruncatedMalformedNumberAndNesting() {
        refuses("""{"one": [1, 2,]}""")
        refuses("""{"one": "\u12XX"}""")
        refuses("""{"one": "unterminated}""")
        refuses("""{"one": 01}""")
        refuses("""{"one": 1e+}""")
        refuses("""{"one": 1} {"other": 2}""")
        refuses("[".repeat(26) + "0" + "]".repeat(26))
    }

    @Test fun allowsSameFieldNameInDistinctObjectsWithoutDedupingItems() {
        MediaPortableJsonGuard.rejectDuplicateKeys(
            """{"items":[{"id":"entry0001"},{"id":"entry0002"}]}"""
        )
    }
}
