package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test

class MediaPortablePreflightTest {
    private val mediaId = "a".repeat(64)
    private val sourceSha = "b".repeat(64)
    private val source = MediaPortablePreflight.SourceAudit(
        nativeId = "media_lib_1234",
        capturedRevision = "12",
        capturedHash = sourceSha,
        latestRevision = "12",
        latestHash = sourceSha,
        consistentSnapshot = true,
        relationsClosed = true,
        sourcePlaylistCount = 1,
        sourceEntryCount = 1
    )
    private val grant = MediaPortablePreflight.ProviderAudit(
        MediaPortablePreflight.Grant.READ_WRITE, MediaPortablePreflight.Head.ABSENT
    )
    private val manifest = MediaPortableManifest.Library(listOf(
        MediaPortableManifest.Playlist("playlist_01", "安全播放列表", listOf(
            MediaPortableManifest.Item(
                id = "entry_0001",
                sourceRef = MediaPortableManifest.NativeRef("media", mediaId),
                mediaKind = "AUDIO",
                title = "第一讲",
                durationMs = null,
                source = MediaPortableManifest.Source.Unavailable
            )
        ))
    ))
    private val bytes = MediaPortableManifest.encode(manifest).toByteArray(Charsets.UTF_8)
    private fun plan(
        payload: ByteArray = bytes,
        witness: MediaPortablePreflight.SourceAudit = source,
        provider: MediaPortablePreflight.ProviderAudit = grant,
        consent: Boolean = true
    ) = MediaPortablePreflight.plan(payload, witness, provider, consent)

    @Test fun eligibleMeansCandidateOnlyNoAuthorityAndNoCacheBackup() {
        val result = plan()
        assertEquals(MediaPortablePreflight.Code.READY_FOR_S00, result.code)
        assertTrue(result.canRequestS00Stage)
        assertFalse(result.filePrimary)
        assertFalse(result.includesMediaFiles)
        assertEquals("legacy_authority", result.receipt.authorityState)
        assertNull(result.receipt.checkedAt)
        assertNull(result.receipt.lastErrorCode)
        assertEquals("media", result.receipt.module)
        assertEquals("media_lib_1234", result.receipt.nativeId)
        assertEquals("12", result.receipt.sourceRevision)
        assertEquals(MediaPortableManifest.LOGICAL_PATH,
            result.receipt.destinationLogicalPath)
        assertEquals(MediaPortableManifest.SCHEMA,
            result.receipt.fileFormatVersion)
        assertEquals(MediaPortablePreflight.sha256(
                result.candidateJson!!.toByteArray(Charsets.UTF_8)),
            result.receipt.destinationHash)
        assertEquals("reference_only", result.coverage?.dataState)
        assertTrue(result.warnings.contains(
            "S08M_PRIVATE_MEDIA3_INDEX_AND_CACHE_NOT_PORTABLE"))
        assertTrue(result.warnings.contains("S08M_UNAVAILABLE_MEDIA_SOURCES"))
    }

    @Test fun permissionLostReadOnlyAndUnsupportedAreBlockedWithoutWrites() {
        val cases = mapOf(
            MediaPortablePreflight.Grant.PERMISSION_LOST to
                MediaPortablePreflight.Code.PERMISSION_LOST,
            MediaPortablePreflight.Grant.READ_ONLY to
                MediaPortablePreflight.Code.READ_ONLY,
            MediaPortablePreflight.Grant.UNSUPPORTED to
                MediaPortablePreflight.Code.UNSUPPORTED_PROVIDER,
            MediaPortablePreflight.Grant.UNCHECKED to
                MediaPortablePreflight.Code.GRANT_UNCHECKED
        )
        for ((grantType, expected) in cases) {
            val result = plan(provider = grant.copy(grant = grantType))
            assertEquals(expected, result.code)
            assertFalse(result.canRequestS00Stage)
            assertNull(result.candidateJson)
            assertEquals("legacy_authority", result.receipt.authorityState)
            assertEquals(expected.wire, result.receipt.lastErrorCode)
        }
        assertEquals(MediaPortablePreflight.Code.CONSENT_REQUIRED,
            plan(consent = false).code)
    }

    @Test fun existingHeadMatchingIsNotVerifiedButDifferentHashIsConflict() {
        val identical = plan(provider = grant.copy(
            head = MediaPortablePreflight.Head.PRESENT,
            headSha256 = plan().receipt.destinationHash
        ))
        assertEquals(MediaPortablePreflight.Code.SAME_BYTES_NEED_READBACK,
            identical.code)
        assertNull(identical.candidateJson)
        assertFalse(identical.canRequestS00Stage)
        assertEquals("legacy_authority", identical.receipt.authorityState)
        val conflict = plan(provider = grant.copy(
            head = MediaPortablePreflight.Head.PRESENT,
            headSha256 = "f".repeat(64)
        ))
        assertEquals(MediaPortablePreflight.Code.DESTINATION_CONFLICT, conflict.code)
        assertEquals(MediaPortablePreflight.Code.HEAD_UNCHECKED,
            plan(provider = grant.copy(
                head = MediaPortablePreflight.Head.PRESENT,
                headSha256 = null
            )).code)
        assertEquals(MediaPortablePreflight.Code.HEAD_UNCHECKED,
            plan(provider = grant.copy(
                head = MediaPortablePreflight.Head.UNCHECKED
            )).code)
    }

    @Test fun staleMissingAndNonAtomicSourceCannotBecomeReady() {
        assertEquals(MediaPortablePreflight.Code.SOURCE_STALE, plan(
            witness = source.copy(latestRevision = "13")
        ).code)
        assertEquals(MediaPortablePreflight.Code.SOURCE_STALE, plan(
            witness = source.copy(latestHash = "e".repeat(64))
        ).code)
        assertEquals(MediaPortablePreflight.Code.SOURCE_UNVERIFIED, plan(
            witness = source.copy(consistentSnapshot = false)
        ).code)
        assertEquals(MediaPortablePreflight.Code.SOURCE_UNVERIFIED, plan(
            witness = source.copy(relationsClosed = false)
        ).code)
        assertEquals(MediaPortablePreflight.Code.SOURCE_UNVERIFIED, plan(
            witness = source.copy(capturedRevision = null)
        ).code)
        assertEquals(MediaPortablePreflight.Code.SOURCE_INCOMPLETE, plan(
            witness = source.copy(sourceEntryCount = 2)
        ).code)
    }

    @Test fun malformedInputAndSignedUrlDoNotProduceCandidateOrLeakRawText() {
        val corrupt = """{"schema":"omniflow.media.playlists.v2","schema":"tampered","playlists":[]}"""
        val invalid = plan(payload = corrupt.toByteArray(Charsets.UTF_8))
        assertEquals(MediaPortablePreflight.Code.INVALID_MANIFEST, invalid.code)
        assertNull(invalid.candidateJson)
        assertFalse(invalid.receipt.lastErrorCode.orEmpty().contains("tampered"))

        val rawUrl = "https://cdn.example.org/media/a.m3u8?token=verysecret"
        val exposed = manifest.copy(playlists = listOf(
            manifest.playlists.single().copy(items = listOf(
                manifest.playlists.single().items.single().copy(
                    source = MediaPortableManifest.Source.PublicUrl(rawUrl))
            ))
        ))
        // A *malformed on-disk* document cannot be constructed using encode(),
        // which already refuses unsafe links. Simulate a corrupted remote edit.
        val safe = MediaPortableManifest.encode(manifest)
        val tampered = safe.replace(
            """"type":"unavailable"""",
            """"type":"public_url","url":"$rawUrl""""
        )
        val rejected = plan(payload = tampered.toByteArray(Charsets.UTF_8))
        assertEquals(MediaPortablePreflight.Code.INVALID_MANIFEST, rejected.code)
        assertNull(rejected.candidateJson)
        assertFalse(rejected.toString().contains("verysecret"))
        assertEquals(MediaPortablePreflight.Code.SOURCE_UNVERIFIED, plan(
            witness = source.copy(nativeId = rawUrl)
        ).code)
        assertEquals("invalid_media_id", plan(
            witness = source.copy(nativeId = rawUrl)
        ).receipt.nativeId)
    }

    @Test fun reentrantPreflightDoesNotTouchExistingCacheOrFileState() {
        val first = plan()
        val second = plan()
        assertEquals(first.receipt.destinationHash, second.receipt.destinationHash)
        assertEquals(first.candidateJson, second.candidateJson)
        assertTrue(first.code == MediaPortablePreflight.Code.READY_FOR_S00)
        assertFalse(second.filePrimary)
    }
}
