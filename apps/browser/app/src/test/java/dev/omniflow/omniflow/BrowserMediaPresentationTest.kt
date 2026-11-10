package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test

class BrowserMediaPresentationTest {
    private fun candidate() = MediaSniffer.Candidate("https://cdn.example/film.mp4?token=secret", "VIDEO", MediaSniffer.Source.REQUEST)

    @Test fun unknownQualityIsHonestAndFallbackTitleDoesNotExposeQuery() {
        val candidate = candidate()
        assertEquals("film.mp4", BrowserMediaPresentation.title(candidate))
        assertTrue(BrowserMediaPresentation.row(candidate).contains("清晰度未知"))
        assertFalse(BrowserMediaPresentation.row(candidate).contains("secret"))
        assertFalse(BrowserMediaPresentation.row(candidate).contains("1080"))
    }

    @Test fun knownMetadataIncludesNameQualitiesDurationAndSegmentCount() {
        val candidate = candidate().copy(title = "旅行记录", resolution = "1920x1080",
            durationSeconds = 125.3, segmentCount = 22)
        val row = BrowserMediaPresentation.row(candidate)
        assertTrue(row.startsWith("旅行记录\n"))
        assertTrue(row.contains("1080p (1920x1080)"))
        assertTrue(row.contains("2:05"))
        assertTrue(row.contains("22 个分片"))
    }

    @Test fun pageAddressFallbackNeverBecomesATitleContainingTokens() {
        val candidate = candidate().copy(title = "https://page.example/watch?token=private",
            pageUrl = "https://page.example/watch?token=private")
        assertEquals("film.mp4", BrowserMediaPresentation.title(candidate))
        assertEquals("film.mp4", BrowserMediaPresentation.title(candidate.copy(title = "https://page.example/watch?token=private%")))
    }

    @Test fun groupedDisplayKeepsFailedAndPendingChildrenVisible() {
        val children = listOf(candidate().copy(status = MediaSniffer.Status.VERIFIED),
            candidate().copy(status = MediaSniffer.Status.UNSUPPORTED), candidate())
        val text = BrowserMediaPresentation.groupStatus(children)
        assertTrue(text.contains("1/3 通过")); assertTrue(text.contains("1 待核验")); assertTrue(text.contains("1 未通过"))
        assertEquals("", BrowserMediaPresentation.groupStatus(emptyList()))
    }

    @Test fun portraitQualityUsesShortSideAndVariantsAreNotAssumedSelected() {
        assertEquals("1080p (1080x1920)", BrowserMediaPresentation.quality("1080x1920"))
        val candidate = candidate().copy(variants = listOf(
            BrowserMediaManifest.Variant("https://cdn.example/720.m3u8", "1280x720"),
            BrowserMediaManifest.Variant("https://cdn.example/1080.m3u8", "1920x1080")))
        val text = BrowserMediaPresentation.metadata(candidate)
        assertTrue(text.contains("720p")); assertTrue(text.contains("1080p"))
        assertFalse(text.contains("已下载")); assertFalse(text.contains("清晰度未知"))
    }
}
