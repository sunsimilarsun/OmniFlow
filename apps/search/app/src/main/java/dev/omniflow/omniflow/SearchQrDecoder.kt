package dev.omniflow.omniflow

import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.net.URI
import java.nio.ByteBuffer

/** Local QR text only. This layer has no Context, Intent, URL fetch or command execution. */
internal object SearchQrDecoder {
    const val MAX_EDGE = 2048
    const val MAX_PIXELS = MAX_EDGE * MAX_EDGE
    const val MAX_TEXT = 8192
    const val MAX_IMAGE_BYTES = 24 * 1024 * 1024
    const val MEMORY_MESSAGE = "图片占用内存过大，请选择较小图片或关闭其他应用后重试"

    /** Native bitmap/large-array failures must not escape the frame thread or disable later retries. */
    fun <T> attempt(work: () -> T): Result<T> = try { Result.success(work()) }
        catch (_: OutOfMemoryError) { Result.failure(IllegalStateException(MEMORY_MESSAGE)) }
        catch (failure: Exception) { Result.failure(failure) }

    fun checkedText(text: String): String {
        require(text.isNotEmpty() && text.length <= MAX_TEXT && '\u0000' !in text) { "二维码文字为空、过长或含无效字符" }
        return text
    }

    /** A URL is offered as an optional action; recognizing one never opens it. */
    fun webUrl(text: String): String? {
        val value = text.trim()
        if (value.length > MAX_TEXT || value.any { it.isWhitespace() || it.isISOControl() }) return null
        return runCatching {
            val uri = URI(value)
            value.takeIf { uri.scheme?.lowercase() in setOf("http", "https") &&
                !uri.host.isNullOrBlank() && uri.rawUserInfo == null && uri.port in -1..65535 }
        }.getOrNull()
    }

    fun sampleSize(width: Int, height: Int): Int {
        require(width in 1..32768 && height in 1..32768 && width.toLong() * height <= 100_000_000L) {
            "图片尺寸无效或过大"
        }
        var sample = 1
        while ((width.toLong() + sample - 1) / sample > MAX_EDGE ||
            (height.toLong() + sample - 1) / sample > MAX_EDGE) sample *= 2
        return sample
    }

    fun argb(pixels: IntArray, width: Int, height: Int): String? {
        val count = checkedDimensions(width, height)
        require(pixels.size == count) { "图片像素数量无效" }
        val bytes = ByteArray(count)
        for (i in pixels.indices) {
            val p = pixels[i]
            val alpha = p ushr 24
            // Composite transparent source pixels on white, rather than treating them as black.
            val r = ((p ushr 16 and 255) * alpha + 255 * (255 - alpha)) / 255
            val g = ((p ushr 8 and 255) * alpha + 255 * (255 - alpha)) / 255
            val b = ((p and 255) * alpha + 255 * (255 - alpha)) / 255
            bytes[i] = ((r + g * 2 + b) / 4).toByte()
        }
        return luminance(bytes, width, height)
    }

    fun plane(buffer: ByteBuffer, width: Int, height: Int, rowStride: Int, pixelStride: Int): ByteArray {
        val count = checkedDimensions(width, height)
        require(pixelStride in 1..16 && rowStride.toLong() >= (width - 1L) * pixelStride + 1) { "相机像素布局无效" }
        val base = buffer.position()
        val last = base.toLong() + (height - 1L) * rowStride + (width - 1L) * pixelStride
        require(last < buffer.limit()) { "相机帧不完整" }
        return ByteArray(count) { index -> buffer.get(base + index / width * rowStride + index % width * pixelStride) }
    }

    fun luminance(bytes: ByteArray, width: Int, height: Int): String? {
        require(bytes.size == checkedDimensions(width, height)) { "相机帧数量无效" }
        val source = GraySource(bytes, width, height)
        val hints = mapOf<DecodeHintType, Any>(DecodeHintType.TRY_HARDER to true,
            DecodeHintType.CHARACTER_SET to "UTF-8")
        // QRCodeReader detects orientation and mirrored QR codes itself. Also allow light-on-dark QR.
        for (candidate in listOf(source, source.invert())) {
            if (Thread.currentThread().isInterrupted) return null
            val reader = QRCodeReader()
            try { return checkedText(reader.decode(BinaryBitmap(HybridBinarizer(candidate)), hints).text) }
            catch (_: ReaderException) { /* No QR in this frame; a later frame or retry may succeed. */ }
            finally { reader.reset() }
        }
        return null
    }

    private fun checkedDimensions(width: Int, height: Int): Int {
        require(width in 1..MAX_EDGE && height in 1..MAX_EDGE && width.toLong() * height <= MAX_PIXELS) {
            "解码图片尺寸超出限制"
        }
        return width * height
    }

    private class GraySource(private val data: ByteArray, width: Int, height: Int) : LuminanceSource(width, height) {
        override fun getMatrix(): ByteArray = data
        override fun getRow(y: Int, row: ByteArray?): ByteArray {
            require(y in 0 until height)
            val out = row?.takeIf { it.size >= width } ?: ByteArray(width)
            data.copyInto(out, 0, y * width, (y + 1) * width)
            return out
        }
    }
}
