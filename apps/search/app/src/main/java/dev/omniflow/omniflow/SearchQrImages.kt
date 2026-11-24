package dev.omniflow.omniflow

import android.content.ContentResolver
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.CancellationSignal
import java.io.ByteArrayOutputStream
import java.io.InputStream

internal object SearchQrImages {
    fun readBounded(input: InputStream, current: () -> Boolean): ByteArray {
        val out = ByteArrayOutputStream()
        val block = ByteArray(16 * 1024)
        var emptyReads = 0
        while (true) {
            check(current() && !Thread.currentThread().isInterrupted) { "图片读取已取消" }
            val n = input.read(block)
            if (n < 0) break
            if (n == 0) { check(++emptyReads <= 8) { "图片提供器未返回数据，请重试" }; continue }
            emptyReads = 0
            require(out.size().toLong() + n <= SearchQrDecoder.MAX_IMAGE_BYTES) { "图片超过 24 MiB，请选择较小图片" }
            out.write(block, 0, n)
        }
        return out.toByteArray()
    }

    fun decode(resolver: ContentResolver, uri: Uri, signal: CancellationSignal, current: () -> Boolean): String? {
        require(uri.scheme == "content") { "请选择系统图片提供器中的图片" }
        val bytes = resolver.openAssetFileDescriptor(uri, "r", signal)?.use { descriptor ->
            require(descriptor.length <= SearchQrDecoder.MAX_IMAGE_BYTES || descriptor.length < 0) { "图片超过 24 MiB" }
            descriptor.createInputStream().use { readBounded(it, current) }
        } ?: error("无法读取所选图片")
        check(current()) { "图片识别已取消" }
        return decodeBytes(bytes, current)
    }

    fun decodeBytes(bytes: ByteArray, current: () -> Boolean = { true }): String? {
        require(bytes.isNotEmpty() && bytes.size <= SearchQrDecoder.MAX_IMAGE_BYTES) { "图片为空或超过大小限制" }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val sample = SearchQrDecoder.sampleSize(bounds.outWidth, bounds.outHeight)
        check(current()) { "图片识别已取消" }
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply {
            inSampleSize = sample; inPreferredConfig = android.graphics.Bitmap.Config.ARGB_8888
        }) ?: error("无法解码图片，请重选 PNG、JPEG 或其他受支持图片")
        try {
            require(bitmap.width <= SearchQrDecoder.MAX_EDGE && bitmap.height <= SearchQrDecoder.MAX_EDGE &&
                bitmap.width.toLong() * bitmap.height <= SearchQrDecoder.MAX_PIXELS) { "图片采样结果超出限制" }
            check(current()) { "图片识别已取消" }
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            return SearchQrDecoder.argb(pixels, bitmap.width, bitmap.height)
        } finally { bitmap.recycle() }
    }
}
