package dev.omniflow.omniflow

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.security.MessageDigest

class BrowserReaderClipTest {
    @Test fun reproducesTheOriginalNotesImportFileByteForByte() {
        val bytes = checkNotNull(javaClass.classLoader?.getResourceAsStream(
            "reader-clip/browser-native-export.json")).use { it.readBytes() }
        assertEquals(303, bytes.size)
        assertEquals("88dca8034f47dfc9bcd6c4a0971715ce0aed8b5da52582f9e6eee445e688dc97",
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) })
        val clip = BrowserReaderClip.create("沿着湖岸，走进松林",
            "沿着北岸的小路走，鞋底压过一层松针，脚步声一下子轻了下来。", "山屿志")
        assertArrayEquals(bytes, clip.json.toByteArray(Charsets.UTF_8))
        assertEquals("clip_43be7322160f6e89584462fb7357312d34e8eee17e5c75ae239ca49bed116120", clip.id)
    }

    @Test fun exactShapeAndReversibleUnicodeAndEscapes() {
        val selection = "  🍃e\u0301\n引号\"和\\、\r\t\b\u000c\u0001\u2028 /  "
        val clip = BrowserReaderClip.create("标题", selection, "fixture.invalid")
        val value = JSONObject(clip.json)
        assertEquals(setOf("schema", "id", "title", "text", "source"), value.keys().asSequence().toSet())
        assertEquals("omniflow.clip/v1", value.get("schema"))
        assertTrue(Regex("clip_[0-9a-f]{64}").matches(value.getString("id")))
        assertEquals("标题", value.get("title"))
        assertEquals(selection, value.get("text"))
        assertEquals(setOf("label"), value.getJSONObject("source").keys().asSequence().toSet())
        assertEquals("fixture.invalid", value.getJSONObject("source").get("label"))
        assertEquals(clip.id, BrowserReaderClip.create("标题", selection, "fixture.invalid").id)
        assertNotEquals(clip.id, BrowserReaderClip.create("标题", selection.trim(), "fixture.invalid").id)
        assertNotEquals(clip.id, BrowserReaderClip.create("标题", selection, "other.invalid").id)
        assertNotEquals(clip.id, BrowserReaderClip.create("题", selection, "fixture.invalid").id)
    }

    @Test fun limitsCountUnicodeCodePointsNotUtf16Units() {
        val last = "🍃".repeat(120)
        val longest = BrowserReaderClip.create(last, "🍂".repeat(4000), last)
        assertTrue(longest.byteCount <= 32768)
        assertTrue(BrowserReaderClip.create("a", "\u0001".repeat(4000), "s").byteCount <= 32768)
        assertThrows(IllegalArgumentException::class.java) { BrowserReaderClip.create(last+"一", "x", last) }
        assertThrows(IllegalArgumentException::class.java) { BrowserReaderClip.create(last, "🍂".repeat(4001), last) }
        assertThrows(IllegalArgumentException::class.java) { BrowserReaderClip.create(last, "x", last+"一") }
    }

    @Test fun blankAndBrokenUnicodeAreRejectedInEveryField() {
        for (bad in listOf("", " \r\n\t", "\u00a0\u2003\uFEFF\u0085", "\uD800", "x\uDFFF")) {
            assertThrows(IllegalArgumentException::class.java) { BrowserReaderClip.create(bad, "文", "站") }
            assertThrows(IllegalArgumentException::class.java) { BrowserReaderClip.create("题", bad, "站") }
            assertThrows(IllegalArgumentException::class.java) { BrowserReaderClip.create("题", "文", bad) }
        }
    }
}
