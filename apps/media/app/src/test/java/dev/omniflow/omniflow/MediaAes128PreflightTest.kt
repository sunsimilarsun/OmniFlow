package dev.omniflow.omniflow

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceInputStream
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.io.InterruptedIOException

/** Exercises the real preparation policy/reader with observable IO, not a simulated downloader. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class MediaAes128PreflightTest {
    private val root = "https://media.example/vod/index.m3u8"
    private val key = "https://media.example/vod/key.bin"

    @Test fun exactlySixteenKeyBytesRequireEofAndNeverFetchSegmentsOrProbeRanges() {
        val io = RecordingSources(mapOf(root to Resource(manifest().toByteArray()),
            key to Resource(ByteArray(16) { it.toByte() }, chunkSize = 3)))
        assertTrue(MediaHlsAes128Preflight.validate(root, io))
        assertEquals(listOf(root, key), io.opens.map { it.uri.toString() })
        assertEquals(16, io.readBytes[key])
        assertEquals(1, io.eofReads[key])
        assertEquals(listOf(root, key), io.closed)
        io.opens.forEach {
            assertEquals(0L, it.position)
            assertEquals(C.LENGTH_UNSET.toLong(), it.length)
            assertTrue(it.httpRequestHeaders.isEmpty())
        }
    }

    @Test fun shortAndOversizedKeysFailBeforeAnySegmentAndReadAtMostSeventeenBytes() {
        for (size in listOf(0, 15, 17, 24, 32, 1024)) {
            val io = RecordingSources(mapOf(root to Resource(manifest().toByteArray()),
                key to Resource(ByteArray(size) { 7 }, chunkSize = 5)))
            val failure = runCatching { MediaHlsAes128Preflight.validate(root, io) }.exceptionOrNull()
            assertTrue("key length $size must fail with a fixed reason", failure is MediaTransferException)
            assertEquals("AES128_KEY_INVALID", (failure as MediaTransferException).reason)
            assertEquals(minOf(size, 17), io.readBytes[key] ?: 0)
            assertEquals(listOf(root, key), io.opens.map { it.uri.toString() })
            assertEquals(listOf(root, key), io.closed)
        }
    }

    @Test fun rotationChecksEachUsedKeyOnceAndNoneDoesNotCreateAKeyRequest() {
        val second = "https://media.example/vod/second.bin"
        val content = """
            #EXTM3U
            #EXT-X-TARGETDURATION:2
            #EXT-X-MEDIA-SEQUENCE:41
            #EXT-X-KEY:METHOD=AES-128,URI="key.bin"
            #EXTINF:2,
            first.bin
            #EXT-X-KEY:METHOD=AES-128,URI="second.bin",IV=0x1234
            #EXTINF:2,
            second-segment.bin
            #EXT-X-KEY:METHOD=NONE
            #EXTINF:2,
            clear.bin
            #EXT-X-KEY:METHOD=AES-128,URI="key.bin"
            #EXTINF:2,
            last.bin
            #EXT-X-ENDLIST
        """.trimIndent()
        val io = RecordingSources(mapOf(root to Resource(content.toByteArray()),
            key to Resource(ByteArray(16) { 1 }), second to Resource(ByteArray(16) { 2 })))
        assertTrue(MediaHlsAes128Preflight.validate(root, io))
        assertEquals(listOf(root, key, second), io.opens.map { it.uri.toString() })
        assertEquals(listOf(root, key, second), io.closed)
    }

    @Test fun redirectedManifestAndQueryOnlyKeyUseMedia3Resolution() {
        val original = "https://media.example/entry.m3u8"
        val redirected = "https://media.example/cdn/vod/index.m3u8"
        val actualKey = "$redirected?key=1"
        val io = RecordingSources(mapOf(
            original to Resource(manifest("?key=1").toByteArray(), actualUri = redirected),
            actualKey to Resource(ByteArray(16) { 3 })))
        assertTrue(MediaHlsAes128Preflight.validate(original, io))
        assertEquals(listOf(original, actualKey), io.opens.map { it.uri.toString() })
        assertEquals(listOf(original, actualKey), io.closed)
    }

    @Test fun encryptedChildOfMasterIsRejectedWithoutFetchingKeysOrSegments() {
        val master = "https://media.example/vod/master.m3u8"
        val content = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=100000\nindex.m3u8\n"
        val io = RecordingSources(mapOf(master to Resource(content.toByteArray()),
            root to Resource(manifest().toByteArray())))
        val failure = runCatching { MediaHlsAes128Preflight.validate(master, io) }.exceptionOrNull()
        assertTrue(failure is MediaTransferException)
        assertEquals("AES128_LAYOUT_UNSUPPORTED", (failure as MediaTransferException).reason)
        assertEquals(listOf(master, root), io.opens.map { it.uri.toString() })
        assertEquals(listOf(master, root), io.closed)
    }

    @Test fun cancellationBeforePreparationDoesNotCreateOrOpenADataSource() {
        val io = RecordingSources(emptyMap())
        val failure = runCatching { MediaHlsAes128Preflight.validate(root, io) { true } }.exceptionOrNull()
        assertTrue(failure is InterruptedIOException)
        assertEquals(0, io.created)
        assertTrue(io.opens.isEmpty())
    }

    @Test fun cancellationDuringKeyReadClosesTheSourceAndDoesNotFinishPreparation() {
        var cancelled = false
        val io = RecordingSources(mapOf(root to Resource(manifest().toByteArray()),
            key to Resource(ByteArray(16) { 5 }, chunkSize = 3))) { uri ->
            if (uri == key) cancelled = true
        }
        val failure = runCatching { MediaHlsAes128Preflight.validate(root, io) { cancelled } }.exceptionOrNull()
        assertTrue(failure is InterruptedIOException)
        assertEquals(3, io.readBytes[key])
        assertEquals(listOf(root, key), io.closed)
    }

    @Test fun failedKeyOpenAndReadBothCloseTheirSourcesAndPreserveTheFailure() {
        for (failOnOpen in listOf(true, false)) {
            val expected = IOException("synthetic key failure")
            val io = RecordingSources(mapOf(root to Resource(manifest().toByteArray()),
                key to Resource(ByteArray(16), openFailure = expected.takeIf { failOnOpen },
                    readFailure = expected.takeUnless { failOnOpen })))
            val failure = runCatching { MediaHlsAes128Preflight.validate(root, io) }.exceptionOrNull()
            assertSame(expected, failure)
            assertEquals(listOf(root, key), io.closed)
        }
    }

    @Test fun media3DecryptsIndependentNistCbcVectorWithHlsPadding() {
        // NIST SP 800-38A F.2.1: fixed key, IV, four plaintext/ciphertext blocks.
        // https://nvlpubs.nist.gov/nistpubs/Legacy/SP/nistspecialpublication800-38a.pdf
        // The fifth block is PKCS#7 padding, precomputed separately with Python cryptography/OpenSSL.
        // No test-time encryption or production helper generates the expected clear bytes.
        val cipherText = hex("7649abac8119b246cee98e9b12e9197d" +
            "5086cb9b507219ee95db113a917678b2" + "73bed6b8e3c1743b7116e69e22229516" +
            "3ff1caa1681fac09120eca307586e1a7" + "8cb82807230e1321d3fae00d18cc2012")
        val expected = hex("6bc1bee22e409f96e93d7e117393172a" +
            "ae2d8a571e03ac9c9eb76fac45af8e51" + "30c81c46a35ce411e5fbc1191a0a52ef" +
            "f69f2445df4f9b17ad2b417be66c3710")
        val segment = "https://media.example/vector.bin"
        val io = RecordingSources(mapOf(segment to Resource(cipherText, chunkSize = 7)))
        val constructor = Class.forName("androidx.media3.exoplayer.hls.Aes128DataSource")
            .getDeclaredConstructor(DataSource::class.java, ByteArray::class.java, ByteArray::class.java)
            .apply { isAccessible = true }
        val source = constructor.newInstance(io.createDataSource(),
            hex("2b7e151628aed2a6abf7158809cf4f3c"), hex("000102030405060708090a0b0c0d0e0f")) as DataSource
        val actual = DataSourceInputStream(source, DataSpec.Builder().setUri(segment).build()).use { it.readBytes() }
        assertArrayEquals(expected, actual)
        assertEquals(listOf(segment), io.closed)
    }

    @Test fun completeLargeManifestRequiresEofAndOversizeStopsBeforeKeys() {
        val base = manifest()
        val exact = base + "#" + "x".repeat(2 * 1024 * 1024 - base.toByteArray().size - 2) + "\n"
        val accepted = RecordingSources(mapOf(root to Resource(exact.toByteArray()), key to Resource(ByteArray(16))))
        assertTrue(MediaHlsAes128Preflight.validate(root, accepted))
        assertEquals(1, accepted.eofReads[root])
        val oversized = RecordingSources(mapOf(root to Resource((exact + "x").toByteArray())))
        val failure = runCatching { MediaHlsAes128Preflight.validate(root, oversized) }.exceptionOrNull() as MediaTransferException
        assertEquals("AES128_LIMIT_EXCEEDED", failure.reason)
        assertEquals(2 * 1024 * 1024 + 1, oversized.readBytes[root])
        assertEquals(listOf(root), oversized.closed)
        assertEquals(listOf(root), oversized.opens.map { it.uri.toString() })
    }

    @Test fun excessiveActualKeyCountIsRejectedBeforeOpeningAnyKey() {
        val text = "#EXTM3U\n" + (0..256).joinToString("") {
            "#EXT-X-KEY:METHOD=AES-128,URI=\"key-$it.bin\"\n#EXTINF:1,\nsegment-$it.bin\n"
        } + "#EXT-X-ENDLIST\n"
        val io = RecordingSources(mapOf(root to Resource(text.toByteArray())))
        val failure = runCatching { MediaHlsAes128Preflight.validate(root, io) }.exceptionOrNull() as MediaTransferException
        assertEquals("AES128_LIMIT_EXCEEDED", failure.reason)
        assertEquals(listOf(root), io.opens.map { it.uri.toString() })
        assertEquals(listOf(root), io.closed)
    }

    @Test fun totalPreparationBudgetClosesSlowKeyAndPreservesCancellationPriority() {
        for (cancel in listOf(false, true)) {
            var now = 0L
            var cancelled = false
            val io = RecordingSources(mapOf(root to Resource(manifest().toByteArray()),
                key to Resource(ByteArray(16), chunkSize = 3))) { uri ->
                if (uri == key) { now = java.util.concurrent.TimeUnit.SECONDS.toNanos(60); cancelled = cancel }
            }
            val failure = runCatching { MediaHlsAes128Preflight.validate(root, io,
                nowNanos = { now }, cancelled = { cancelled }) }.exceptionOrNull()
            if (cancel) assertTrue(failure is InterruptedIOException)
            else assertEquals("PREPARE_TIMEOUT", (failure as MediaTransferException).reason)
            assertEquals(3, io.readBytes[key])
            assertEquals(listOf(root, key), io.closed)
        }
    }

    @Test fun completedLargeCacheChecksResolveReferencesOneAtATimeWithoutHttpSegments() {
        val content = manifest().replace("#EXTINF:2,\nsegment.bin\n", (0..290).joinToString("") {
            "#EXTINF:1,\nsegment-$it.bin\n"
        })
        val io = RecordingSources(mapOf(root to Resource(content.toByteArray()), key to Resource(ByteArray(16))))
        var checked = 0
        assertTrue(MediaHlsAes128Preflight.validate(root, io, completeResource = { uri ->
            assertEquals("https://media.example/vod/segment-${checked++}.bin", uri)
            true
        }))
        assertEquals(291, checked)
        assertEquals(listOf(root, key), io.opens.map { it.uri.toString() })
    }

    private fun manifest(keyUri: String = "key.bin") =
        "#EXTM3U\n#EXT-X-TARGETDURATION:2\n#EXT-X-MEDIA-SEQUENCE:41\n" +
            "#EXT-X-KEY:METHOD=AES-128,URI=\"$keyUri\"\n#EXTINF:2,\nsegment.bin\n#EXT-X-ENDLIST\n"

    private fun hex(value: String): ByteArray = value.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private data class Resource(val bytes: ByteArray, val actualUri: String? = null,
        val chunkSize: Int = Int.MAX_VALUE, val openFailure: IOException? = null, val readFailure: IOException? = null)

    private class RecordingSources(private val resources: Map<String, Resource>,
        private val afterRead: (String) -> Unit = {}) : DataSource.Factory {
        val opens = mutableListOf<DataSpec>()
        val closed = mutableListOf<String>()
        val readBytes = mutableMapOf<String, Int>()
        val eofReads = mutableMapOf<String, Int>()
        var created = 0
        override fun createDataSource(): DataSource {
            created++
            return object : DataSource {
                private var url: String? = null
                private var resource: Resource? = null
                private var position = 0
                override fun addTransferListener(transferListener: TransferListener) = Unit
                override fun open(dataSpec: DataSpec): Long {
                    opens += dataSpec
                    val selected = dataSpec.uri.toString().also { url = it }
                    val found = resources[selected] ?: throw IOException("Unexpected fixture request")
                    resource = found
                    found.openFailure?.let { throw it }
                    position = dataSpec.position.toInt()
                    return (found.bytes.size - position).toLong()
                }
                override fun getUri(): Uri? = (resource?.actualUri ?: url)?.let(Uri::parse)
                override fun getResponseHeaders(): Map<String, List<String>> = emptyMap()
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    if (length == 0) return 0
                    val selected = checkNotNull(url)
                    val content = checkNotNull(resource)
                    content.readFailure?.let { throw it }
                    if (position == content.bytes.size) {
                        eofReads[selected] = (eofReads[selected] ?: 0) + 1
                        return C.RESULT_END_OF_INPUT
                    }
                    val count = minOf(length, content.chunkSize, content.bytes.size - position)
                    content.bytes.copyInto(buffer, offset, position, position + count)
                    position += count
                    readBytes[selected] = (readBytes[selected] ?: 0) + count
                    afterRead(selected)
                    return count
                }
                override fun close() { url?.let { closed += it }; url = null; resource = null }
            }
        }
    }
}
