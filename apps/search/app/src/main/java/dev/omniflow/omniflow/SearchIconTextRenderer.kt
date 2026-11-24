package dev.omniflow.omniflow

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import kotlin.math.min

internal object SearchIconTextRenderer {
    /** The complete grapheme sequence is shaped together. Too-wide text scales, never ellipsizes. */
    fun render(spec: SearchIconTextSpec, size: Int): Bitmap {
        require(size in 16..192)
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val background = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = spec.background }
        val edge = size.toFloat()
        when (spec.shape) {
            "square" -> canvas.drawRect(0f, 0f, edge, edge, background)
            "round" -> canvas.drawRoundRect(0f, 0f, edge, edge, edge * .22f, edge * .22f, background)
            "circle" -> canvas.drawCircle(edge / 2, edge / 2, edge / 2, background)
        }
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            color = spec.foreground
            textSize = edge * spec.scale / 100f
        }
        val available = edge * .88f
        val measured = paint.measureText(spec.text)
        if (measured > available) paint.textSize *= available / measured
        fun layout() = StaticLayout.Builder.obtain(spec.text, 0, spec.text.length, paint, size)
            .setAlignment(Layout.Alignment.ALIGN_CENTER).setIncludePad(false).build()
        var textLayout = layout()
        if (textLayout.height > available) {
            paint.textSize *= min(1f, available / textLayout.height)
            textLayout = layout()
        }
        canvas.save()
        canvas.translate(0f, (edge - textLayout.height) / 2f)
        textLayout.draw(canvas)
        canvas.restore()
        return bitmap
    }
}
