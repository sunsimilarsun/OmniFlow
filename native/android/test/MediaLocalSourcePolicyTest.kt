package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test

class MediaLocalSourcePolicyTest {
    @Test fun acceptsOnlyBoundedContentReferences() {
        val valid = "content://com.android.providers.media.documents/document/video%3A42"
        assertEquals(valid, MediaLocalSourcePolicy.contentUri(valid))
        assertNull(MediaLocalSourcePolicy.contentUri("file:///data/data/other/private.mp4"))
        assertNull(MediaLocalSourcePolicy.contentUri("https://example.test/video.mp4"))
        assertNull(MediaLocalSourcePolicy.contentUri("content:///video/42"))
        assertNull(MediaLocalSourcePolicy.contentUri("content://user@provider/video/42"))
        assertNull(MediaLocalSourcePolicy.contentUri("content://provider/video/42#extra"))
        assertNull(MediaLocalSourcePolicy.contentUri(" content://provider/video/42"))
        assertNull(MediaLocalSourcePolicy.contentUri("content://provider/video/42\n"))
        assertNull(MediaLocalSourcePolicy.contentUri("content://provider/" + "a".repeat(8192)))
    }
    @Test fun remembersPositionWithoutReopeningAtTheEnd() {
        assertEquals(42_000L, MediaLocalSourcePolicy.resumePosition(42_000L, 120_000L))
        assertEquals(0L, MediaLocalSourcePolicy.resumePosition(119_000L, 120_000L))
        assertEquals(0L, MediaLocalSourcePolicy.resumePosition(-1L, 120_000L))
        assertEquals(42_000L, MediaLocalSourcePolicy.resumePosition(42_000L, -1L))
    }
}
