package dev.omniflow.omniflow

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.media.ExifInterface
import android.net.Uri
import android.os.Looper
import android.util.AtomicFile
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Search-owned immutable PNG copies. URI grants, filenames and executable targets are never stored. */
internal object SearchIconAssets {
    const val MAX_INPUT_BYTES = 8 * 1024 * 1024
    const val MAX_PNG_BYTES = 512 * 1024
    const val MAX_TOTAL_BYTES = 32 * 1024 * 1024
    const val MAX_ASSETS = 256
    const val ICON_EDGE = 256
    private const val DIRECTORY = "search_icon_assets_v1"
    private val mutex = Any()
    private val hashPattern = Regex("[0-9a-f]{64}")
    private val pngSignature = byteArrayOf(137.toByte(), 80, 78, 71, 13, 10, 26, 10)
    data class Crop(val left: Float = 0f, val top: Float = 0f,
                    val right: Float = 1f, val bottom: Float = 1f) {
        init {
            require(listOf(left, top, right, bottom).all(Float::isFinite) &&
                left >= 0f && top >= 0f && right <= 1f && bottom <= 1f &&
                right > left && bottom > top) { "裁剪范围无效" }
        }
    }
    data class Prepared(val value: String, val png: ByteArray)

    internal fun <T> withLock(action: () -> T): T = synchronized(mutex, action)
    private fun background() {
        check(Looper.myLooper() != Looper.getMainLooper()) { "请在后台处理图片图标" }
    }
    private fun directory(context: Context): File = File(context.applicationContext.filesDir, DIRECTORY)
    private fun file(context: Context, hash: String): File {
        require(hashPattern.matches(hash)) { "图片图标身份无效" }
        return File(directory(context), "$hash.png")
    }
    private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
    private fun readBounded(input: InputStream, limit: Int): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            check(!Thread.currentThread().isInterrupted) { "图标读取已取消" }
            val count = input.read(buffer)
            if (count < 0) break
            require(count > 0) { "图片数据流未返回内容" }
            require(output.size() + count <= limit) { "图片超过大小上限" }
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }
    fun readInput(context: Context, uri: Uri): ByteArray {
        background()
        require(uri.scheme == "content") { "请选择系统文件选择器提供的图片" }
        return (context.contentResolver.openInputStream(uri) ?: error("图片不可读取")).use {
            readBounded(it, MAX_INPUT_BYTES)
        }
    }

    /** Caller owns this bounded bitmap. Coordinates in Crop refer to this EXIF-oriented image. */
    fun decodePreview(input: ByteArray, maxEdge: Int = 768): Bitmap {
        background()
        require(input.size in 1..MAX_INPUT_BYTES && maxEdge in 64..1024) { "图片大小无效" }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(input, 0, input.size, bounds)
        require(bounds.outWidth in 1..16384 && bounds.outHeight in 1..16384 &&
            bounds.outWidth.toLong() * bounds.outHeight <= 64L * 1024 * 1024) { "图片尺寸超出上限或格式不可识别" }
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / sample > maxEdge) sample *= 2
        val bitmap = BitmapFactory.decodeByteArray(input, 0, input.size,
            BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 })
            ?: error("图片解码失败")
        val orientation = runCatching { ExifInterface(ByteArrayInputStream(input))
            .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }
            .getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.setScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { matrix.setRotate(90f); matrix.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> { matrix.setRotate(-90f); matrix.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(270f)
        }
        if (matrix.isIdentity) return bitmap
        return try {
            Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
                .also { if (it !== bitmap) bitmap.recycle() }
        } catch (error: Exception) { bitmap.recycle(); throw error }
    }

    /** Draft-only normalization. No file mutation; the editor explicitly commits on Save. */
    fun prepare(input: ByteArray, crop: Crop = Crop()): Prepared {
        background()
        val original = decodePreview(input, 1024)
        val normalized = Bitmap.createBitmap(ICON_EDGE, ICON_EDGE, Bitmap.Config.ARGB_8888)
        try {
            val left = (crop.left * original.width).roundToInt().coerceIn(0, original.width - 1)
            val top = (crop.top * original.height).roundToInt().coerceIn(0, original.height - 1)
            val right = (crop.right * original.width).roundToInt().coerceIn(left + 1, original.width)
            val bottom = (crop.bottom * original.height).roundToInt().coerceIn(top + 1, original.height)
            val source = Rect(left, top, right, bottom)
            val ratio = min(ICON_EDGE.toFloat() / source.width(), ICON_EDGE.toFloat() / source.height())
            val width = source.width() * ratio
            val height = source.height() * ratio
            val target = RectF((ICON_EDGE - width) / 2, (ICON_EDGE - height) / 2,
                (ICON_EDGE + width) / 2, (ICON_EDGE + height) / 2)
            Canvas(normalized).drawBitmap(original, source, target, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
            val png = ByteArrayOutputStream().use {
                check(normalized.compress(Bitmap.CompressFormat.PNG, 100, it)) { "图片归一化失败" }
                it.toByteArray()
            }
            require(png.size <= MAX_PNG_BYTES) { "图片图标过大" }
            return Prepared("asset:" + hash(png), png)
        } finally { original.recycle(); normalized.recycle() }
    }

    fun commit(context: Context, prepared: Prepared): String {
        background()
        val spec = SourceIconSpec.parse(prepared.value)
        require(spec?.kind == "asset") { "图片图标身份无效" }
        restore(context, mapOf(requireNotNull(spec?.resource) to prepared.png))
        return prepared.value
    }

    /** Editors use this to make an image commit and its reference indivisible to cleanup. */
    fun commitAndReference(context: Context, prepared: Prepared, writeReference: (String) -> Unit): String {
        background()
        return synchronized(OmniUiPreferences) {
            synchronized(SearchButtonIconStore) {
                synchronized(SearchIconOverrides) {
                    commit(context, prepared).also(writeReference)
                }
            }
        }
    }

    /** Every private read verifies its content-addressed identity before decoding or exporting. */
    internal fun readPng(context: Context, hash: String): ByteArray {
        background()
        return withLock {
            val atomic = AtomicFile(file(context, hash))
            val bytes = atomic.openRead().use { readBounded(it, MAX_PNG_BYTES) }
            validatePng(hash, bytes, decode = false)
            bytes
        }
    }

    private fun validatePng(expected: String, bytes: ByteArray, decode: Boolean) {
        require(hashPattern.matches(expected) && bytes.size in 8..MAX_PNG_BYTES &&
            bytes.copyOfRange(0, 8).contentEquals(pngSignature) && hash(bytes) == expected) { "图片图标校验失败" }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        require(bounds.outWidth == ICON_EDGE && bounds.outHeight == ICON_EDGE) { "图片图标尺寸无效" }
        if (decode) {
            val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: error("图片图标损坏")
            try { require(decoded.width == ICON_EDGE && decoded.height == ICON_EDGE) { "图片图标尺寸无效" } }
            finally { decoded.recycle() }
        }
    }

    fun validateBundle(assets: Map<String, ByteArray>) {
        background()
        require(assets.size <= MAX_ASSETS && assets.values.sumOf { it.size.toLong() } <= MAX_TOTAL_BYTES) {
            "图片图标资源包超过上限"
        }
        assets.forEach { (key, bytes) -> validatePng(key, bytes, decode = true) }
    }

    /** Additive restore leaves previous files intact, so failed configuration CAS can be rolled back. */
    fun restore(context: Context, assets: Map<String, ByteArray>) {
        background()
        require(assets.size <= MAX_ASSETS && assets.values.sumOf { it.size.toLong() } <= MAX_TOTAL_BYTES) {
            "图片图标资源包超过上限"
        }
        val owned = assets.mapValues { it.value.copyOf() }
        validateBundle(owned)
        withLock {
            val dir = directory(context)
            check(dir.isDirectory || dir.mkdirs()) { "图片图标目录不可写入" }
            val current = dir.listFiles()?.filter { it.name.matches(Regex("[0-9a-f]{64}\\.png")) }
                ?: error("图片图标目录不可读取")
            val additions = owned.filterKeys { key -> current.none { it.name == "$key.png" } }
            require(current.size + additions.size <= MAX_ASSETS &&
                current.sumOf { owned[it.name.removeSuffix(".png")]?.size?.toLong() ?: it.length() } +
                additions.values.sumOf { it.size.toLong() } <= MAX_TOTAL_BYTES) {
                "私有图片图标空间已满，请先清理未使用图片"
            }
            var changed = false
            for ((key, bytes) in owned) {
                val destination = file(context, key)
                if (destination.exists() && runCatching { readPng(context, key).contentEquals(bytes) }.getOrDefault(false)) continue
                val atomic = AtomicFile(destination)
                val stream = atomic.startWrite()
                try { stream.write(bytes); atomic.finishWrite(stream) }
                catch (error: Exception) { atomic.failWrite(stream); throw error }
                check(readPng(context, key).contentEquals(bytes)) { "图片图标保存未确认" }
                changed = true
            }
            if (changed) NativeSearchIconResolver.invalidateAssets()
        }
    }

    fun export(context: Context, values: Collection<String>): Map<String, ByteArray> {
        background()
        return withLock {
            val keys = linkedSetOf<String>()
            for (value in values) {
                SourceIconSpec.parse(value)?.takeIf { it.kind == "asset" }?.resource?.let(keys::add)
                require(keys.size <= MAX_ASSETS) { "引用的图片图标超过上限" }
            }
            val result = linkedMapOf<String, ByteArray>()
            var total = 0L
            for (key in keys) {
                val bytes = readPng(context, key)
                total += bytes.size
                require(total <= MAX_TOTAL_BYTES) { "图片图标资源包超过上限" }
                result[key] = bytes
            }
            result
        }
    }

    /** Explicit maintenance only. Read every authority while holding its mutation lock; never guess by age. */
    fun cleanup(context: Context, referencedValues: Collection<String> = emptyList()): Int {
        background()
        return synchronized(OmniUiPreferences) {
            synchronized(SearchButtonIconStore) {
                synchronized(SearchIconOverrides) {
                    val values = referencedValues + OmniUiPreferences.read(context).sourceIcons.values +
                        SearchButtonIconStore.read(context).values + SearchIconOverrides.read(context).values
                    val retained = values.mapNotNull { SourceIconSpec.parse(it)
                        ?.takeIf { spec -> spec.kind == "asset" }?.resource }.toSet()
                    withLock {
                        val dir = directory(context)
                        if (!dir.exists()) return@withLock 0
                        val files = dir.listFiles() ?: error("图片图标目录不可读取")
                        var removed = 0
                        for (candidate in files) {
                            val key = candidate.name.removeSuffix(".png")
                            if (candidate.name == "$key.png" && hashPattern.matches(key) && key !in retained) {
                                AtomicFile(candidate).delete()
                                check(!candidate.exists()) { "未使用图标清理失败" }
                                removed++
                            }
                        }
                        if (removed > 0) NativeSearchIconResolver.invalidateAssets()
                        removed
                    }
                }
            }
        }
    }
}
