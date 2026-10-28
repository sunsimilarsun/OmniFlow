package dev.omniflow.omniflow

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class MediaPortableManifestV2Test {
    private val mediaId = "a".repeat(64)
    private val bodyHash = "b".repeat(64)
    private val origin = MediaPortableManifest.NativeRef(
        "media", mediaId, "MEDIA_REF", "17", bodyHash
    )
    private val linked = MediaPortableManifest.NativeRef(
        "b05", "note_12345678", "NOTE", "7", bodyHash
    )

    private fun library(
        ref: MediaPortableManifest.NativeRef = origin,
        revision: Long? = 42L,
        sourceHash: String? = bodyHash
    ): MediaPortableManifest.Library = MediaPortableManifest.Library(listOf(
        MediaPortableManifest.Playlist(
            id = "playlist0001",
            title = "中文数学播客",
            items = listOf(MediaPortableManifest.Item(
                id = "episode00001",
                sourceRef = ref,
                mediaKind = "AUDIO",
                title = "第一课",
                durationMs = 9876543210123L,
                source = MediaPortableManifest.Source.Unavailable,
                chapters = listOf(MediaPortableManifest.Chapter(
                    "chapter0001", "引言", 0L
                )),
                anchors = listOf(MediaPortableManifest.Anchor(
                    "anchor00001", "定义", 45000L, linked
                ))
            )),
            revision = revision,
            sourceHash = sourceHash
        )
    ))

    private fun refused(run: () -> Any?) {
        try {
            run()
            fail("Malformed or lossy data must be rejected")
        } catch (_: IllegalArgumentException) {
            // fail closed
        } catch (_: org.json.JSONException) {
            // org.json parser version differences may throw JSONException.
        }
    }

    @Test fun v2RoundTripsRevisionLargeLongAndRelationIdentity() {
        val original = library()
        val bytes = MediaPortableManifest.encode(original).toByteArray(Charsets.UTF_8)
        val decoded = MediaPortableManifest.decodeBytes(bytes)
        assertEquals(original, decoded)
        assertTrue(String(bytes).contains(MediaPortableManifest.SCHEMA))
        assertEquals(9876543210123L,
            decoded.playlists.single().items.single().durationMs)
        assertEquals("7", decoded.playlists.single().items.single()
            .anchors.single().linkedNote?.revision)
    }

    @Test fun legacyV1DecodesWithExplicitUnknownProvenanceAndUpgradesLosslessly() {
        val original = library(
            ref = MediaPortableManifest.NativeRef("media", mediaId),
            revision = null,
            sourceHash = null
        )
        // Construct the exact old B1 v1 tree: v1 refs had only module + nativeId.
        val root = JSONObject(MediaPortableManifest.encode(original))
        root.put("schema", MediaPortableManifest.LEGACY_SCHEMA)
        val playlist = root.getJSONArray("playlists").getJSONObject(0)
        playlist.remove("revision")
        playlist.remove("sourceHash")
        val item = playlist.getJSONArray("items").getJSONObject(0)
        for (field in listOf("kind", "revision", "contentHash")) {
            item.getJSONObject("sourceRef").remove(field)
            item.getJSONArray("anchors").getJSONObject(0)
                .getJSONObject("linkedNote").remove(field)
        }
        // Legacy anchor can be represented without v2-only revision attributes.
        val oldNote = original.playlists.single().items.single().anchors.single().linkedNote!!
        val old = library(
            ref = MediaPortableManifest.NativeRef("media", mediaId),
            revision = null,
            sourceHash = null
        )
        val oldRef = MediaPortableManifest.NativeRef(oldNote.module, oldNote.nativeId)
        val expected = old.copy(playlists = listOf(old.playlists.single().copy(
            items = listOf(old.playlists.single().items.single().copy(
                anchors = listOf(old.playlists.single().items.single()
                    .anchors.single().copy(linkedNote = oldRef))
            ))
        )))
        val legacyBytes = root.toString()
        assertEquals(expected, MediaPortableManifest.decode(legacyBytes))
        val upgraded = MediaPortableManifest.upgradeV1(legacyBytes)
        assertEquals(expected, MediaPortableManifest.decode(upgraded))
        assertTrue(upgraded.contains(MediaPortableManifest.SCHEMA))
        assertFalse(upgraded.contains(MediaPortableManifest.LEGACY_SCHEMA))
    }

    @Test fun rejectsInvalidUtf8BomMalformedUnicodeAndUnsupportedVersion() {
        refused { MediaPortableManifest.decodeBytes(byteArrayOf(0xC3.toByte(), 0x28)) }
        refused { MediaPortableManifest.decodeBytes(
            byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) +
                MediaPortableManifest.encode(library()).toByteArray(Charsets.UTF_8)
        ) }
        refused { MediaPortableManifest.decode(
            MediaPortableManifest.encode(library()).replace(
                MediaPortableManifest.SCHEMA, "omniflow.media.playlists.v3"
            )
        ) }
        refused { MediaPortableManifest.validate(library().copy(
            playlists = listOf(library().playlists.single().copy(
                title = "Malformed\uD800"
            ))
        )) }
    }

    @Test fun integerOverflowFractionAndUnverifiedRevisionPairAreRefused() {
        val payload = JSONObject(MediaPortableManifest.encode(library()))
        val item = payload.getJSONArray("playlists").getJSONObject(0)
            .getJSONArray("items").getJSONObject(0)
        item.put("durationMs", java.math.BigInteger("9223372036854775808"))
        refused { MediaPortableManifest.decode(payload.toString()) }
        item.put("durationMs", 1.5)
        refused { MediaPortableManifest.decode(payload.toString()) }
        refused { MediaPortableManifest.validate(library(revision = 2L, sourceHash = null)) }
        refused { MediaPortableManifest.validate(library(revision = null, sourceHash = bodyHash)) }
        refused { MediaPortableManifest.validate(
            library(ref = origin.copy(revision = "token=secret"))
        ) }
    }
}
