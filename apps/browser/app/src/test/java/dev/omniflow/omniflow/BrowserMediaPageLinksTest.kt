package dev.omniflow.omniflow

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class BrowserMediaPageLinksTest {
    private val page = "https://page.example/Top排行榜"
    private val audio = "https://page.example/Top%E6%8E%92%E8%A1%8C%E6%A6%9C/song.m4a?sig=a%2Bb"
    private fun row(url: String = audio, document: String = page, title: String = "Song") =
        JSONObject().put("url", url).put("documentUrl", document).put("title", title)
    private fun collector() = BrowserMediaPageLinks().also { it.reset(page, 7L) }
    private fun owned(document: String) = document.takeIf { it == page }

    @Test fun directoryPreviewIsAnExplicitNavigationEntryWithoutPlaybackOrDownloadAuthority() {
        val links = collector()
        links.replace(JSONArray().put(row()), 7L, ::owned)
        val entry = links.snapshot().single()
        assertEquals(audio, entry.url)
        assertEquals(page, entry.sourceDocumentUrl)
        assertEquals("PAGE", entry.kind)
        assertEquals("Song", entry.title)
        assertTrue(entry.playbackBlocked)
        assertFalse(entry.canTryPlayback)
        assertFalse(entry.canDownload)
        assertFalse(entry.canHandoff)
        assertTrue(entry.safeHeaders.isEmpty())
        assertEquals(entry, links.candidate(entry.id, 7L))
        // The isolated directory must not create requests or consume the media probe budget.
        assertTrue(MediaSniffer().probeTargets().isEmpty())
    }

    @Test fun onlyKnownCompleteMediaLinksFromOwnedDocumentsAreKept() {
        val links = collector()
        val rejected = listOf("https://page.example/api?type=audio", "https://page.example/part.ts",
            "https://page.example/chunk.m4s", "https://page.example/key.bin", "https://page.example/a.jpg",
            "https://user:secret@page.example/a.mp3", "javascript:play()", "blob:https://page.example/id",
            "https://page.example/" + "a".repeat(2048) + ".m4a")
        val rows = JSONArray(rejected.map { row(it) }).put(row(document = "https://foreign.example/player"))
            .put(row("https://page.example/next.flac"))
        links.replace(rows, 7L, ::owned)
        assertEquals(listOf("https://page.example/next.flac"), links.snapshot().map { it.url })
    }

    @Test fun replacementDeduplicatesBoundsEntriesAndRevokesRemovedLinks() {
        val links = collector()
        links.replace(JSONArray().put(row()).put(row(title = "Duplicate")), 7L, ::owned)
        val original = links.snapshot().single()
        assertEquals("Song", original.title)
        links.replace(JSONArray((0..99).map { row("https://page.example/$it.mp3") }), 7L, ::owned)
        assertEquals(BrowserMediaPageLinks.MAX_LINKS, links.snapshot().size)
        assertNull(links.candidate(original.id, 7L))
        links.replace(JSONArray(), 7L, ::owned)
        assertTrue(links.snapshot().isEmpty())
    }

    @Test fun navigationClearsEntriesAndRejectsOldCallbacksAndActions() {
        val links = collector()
        links.replace(JSONArray().put(row()), 7L, ::owned)
        val id = links.snapshot().single().id
        links.reset("https://page.example/other", 8L)
        links.replace(JSONArray().put(row()), 7L, ::owned)
        assertTrue(links.snapshot().isEmpty())
        assertNull(links.candidate(id, 7L))
        assertNull(links.candidate(id, 8L))
    }

    @Test fun onlyAnExactPlayableResourceCanReplaceItsLinkInDisplay() {
        val links = collector()
        links.replace(JSONArray().put(row()), 7L, ::owned)
        val actual = MediaSniffer.Candidate(audio, "AUDIO", MediaSniffer.Source.REQUEST, pageGeneration = 7L)
        assertTrue(links.snapshot(listOf(actual)).isEmpty())
        assertEquals(1, links.snapshot(listOf(actual.copy(url = "https://cdn.example/real.m4a"))).size)
        assertEquals(1, links.snapshot(listOf(actual.copy(pageGeneration = 6L))).size)
        assertEquals(1, links.snapshot(listOf(actual.copy(playbackBlocked = true))).size)
    }

    @Test fun pageEntriesStayVisibleBesidePlayableMediaAndNeverPromisePlaybackQuality() {
        val links = collector()
        links.replace(JSONArray().put(row()), 7L, ::owned)
        val entry = links.snapshot().single()
        val actual = MediaSniffer.Candidate("https://cdn.example/real.mp3", "AUDIO", MediaSniffer.Source.REQUEST,
            pageUrl = page, pageGeneration = 7L)
        val sections = BrowserMediaPresentation.sections(listOf(entry, actual))
        assertTrue(sections.primary.contains(entry))
        assertTrue(sections.webEntries.isEmpty())
        assertTrue(BrowserMediaPresentation.isPageEntry(entry))
        assertFalse(BrowserMediaPresentation.isWebEntry(entry))
        assertFalse(BrowserMediaPresentation.hasPlaybackAlternative(entry, listOf(actual)))
        val text = BrowserMediaPresentation.row(entry)
        assertTrue(text.contains("音视频文件入口"))
        assertTrue(text.contains("打开预览"))
        assertFalse(text.contains("清晰度未知"))
        assertFalse(text.contains("点击播放"))
        assertFalse(text.contains("a%2Bb"))
    }

    @Test fun compositeSnapshotKeepsLinksSeparateAndLegacyPayloadNeedsNoLinks() {
        val payload = JSONObject().put("frames", JSONArray()).put("media", JSONArray())
            .put("links", JSONArray().put(row()))
        val parsed = BrowserMediaDocumentSnapshot.parse(JSONObject.quote(payload.toString()))!!
        assertEquals(1, parsed.links.length())
        assertEquals(0, parsed.media.length())
        val old = BrowserMediaDocumentSnapshot.parse(JSONObject.quote("{\"frames\":[],\"media\":[]}"))!!
        assertEquals(0, old.links.length())
        assertNull(BrowserMediaDocumentSnapshot.parse(JSONObject.quote(payload.put("padding", "x".repeat(120 * 1024)).toString())))
    }
}
