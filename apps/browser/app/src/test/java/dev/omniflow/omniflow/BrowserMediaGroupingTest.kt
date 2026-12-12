package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test

class BrowserMediaGroupingTest {
    private val masterUrl = "https://cdn.example/movie/master.m3u8?signature=master"
    private val masterText = """
        #EXTM3U
        #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="sound",NAME="中文,原声",LANGUAGE="zh",DEFAULT=YES,URI="audio/zh.m3u8?signature=audio"
        #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="sound",NAME="English",LANGUAGE="en",URI="audio/en.m3u8"
        #EXT-X-STREAM-INF:BANDWIDTH=2200000,RESOLUTION=1280x720,AUDIO="sound",CODECS="avc1.64001f,mp4a.40.2"
        video/720.m3u8
        #EXT-X-STREAM-INF:BANDWIDTH=4200000,RESOLUTION=1920x1080,AUDIO="sound"
        video/1080.m3u8
    """.trimIndent()

    private fun discover(sniffer: MediaSniffer, context: String = "A") {
        sniffer.observeProbeResult(masterUrl, MediaProbePolicy.Result("HLS", "master",
            manifest = BrowserMediaManifest.parseHls(masterUrl, masterText, true)), context)
    }

    @Test fun hlsKeepsAudioGroupLanguageAndRelativeSignedAddresses() {
        val parsed = BrowserMediaManifest.parseHls(masterUrl, masterText, true)
        assertTrue(parsed.supported)
        assertEquals(listOf("sound", "sound"), parsed.variants.map { it.audioGroupId })
        assertEquals("avc1.64001f,mp4a.40.2", parsed.variants.first().codecs)
        val chinese = parsed.audioTracks.first()
        assertEquals("中文,原声", chinese.name)
        assertEquals("zh", chinese.language)
        assertTrue(chinese.isDefault)
        assertEquals("https://cdn.example/movie/audio/zh.m3u8?signature=audio", chinese.url)
        assertFalse(parsed.audioTracks.last().url!!.contains("signature=master"))
        assertNull(parsed.segmentCount)
        assertNull(parsed.isLive)
    }

    @Test fun inBandAudioIsValidButBrokenAudioReferencesAreNot() {
        val inBand = "#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"sound\",NAME=\"Main\"\n" +
            "#EXT-X-STREAM-INF:BANDWIDTH=100000,AUDIO=\"sound\"\nvideo.m3u8"
        val parsed = BrowserMediaManifest.parseHls(masterUrl, inBand, true)
        assertTrue(parsed.supported)
        assertNull(parsed.audioTracks.single().url)
        assertFalse(BrowserMediaManifest.parseHls(masterUrl,
            inBand.replace("AUDIO=\"sound\"", "AUDIO=\"missing\""), true).supported)
        assertFalse(BrowserMediaManifest.parseHls(masterUrl,
            inBand.replace("NAME=\"Main\"", "NAME=\"Main\",URI=\"file:///private/audio\""), true).supported)
    }

    @Test fun sameVariantUrlWithDifferentAudioGroupsKeepsBothChoices() {
        val parsed = BrowserMediaManifest.parseHls(masterUrl, """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="a",NAME="A",URI="a.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="b",NAME="B",URI="b.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=100000,AUDIO="a"
            video.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=100000,AUDIO="b"
            video.m3u8
        """.trimIndent(), true)
        assertTrue(parsed.supported)
        assertEquals(2, parsed.variants.size)
        assertEquals(setOf("a", "b"), parsed.variants.map { it.audioGroupId }.toSet())
    }

    @Test fun countsSegmentsNotInitializationOrDistinctByteRangeUrls() {
        val media = """
            #EXTM3U
            #EXT-X-TARGETDURATION:3
            #EXT-X-MAP:URI="init.mp4"
            #EXTINF:2.5,
            #EXT-X-BYTERANGE:100@0
            content.mp4
            #EXTINF:2.5,
            #EXT-X-BYTERANGE:100@100
            content.mp4
            #EXT-X-ENDLIST
        """.trimIndent()
        val parsed = BrowserMediaManifest.parseHls(masterUrl, media, true)
        assertTrue(parsed.supported)
        assertEquals(2, parsed.segmentCount)
        assertEquals(5.0, parsed.durationSeconds!!, 0.001)
        assertEquals(false, parsed.isLive)
        val live = BrowserMediaManifest.parseHls(masterUrl, media.replace("#EXT-X-ENDLIST", ""), true)
        assertEquals(true, live.isLive)
        assertNull(live.durationSeconds)
        val truncated = BrowserMediaManifest.parseHls(masterUrl, media, false)
        assertNull(truncated.segmentCount)
        assertNull(truncated.durationSeconds)
        assertNull(truncated.isLive)
        // ENDLIST may lie beyond the fetched sample; its absence is not evidence of a live stream.
        assertNull(BrowserMediaManifest.parseHls(masterUrl, media.replace("#EXT-X-ENDLIST", ""), false).isLive)
    }

    @Test fun changedLiveManifestDoesNotKeepAnEarlierVodDuration() {
        val sniffer = MediaSniffer()
        val mediaUrl = "https://cdn.example/content.m3u8"
        val media = "#EXTM3U\n#EXTINF:2,\nsegment.ts"
        sniffer.observeProbeResult(mediaUrl, MediaProbePolicy.Result("HLS", "VOD",
            manifest = BrowserMediaManifest.parseHls(mediaUrl, "$media\n#EXT-X-ENDLIST", true)))
        assertEquals(2.0, sniffer.snapshot().single().durationSeconds!!, 0.001)
        sniffer.observeProbeResult(mediaUrl, MediaProbePolicy.Result("HLS", "live",
            manifest = BrowserMediaManifest.parseHls(mediaUrl, media, true)))
        assertEquals(true, sniffer.snapshot().single().isLive)
        assertNull(sniffer.snapshot().single().durationSeconds)
    }

    @Test fun orphanDurationsAndMixedMasterMediaCannotClaimCompleteContent() {
        assertFalse(BrowserMediaManifest.parseHls(masterUrl,
            "#EXTM3U\n#EXT-X-TARGETDURATION:2\nsegment.ts\n#EXT-X-ENDLIST", true).supported)
        assertFalse(BrowserMediaManifest.parseHls(masterUrl,
            "#EXTM3U\n#EXTINF:2,\nsegment.ts\n#EXTINF:2,\n#EXT-X-ENDLIST", true).supported)
        assertFalse(BrowserMediaManifest.parseHls(masterUrl,
            masterText + "\n#EXTINF:2,\nsegment.ts", true).supported)
    }

    @Test fun byteOrderMarkIsAcceptedButFalseHlsHeaderIsRejected() {
        val text = "#EXTM3U\n#EXTINF:2,\nsegment.ts\n#EXT-X-ENDLIST"
        assertTrue(BrowserMediaManifest.parseHls(masterUrl, "\uFEFF" + text, true).supported)
        assertFalse(BrowserMediaManifest.parseHls(masterUrl, text.replace("#EXTM3U", "#EXTM3U-invalid"), true).supported)
    }

    @Test fun groupingUsesExplicitManifestReferencesAndPreservesAccountContexts() {
        val sniffer = MediaSniffer()
        sniffer.beginPage("https://watch.example/movie")
        sniffer.setPageTitle("电影名称")
        discover(sniffer)
        sniffer.observeRequest("https://cdn.example/movie/video/720.m3u8", false, contextIdentity = "B")
        sniffer.observeRequest("https://cdn.example/unrelated.mp4", false, contextIdentity = "A")
        val groups = sniffer.groupedSnapshot()
        assertEquals(3, groups.size)
        assertEquals(masterUrl, groups.first().url)
        assertTrue(groups.any { it.contextIdentity == "B" })
        assertTrue(groups.any { it.url.endsWith("unrelated.mp4") })
        assertTrue(groups.all { it.title == "电影名称" })
        assertEquals(4, sniffer.snapshot().count { it.parentId != null })
    }

    @Test fun verifiedVideoAndAudioChildrenStillHandoffTheirMaster() {
        val sniffer = MediaSniffer()
        discover(sniffer)
        val children = sniffer.snapshot().filter { it.parentId != null }
        for (child in children) {
            sniffer.observeProbeResult(child.url, MediaProbePolicy.Result("HLS", "verified child",
                manifest = BrowserMediaManifest.parseHls(child.url,
                    "#EXTM3U\n#EXTINF:2,\nsegment.ts\n#EXT-X-ENDLIST", true)), child.contextIdentity)
        }
        val parent = sniffer.groupedSnapshot().single()
        assertTrue(parent.canHandoff)
        assertEquals(2, parent.audioTracks.size)
        for (child in sniffer.snapshot().filter { it.parentId != null }) {
            assertEquals(MediaSniffer.Status.VERIFIED, child.status)
            assertFalse(child.canHandoff)
            assertEquals(masterUrl, sniffer.handoffCandidate(child.id)!!.url)
        }
    }

    @Test fun protectedAudioClosesMasterSiblingsAndNestedChildrenPermanently() {
        val sniffer = MediaSniffer()
        discover(sniffer)
        val nested = sniffer.snapshot().first { it.resolution == "1280x720" }
        sniffer.observeProbeResult(nested.url, MediaProbePolicy.Result("HLS", "nested",
            manifest = BrowserMediaManifest.parseHls(nested.url,
                "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=100000\nnested.m3u8", true)), "A")
        val audio = sniffer.snapshot().first { it.isAudioTrack }
        sniffer.observeProbeResult(audio.url, MediaProbePolicy.Result("HLS", "encrypted",
            manifest = BrowserMediaManifest.parseHls(audio.url,
                "#EXTM3U\n#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"key\"\n#EXTINF:2,\na.ts", true)), "A")
        assertTrue(sniffer.snapshot().all { it.status == MediaSniffer.Status.PROTECTED })
        assertFalse(sniffer.handoffCandidate(nested.id)!!.canHandoff)
        assertFalse(sniffer.observeProbeResult(masterUrl, MediaProbePolicy.Result("HLS", "late success"), "A"))
        assertTrue(sniffer.probeTargets().isEmpty())
    }

    @Test fun standardEncryptedAudioRestrictsDownloadOnlyWithinItsExplicitManifestGroup() {
        val sniffer = MediaSniffer()
        discover(sniffer)
        val unrelated = "https://cdn.example/unrelated/master.m3u8"
        sniffer.observeProbeResult(unrelated, MediaProbePolicy.Result("HLS", "clear master",
            manifest = BrowserMediaManifest.parseHls(unrelated,
                "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=100000\nclear.m3u8", true)), "A")
        val audio = sniffer.snapshot().first { it.isAudioTrack }
        val manifest = BrowserMediaManifest.parseHls(audio.url,
            "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"key\"\n#EXTINF:2,\na.ts\n#EXT-X-ENDLIST", true)
        sniffer.observeProbeResult(audio.url, MediaProbePolicy.Result("HLS", manifest.note, manifest = manifest), "A")
        val affected = sniffer.snapshot().filter { it.url.startsWith("https://cdn.example/movie/") }
        assertTrue(affected.all { it.status == MediaSniffer.Status.ENCRYPTED && !it.canDownload })
        assertTrue(affected.all { sniffer.playbackCandidate(it.id)?.url == masterUrl })
        val other = sniffer.snapshot().single { it.url == unrelated }
        assertEquals(MediaSniffer.Status.VERIFIED, other.status)
        assertTrue(other.canDownload)
        assertNotNull(sniffer.playbackCandidate(other.id))
        sniffer.observeProbeResult(masterUrl, MediaProbePolicy.Result("HLS", "late clear result"), "A")
        assertEquals(MediaSniffer.Status.ENCRYPTED, sniffer.handoffCandidate(audio.id)!!.status)
    }

    @Test fun domMetadataUsesRealDimensionsAndDoesNotPromoteValidation() {
        val sniffer = MediaSniffer()
        val old = sniffer.beginPage("https://watch.example/old")
        sniffer.setPageTitle("页面名称")
        val url = "https://cdn.example/movie.mp4"
        sniffer.observeDom(url, "video", contextIdentity = "A")
        sniffer.observeDomMetadata(url, "", 0, 0, "A", old)
        assertEquals("页面名称", sniffer.snapshot().single().title)
        assertNull(sniffer.snapshot().single().resolution)
        assertTrue(sniffer.observeDomMetadata(url, "片段\n名称", 1920, 1080, "A", old))
        sniffer.setPageTitle("新页面名称")
        val entry = sniffer.snapshot().single()
        assertEquals("片段名称", entry.title)
        assertEquals("1920x1080", entry.resolution)
        assertEquals(MediaSniffer.Status.UNVERIFIED, entry.status)
        assertFalse(entry.canHandoff)
        assertFalse(sniffer.observeDomMetadata(url, "Other account", 320, 240, "B", old))
        sniffer.beginPage("https://watch.example/new")
        sniffer.observeDom(url, "video", contextIdentity = "A")
        assertFalse(sniffer.observeDomMetadata(url, "Late title", 1920, 1080, "A", old))
        assertEquals("", sniffer.snapshot().single().title)
    }

    @Test fun cyclicManifestReferencesDoNotHideEveryGroupOrLoopDuringHandoff() {
        val sniffer = MediaSniffer()
        val a = "https://cdn.example/a.m3u8"
        val b = "https://cdn.example/b.m3u8"
        fun result(url: String, child: String) = MediaProbePolicy.Result("HLS", "master",
            manifest = BrowserMediaManifest.parseHls(url,
                "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=100000\n$child", true))
        sniffer.observeProbeResult(a, result(a, "b.m3u8"))
        sniffer.observeProbeResult(b, result(b, "a.m3u8"))
        assertEquals(a, sniffer.groupedSnapshot().single().url)
        assertEquals(a, sniffer.handoffCandidate(sniffer.snapshot().first { it.url == b }.id)!!.url)
    }

    @Test fun audioMetadataBudgetIsBoundedAndTruncationIsNotMarkedSupported() {
        val text = buildString {
            append("#EXTM3U\n")
            repeat(30) { append("#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"$it\",URI=\"$it.m3u8\"\n") }
            append("#EXT-X-STREAM-INF:BANDWIDTH=100000,AUDIO=\"a\"\nvideo.m3u8")
        }
        val parsed = BrowserMediaManifest.parseHls(masterUrl, text, true)
        assertEquals(BrowserMediaManifest.MAX_AUDIO_TRACKS, parsed.audioTracks.size)
        assertFalse(parsed.supported)
    }
}
