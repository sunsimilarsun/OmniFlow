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

    private fun webCandidate() = MediaSniffer.Candidate(
        "blob:https://page.example/34f457f5-8868-4968-b8ac-c947e719f370", "WEB", MediaSniffer.Source.DOM,
        status = MediaSniffer.Status.WEB_ONLY, pageUrl = "https://page.example/watch", pageGeneration = 4)

    @Test fun internalPlayerAddressNeverBecomesUuidTitleOrUnknownVideoQuality() {
        val candidate = webCandidate()
        assertEquals("网页播放器", BrowserMediaPresentation.title(candidate))
        assertEquals("网页播放器", BrowserMediaPresentation.title(candidate.copy(title = candidate.url)))
        assertEquals("旅行记录", BrowserMediaPresentation.title(candidate.copy(title = "旅行记录")))
        val row = BrowserMediaPresentation.row(candidate)
        assertFalse(row.contains("34f457f5"))
        assertFalse(row.contains("清晰度未知"))
        assertTrue(row.contains("播放后可继续检查动态资源"))
    }

    @Test fun mediaKindsUseReadableLabelsAndAudioDoesNotPromiseVideoQuality() {
        assertTrue(BrowserMediaPresentation.metadata(candidate()).startsWith("视频 · "))
        assertEquals("音频", BrowserMediaPresentation.metadata(candidate().copy(kind = "AUDIO")))
        assertEquals("音轨清单", BrowserMediaPresentation.metadata(candidate().copy(kind = "HLS", isAudioTrack = true)))
        assertTrue(BrowserMediaPresentation.metadata(candidate().copy(kind = "HLS")).startsWith("HLS 播放清单 · "))
    }

    @Test fun verifiedRootResourcesArePrioritizedWithoutMergingOrReorderingPeers() {
        val web = webCandidate()
        val pending = candidate()
        val child = candidate().copy(url = "https://cdn.example/child.m3u8", status = MediaSniffer.Status.VERIFIED, parentId = "master")
        val first = candidate().copy(url = "https://cdn.example/first.m3u8", status = MediaSniffer.Status.VERIFIED)
        val second = candidate().copy(url = "https://cdn.example/second.mp4", status = MediaSniffer.Status.VERIFIED)
        val input = listOf(web, pending, first, child, second)
        val ordered = BrowserMediaPresentation.orderedCandidates(input)
        assertEquals(listOf(first, second, pending, child, web), ordered)
        assertEquals(input.map { it.id }.toSet(), ordered.map { it.id }.toSet())
        assertNull(ordered.last().parentId)
    }

    @Test fun playbackAlternativeRequiresSamePageAndGenerationButNotDownloadVerification() {
        val web = webCandidate()
        val verified = candidate().copy(status = MediaSniffer.Status.VERIFIED,
            pageUrl = web.pageUrl, pageGeneration = web.pageGeneration)
        assertTrue(BrowserMediaPresentation.hasPlaybackAlternative(web, listOf(web, verified)))
        assertTrue(BrowserMediaPresentation.hasPlaybackAlternative(web, listOf(web,
            verified.copy(status = MediaSniffer.Status.UNVERIFIED))))
        assertTrue(BrowserMediaPresentation.hasPlaybackAlternative(web, listOf(web,
            verified.copy(status = MediaSniffer.Status.UNSUPPORTED, needsFullReadForSave = true))))
        assertFalse(BrowserMediaPresentation.hasPlaybackAlternative(web, listOf(web,
            verified.copy(playbackBlocked = true))))
        listOf(verified.copy(pageUrl = "https://page.example/other"),
            verified.copy(pageGeneration = web.pageGeneration - 1),
            verified.copy(parentId = "master"), verified.copy(status = MediaSniffer.Status.PROTECTED)).forEach {
            assertFalse(BrowserMediaPresentation.hasPlaybackAlternative(web, listOf(web, it)))
        }
        assertFalse(BrowserMediaPresentation.hasPlaybackAlternative(web.copy(pageUrl = ""), listOf(verified.copy(pageUrl = ""))))
        val row = BrowserMediaPresentation.row(web, hasPlaybackAlternative = true)
        assertTrue(row.contains("已找到本页可播放资源"))
        assertFalse(row.contains("已匹配"))
        assertFalse(row.contains("同一视频"))
    }

    @Test fun protectedPlayerNeverRecommendsRetryingOrUsingOtherResources() {
        val protected = webCandidate().copy(status = MediaSniffer.Status.PROTECTED)
        val verified = candidate().copy(status = MediaSniffer.Status.VERIFIED,
            pageUrl = protected.pageUrl, pageGeneration = protected.pageGeneration)
        assertFalse(BrowserMediaPresentation.hasPlaybackAlternative(protected, listOf(protected, verified)))
        val row = BrowserMediaPresentation.row(protected, hasPlaybackAlternative = true)
        assertTrue(row.contains("请使用网页播放"))
        assertFalse(row.contains("可试播资源"))
        assertFalse(row.contains("继续检查"))
    }

    @Test fun ordinaryRowsOfferPlaybackWithoutForegroundDownloadDiagnostics() {
        for (state in listOf(MediaSniffer.Status.UNVERIFIED, MediaSniffer.Status.NEEDS_CONTEXT,
            MediaSniffer.Status.ENCRYPTED, MediaSniffer.Status.UNSUPPORTED)) {
            val row = BrowserMediaPresentation.row(candidate().copy(status = state))
            assertTrue(row.contains("点击播放"))
            assertFalse(row.contains("下载"))
            assertFalse(row.contains("核验"))
        }
        assertTrue(BrowserMediaPresentation.row(candidate().copy(status = MediaSniffer.Status.VERIFIED))
            .contains("点击播放"))
        assertFalse(BrowserMediaPresentation.row(candidate().copy(status = MediaSniffer.Status.UNSUPPORTED,
            playbackBlocked = true)).contains("点击播放"))
    }

    @Test fun webPlayerBecomesAnAuxiliaryEntryWithoutClaimingItMatchesTheVideo() {
        val web = webCandidate().copy(resolution = "1280x720")
        val media = candidate().copy(pageUrl = web.pageUrl, pageGeneration = web.pageGeneration)
        val input = listOf(web, media)
        val sections = BrowserMediaPresentation.sections(input)
        assertEquals(listOf(media), sections.primary)
        assertEquals(listOf(web), sections.webEntries)
        assertEquals(1, BrowserMediaPresentation.badgeCount(input))
        assertEquals(input.map { it.id }.toSet(), (sections.primary + sections.webEntries).map { it.id }.toSet())
        assertNull(media.resolution)
        assertTrue(BrowserMediaPresentation.webEntryRow(web).startsWith("网页播放入口"))
        assertFalse(BrowserMediaPresentation.webEntryRow(web).contains("同一视频"))
        assertFalse(BrowserMediaPresentation.webEntryRow(web).contains("点击播放"))
        assertFalse(BrowserMediaPresentation.webEntryRow(web).contains("34f457f5"))
    }

    @Test fun webOnlyPagesKeepTheirEntriesVisibleAndCounted() {
        val web = webCandidate()
        assertEquals(listOf(web), BrowserMediaPresentation.sections(listOf(web)).primary)
        assertTrue(BrowserMediaPresentation.sections(listOf(web)).webEntries.isEmpty())
        assertEquals(1, BrowserMediaPresentation.badgeCount(listOf(web)))
        assertEquals(0, BrowserMediaPresentation.badgeCount(emptyList()))
    }

    @Test fun blockedOrUnrelatedMediaCannotHideTheOnlyCurrentPageEntry() {
        val web = webCandidate()
        val media = candidate().copy(pageUrl = web.pageUrl, pageGeneration = web.pageGeneration)
        val ineligible = listOf(media.copy(playbackBlocked = true), media.copy(status = MediaSniffer.Status.PROTECTED),
            media.copy(pageGeneration = web.pageGeneration - 1), media.copy(pageUrl = "https://page.example/another"))
        for (entry in ineligible) {
            val sections = BrowserMediaPresentation.sections(listOf(web, entry))
            assertTrue(sections.primary.contains(web))
            assertTrue(sections.webEntries.isEmpty())
        }
    }

    @Test fun protectedWebEntryRemainsAvailableAsAnExplanationWithoutASecondMediaCount() {
        val web = webCandidate().copy(status = MediaSniffer.Status.PROTECTED)
        val media = candidate().copy(pageUrl = web.pageUrl, pageGeneration = web.pageGeneration)
        val sections = BrowserMediaPresentation.sections(listOf(web, media))
        assertEquals(listOf(media), sections.primary)
        assertEquals(listOf(web), sections.webEntries)
        assertTrue(BrowserMediaPresentation.webEntryRow(web).contains("请使用网页播放"))
        assertEquals(1, BrowserMediaPresentation.badgeCount(listOf(web, media)))
    }
}
