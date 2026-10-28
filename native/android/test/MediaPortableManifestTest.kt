package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class MediaPortableManifestTest {
    private val id = "a".repeat(64)
    private val fileHash = "b".repeat(64)
    private val noteId = "note_123456789"
    private val file = MediaPortableManifest.FileRef(
        "Media/Files/album01/track01.mp3", fileHash, 4096L
    )
    private val subtitle = MediaPortableManifest.FileRef(
        "Media/Subtitles/album01/zh-CN.vtt", fileHash, 128L
    )

    private fun item(id: String, source: MediaPortableManifest.Source) =
        MediaPortableManifest.Item(
            id = id,
            sourceRef = MediaPortableManifest.NativeRef("media", this.id),
            mediaKind = "AUDIO",
            title = "第一集",
            durationMs = 120000L,
            source = source,
            chapters = listOf(
                MediaPortableManifest.Chapter("chapter001", "片头", 0),
                MediaPortableManifest.Chapter("chapter002", "正文", 9000)
            ),
            subtitles = listOf(MediaPortableManifest.Subtitle(
                "subtitle001", "zh-CN", "vtt", subtitle
            )),
            anchors = listOf(MediaPortableManifest.Anchor(
                "anchor0001", "复习", 60000L,
                MediaPortableManifest.NativeRef("b05", noteId)
            ))
        )

    private fun rejected(block: () -> Any?) {
        var refused = false
        try { block() } catch (_: Exception) { refused = true }
        assertTrue("Must fail closed", refused)
    }

    @Test fun manifestRoundTripPreservesIdentityOrderAndRepeatedSource() {
        // Two playlist entries can refer to the same Media3 request without
        // creating two downloads or collapsing a user's intentional ordering.
        val source = MediaPortableManifest.Source.WorkspaceFile(file)
        val first = item("entry_0001", source)
        val second = item("entry_0002", source)
        val original = MediaPortableManifest.Library(listOf(
            MediaPortableManifest.Playlist("playlist_01", "数学音频", listOf(first, second))
        ))
        val encoded = MediaPortableManifest.encode(original)
        assertEquals(original, MediaPortableManifest.decode(encoded))
        assertEquals(2, MediaPortableManifest.decode(encoded).playlists.single().items.size)
        assertFalse(encoded.contains("DownloadIndex"))
        assertFalse(encoded.contains("cache/"))
    }

    @Test fun rejectsSignedUrlsAndNeverExportsTransientHeaders() {
        val signed = "https://cdn.example.org/video/ep01.m3u8?token=TopSecret"
        assertNull(MediaPortableManifest.allowPublicUrl(signed))
        assertNull(MediaPortableManifest.allowPublicUrl(
            "https://cdn.example.org/signed/path/ep01.m3u8"
        ))
        assertNull(MediaPortableManifest.allowPublicUrl(
            "https://name:password@cdn.example.org/media/a.mp3"
        ))
        assertNull(MediaPortableManifest.allowPublicUrl(
            "https://cdn.example.org/media/%2e%2e/file.mp3"
        ))
        assertNull(MediaPortableManifest.allowPublicUrl(
            "http://cdn.example.org/media/a.mp3"
        ))
        assertNull(MediaPortableManifest.allowPublicUrl(
            "https://localhost/media/a.mp3"
        ))
        assertEquals("https://cdn.example.org/media/a.mp3",
            MediaPortableManifest.allowPublicUrl("https://cdn.example.org/media/a.mp3"))
        val legacy = MediaPlaylistStore.Item(
            MediaOfflineDownloads.stableId(signed), signed, "HLS", signed, "https://page.example.org/?secret=hidden",
            "Cookie: private-secret"
        )
        val converted = MediaPortableManifest.fromTransientItem(
            legacy, "entry_0001", userApprovedPublicUrl = true
        )
        assertEquals(MediaPortableManifest.Source.Unavailable, converted.source)
        val out = MediaPortableManifest.encode(
            MediaPortableManifest.Library(listOf(
                MediaPortableManifest.Playlist("playlist_01", "Saved", listOf(converted))
            ))
        )
        for (privateValue in listOf("TopSecret", "private-secret", "Cookie", "token=",
            "Referer", "User-Agent", "page.example.org")) {
            assertFalse("Leaked " + privateValue, out.contains(privateValue))
        }
    }

    @Test fun unknownSchemaForeignFieldsAndPrivateCachePathsAreRejected() {
        rejected { MediaPortableManifest.decode(
            """{"schema":"v999","playlists":[]}"""
        ) }
        rejected { MediaPortableManifest.decode(
            """{"schema":"omniflow.media.playlists.v1","playlists":[],"headers":{"Cookie":"x"}}"""
        ) }
        rejected {
            MediaPortableManifest.encode(MediaPortableManifest.Library(listOf(
                MediaPortableManifest.Playlist("playlist_01", "Title", listOf(
                    item("entry_0001", MediaPortableManifest.Source.WorkspaceFile(
                        MediaPortableManifest.FileRef(
                            "media_downloads_v1/cache.mp4", fileHash, 1
                        )
                    ))
                ))
            )))
        }
        rejected {
            MediaPortableManifest.encode(MediaPortableManifest.Library(listOf(
                MediaPortableManifest.Playlist("playlist_01", "Title", listOf(
                    item("entry_0001", MediaPortableManifest.Source.PublicUrl(
                        "https://cdn.example.org/a.mp4?Signature=secret"
                    ))
                ))
            )))
        }
    }

    @Test fun coverageNeverPromotesPrivateCachesToCompletedBackup() {
        val library = MediaPortableManifest.Library(listOf(
            MediaPortableManifest.Playlist("playlist_01", "Archive", listOf(
                item("entry_0001", MediaPortableManifest.Source.WorkspaceFile(file)),
                item("entry_0002", MediaPortableManifest.Source.Unavailable)
            ))
        ))
        val report = MediaPortableManifest.coverage(library)
        assertEquals(1, report.playlistCount)
        assertEquals(2, report.itemCount)
        assertEquals(1, report.workspaceFileRefCount)
        assertEquals(1, report.missingSourceCount)
        assertEquals(2, report.subtitleFileRefCount)
        assertEquals("reference_only", report.dataState)
    }

    @Test fun refusesGlobalDuplicateItemsAndConflictingCaseFoldedFiles() {
        val first = item("entry_0001",
            MediaPortableManifest.Source.WorkspaceFile(file))
        rejected { MediaPortableManifest.encode(
            MediaPortableManifest.Library(listOf(
                MediaPortableManifest.Playlist("playlist_01", "第一列", listOf(first)),
                MediaPortableManifest.Playlist("playlist_02", "第二列", listOf(first))
            ))
        ) }
        val other = item("entry_0002", MediaPortableManifest.Source.WorkspaceFile(
            file.copy(path = file.path.replace("track01", "Track01"),
                sha256 = "c".repeat(64))
        ))
        rejected { MediaPortableManifest.encode(
            MediaPortableManifest.Library(listOf(
                MediaPortableManifest.Playlist("playlist_01", "第一列",
                    listOf(first, other))
            ))
        ) }
        rejected { MediaPortableManifest.encode(
            MediaPortableManifest.Library(listOf(
                MediaPortableManifest.Playlist("playlist_01", "第一列",
                    listOf(first.copy(source =
                        MediaPortableManifest.Source.WorkspaceFile(
                            file.copy(lengthBytes = 0L)))))
            ))
        ) }
    }

    @Test fun refusesSubtitleExtensionMismatchAndForgedTransientIdentity() {
        rejected { MediaPortableManifest.validate(
            MediaPortableManifest.Library(listOf(
                MediaPortableManifest.Playlist("playlist_01", "标题",
                    listOf(item("entry_0001", MediaPortableManifest.Source.Unavailable)
                        .copy(subtitles = listOf(
                            MediaPortableManifest.Subtitle(
                                "subtitle001", "zh-CN", "srt", subtitle
                            )
                        ))))
            ))
        ) }
        rejected { MediaPortableManifest.fromTransientItem(
            MediaPlaylistStore.Item("a".repeat(64),
                "https://cdn.example.org/audio/ep01.mp3", "AUDIO",
                "音乐", "", ""),
            "entry_0001", true
        ) }
    }

    @Test fun maliciousFileSegmentsInvalidHashesAndTimelineAreRejected() {
        rejected { MediaPortableManifest.validate(MediaPortableManifest.Library(listOf(
            MediaPortableManifest.Playlist("playlist_01", "Title", listOf(
                item("entry_0001", MediaPortableManifest.Source.WorkspaceFile(
                    file.copy(path = "Media/Files/../../cache.bin")
                ))
            ))
        ))) }
        rejected { MediaPortableManifest.validate(MediaPortableManifest.Library(listOf(
            MediaPortableManifest.Playlist("playlist_01", "Title", listOf(
                item("entry_0001", MediaPortableManifest.Source.WorkspaceFile(
                    file.copy(sha256 = "not-a-hash")
                ))
            ))
        ))) }
        rejected { MediaPortableManifest.validate(MediaPortableManifest.Library(listOf(
            MediaPortableManifest.Playlist("playlist_01", "Title", listOf(
                item("entry_0001", MediaPortableManifest.Source.Unavailable).copy(
                    chapters = listOf(
                        MediaPortableManifest.Chapter("chapter001", "Too late", 120001L)
                    )
                )
            ))
        ))) }
        rejected { MediaPortableManifest.validate(MediaPortableManifest.Library(listOf(
            MediaPortableManifest.Playlist("playlist_01", "Title", listOf(
                item("entry_0001", MediaPortableManifest.Source.Unavailable),
                item("entry_0001", MediaPortableManifest.Source.Unavailable)
            ))
        ))) }
    }
}
