package dev.omniflow.omniflow.content

import org.junit.Assert.*
import org.junit.Test

internal class ContentSharePayloadTest {
    private fun rejected(code: String, action: () -> Unit) {
        val result = try { action(); null } catch (e: ContentRejected) { e }
        assertEquals(code, result?.code)
    }

    @Test fun validUrlIsOnlyLinkAndHasScopedSourceIdentity() {
        val result = ContentSharePayload.parse(" HTTPS://Example.COM/docs?q=1 ")
        assertEquals("web", result.content["kind"])
        assertEquals("link_only", result.content["bodyState"])
        assertEquals("none", result.content["bodyCoverage"])
        assertEquals("", result.content["body"])
        assertEquals("https://example.com/docs?q=1", result.content["originUrl"])
        assertEquals("share", result.source?.get("owner"))
        assertEquals("https://example.com/docs?q=1", result.source?.get("sourceKey"))
    }

    @Test fun sharedTextAndEmbeddedUrlRemainFullAuthoredBody() {
        val text = "讲义摘要\n包含链接 https://example.com 和非对称韦达"
        val result = ContentSharePayload.parse(text)
        assertEquals("note", result.content["kind"])
        assertEquals("user_authored", result.content["bodyState"])
        assertEquals("full", result.content["bodyCoverage"])
        assertEquals(text, result.content["body"])
        assertNull(result.source)
    }

    @Test fun cannotSaveEmptyOversizedOrControlCharacters() {
        rejected("EMPTY_SHARE") { ContentSharePayload.parse("  ") }
        rejected("SHARE_TOO_LARGE") {
            ContentSharePayload.parse("文".repeat(ContentSharePayload.MAX_SHARED_BYTES))
        }
        rejected("CONTROL_CHARACTER") { ContentSharePayload.parse("foo\u0000bar") }
    }

    @Test fun previewTitleDoesNotCutSurrogatePair() {
        val input = "😀".repeat(320) + "\n内容"
        val result = ContentSharePayload.parse(input)
        assertEquals(300, result.title.codePointCount(0, result.title.length))
        assertEquals("😀".repeat(300), result.title)
        assertEquals(input, result.content["body"])
    }
    @Test fun fileFirstCaptureIncludesVisibleWebUrlWithoutRoomWebEntity() {
        val link = FreshNoteCapture.webBody("https://example.org/a?q=1", null)
        assertEquals("原始网页链接：https://example.org/a?q=1", link)
        val excerpt = FreshNoteCapture.webBody("https://example.org/a", "摘录内容")
        assertTrue(excerpt.contains("原始网页链接：https://example.org/a"))
        assertTrue(excerpt.contains("摘录内容"))
        assertTrue(excerpt.contains("并非完整网页归档"))
        assertFalse(excerpt.contains("sourceDuplicate"))
        assertEquals("PRIMARY_CAPTURE_URL_INVALID",
            assertThrows(DocumentsFailure::class.java) {
                FreshNoteCapture.webBody("file:///secret", null)
            }.code)
    }


}
