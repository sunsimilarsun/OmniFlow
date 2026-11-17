package dev.omniflow.omniflow

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer

class SearchQrDecoderTest {
    private fun qr(value: String, size: Int = 256): IntArray {
        val matrix = QRCodeWriter().encode(value, BarcodeFormat.QR_CODE, size, size,
            mapOf(EncodeHintType.CHARACTER_SET to "UTF-8"))
        return IntArray(size * size) { if (matrix[it % size, it / size]) 0xff000000.toInt() else -1 }
    }

    @Test fun realQrDecodingPreservesChineseEmojiUrlAndDoesNotInterpretIntentPayload() {
        for (value in listOf("中文测试 👩‍💻", "https://example.org/a?q=你好", "intent://pay#Intent;scheme=payment;end", "su -c id")) {
            assertEquals(value, SearchQrDecoder.argb(qr(value), 256, 256))
        }
    }

    @Test fun readerAcceptsEveryQuarterRotationAndLightOnDark() {
        val value = "旋转识别 Rotation 123"
        var pixels = qr(value)
        repeat(4) {
            assertEquals(value, SearchQrDecoder.argb(pixels, 256, 256))
            pixels = IntArray(pixels.size) { index -> pixels[(255 - index % 256) * 256 + index / 256] }
        }
        val inverse = qr(value).map { it xor 0x00ffffff }.toIntArray()
        assertEquals(value, SearchQrDecoder.argb(inverse, 256, 256))
    }

    @Test fun transparentBackgroundCompositesOnWhiteAndBlankIsNotQr() {
        val pixels = qr("透明背景")
        for (i in pixels.indices) if (pixels[i] == -1) pixels[i] = 0
        assertEquals("透明背景", SearchQrDecoder.argb(pixels, 256, 256))
        assertNull(SearchQrDecoder.argb(IntArray(256 * 256) { -1 }, 256, 256))
    }

    @Test fun planeCopyHonorsPositionPaddingAndPixelStrideWithoutReadingBeyondFrame() {
        val padded = ByteBuffer.wrap(byteArrayOf(99, 10, 99, 20, 99, 99, 30, 99, 40)).apply { position(1) }
        assertArrayEquals(byteArrayOf(10, 20, 30, 40), SearchQrDecoder.plane(padded, 2, 2, 5, 2))
        assertEquals(1, padded.position())
        assertThrows(IllegalArgumentException::class.java) { SearchQrDecoder.plane(padded, 2, 3, 5, 2) }
        assertThrows(IllegalArgumentException::class.java) { SearchQrDecoder.plane(padded, 2, 2, 1, 2) }
    }

    @Test fun oversizedMalformedAndUnboundedImageInputsAreRejectedBeforeAllocation() {
        assertEquals(1, SearchQrDecoder.sampleSize(2048, 2048))
        assertEquals(4, SearchQrDecoder.sampleSize(6000, 4000))
        assertThrows(IllegalArgumentException::class.java) { SearchQrDecoder.sampleSize(0, 20) }
        assertThrows(IllegalArgumentException::class.java) { SearchQrDecoder.sampleSize(32768, 32768) }
        assertThrows(IllegalArgumentException::class.java) { SearchQrDecoder.argb(IntArray(1), Int.MAX_VALUE, 2) }
        assertThrows(IllegalArgumentException::class.java) { SearchQrDecoder.luminance(ByteArray(1), 2, 2) }
        assertThrows(IllegalArgumentException::class.java) { SearchQrDecoder.checkedText("a".repeat(8193)) }
        assertThrows(IllegalArgumentException::class.java) { SearchQrDecoder.checkedText("a\u0000b") }
    }

    @Test fun onlyAnExplicitHttpUrlCanBecomeAnOptionalWebAction() {
        assertEquals("https://example.org/a?q=1", SearchQrDecoder.webUrl("https://example.org/a?q=1"))
        for (value in listOf("intent://pay#Intent;end", "javascript:alert(1)", "file:///sdcard/a", "weixin://pay",
            "https://user:pass@example.org", "https://example.org\n@evil.org", "https://", "hello", "https://example.org:99999")) {
            assertNull(value, SearchQrDecoder.webUrl(value))
        }
    }

    @Test fun allocationFailureIsReportedAsRetryableWithoutDisablingTheNextDecode() {
        val failed = SearchQrDecoder.attempt<ByteArray> { throw OutOfMemoryError("allocation detail") }
        assertTrue(failed.exceptionOrNull() is IllegalStateException)
        assertEquals(SearchQrDecoder.MEMORY_MESSAGE, failed.exceptionOrNull()?.message)
        assertEquals("retry works", SearchQrDecoder.attempt { SearchQrDecoder.argb(qr("retry works"), 256, 256) }.getOrThrow())
    }
}
