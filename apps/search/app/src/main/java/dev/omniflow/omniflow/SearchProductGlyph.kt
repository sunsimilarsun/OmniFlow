package dev.omniflow.omniflow

import android.graphics.*
import android.graphics.drawable.Drawable

/** Missing Product UI glyphs; the existing icon pack remains the fallback. */
internal class SearchProductGlyph(private val name: String, tint: Int) : Drawable() {
    private val fallback = OmniGlyph(name, tint)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = tint; style = Paint.Style.STROKE; strokeWidth = 1.65f
        strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    override fun draw(canvas: Canvas) {
        if (name !in setOf("plus", "copy")) { fallback.bounds = bounds; fallback.draw(canvas); return }
        val save = canvas.save(); val side = minOf(bounds.width(), bounds.height()).toFloat()
        canvas.translate(bounds.left + (bounds.width() - side) / 2, bounds.top + (bounds.height() - side) / 2)
        canvas.scale(side / 24f, side / 24f)
        if (name == "plus") { canvas.drawLine(12f, 5f, 12f, 19f, paint); canvas.drawLine(5f, 12f, 19f, 12f, paint) }
        else {
            canvas.drawRoundRect(8f, 8f, 20f, 21f, 2f, 2f, paint)
            val path = Path().apply { moveTo(16f, 8f); lineTo(16f, 3f); lineTo(3f, 3f); lineTo(3f, 16f); lineTo(8f, 16f) }
            canvas.drawPath(path, paint)
        }
        canvas.restoreToCount(save)
    }
    override fun setAlpha(alpha: Int) { paint.alpha = alpha; fallback.alpha = alpha; invalidateSelf() }
    override fun setColorFilter(filter: ColorFilter?) { paint.colorFilter = filter; fallback.colorFilter = filter; invalidateSelf() }
    @Deprecated("Opacity is not used") override fun getOpacity() = PixelFormat.TRANSLUCENT
}
