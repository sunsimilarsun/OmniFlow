package dev.omniflow.ai

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.view.View

/** Four small locally drawn landscapes echo the green ridges, blue lake and amber pack in ai.html. */
internal class Landscape @JvmOverloads constructor(context: Context, private val variant: Int = 0) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val sky = when (variant) {
        0 -> LinearGradient(0f, 0f, 0f, 80f, 0xffafdace.toInt(), 0xfff7eab8.toInt(), Shader.TileMode.CLAMP)
        1 -> LinearGradient(0f, 0f, 0f, 80f, 0xff8cc6d4.toInt(), 0xffeaf3da.toInt(), Shader.TileMode.CLAMP)
        2 -> LinearGradient(0f, 0f, 0f, 80f, 0xfff6d9a3.toInt(), 0xffffefbd.toInt(), Shader.TileMode.CLAMP)
        else -> LinearGradient(0f, 0f, 0f, 80f, 0xfff3c5a6.toInt(), 0xffffedc3.toInt(), Shader.TileMode.CLAMP)
    }
    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val saved = canvas.save()
        canvas.scale(width / 196f, height / 87f)
        paint.shader = sky
        canvas.drawRect(0f, 0f, 196f, 87f, paint)
        paint.shader = null
        fun color(hex: Int) { paint.color = hex or Color.BLACK }
        fun circle(x: Float, y: Float, r: Float, rgb: Int) {
            color(rgb)
            canvas.drawCircle(x, y, r, paint)
        }
        fun rect(x: Float, y: Float, x2: Float, y2: Float, rgb: Int, round: Float = 0f) {
            color(rgb)
            canvas.drawRoundRect(x, y, x2, y2, round, round, paint)
        }
        fun shape(rgb: Int, vararg xy: Int) {
            color(rgb)
            path.reset()
            path.moveTo(xy[0].toFloat(), xy[1].toFloat())
            var i = 2
            while (i < xy.size) {
                path.lineTo(xy[i].toFloat(), xy[i + 1].toFloat())
                i += 2
            }
            path.close()
            canvas.drawPath(path, paint)
        }
        fun cloud(x: Float, y: Float, k: Float) {
            val s = canvas.save()
            canvas.translate(x, y)
            canvas.scale(k, k)
            circle(0f, 0f, 6f, 0xfff9df)
            circle(8f, -3f, 8f, 0xfff9df)
            circle(16f, 1f, 5f, 0xfff9df)
            rect(-14f, 2f, 32f, 6f, 0xfff9df, 3f)
            canvas.restoreToCount(s)
        }
        val blue = variant == 1
        val dusk = variant == 3
        val pack = variant == 2
        val x = if (pack || dusk) 134f else if (blue) 94f else 68f
        circle(x, 27f, if (dusk || blue) 18f else 13f, 0xfff2bd)
        circle(x, 27f, if (dusk || blue) 16f else 11f, if (dusk) 0xfa9759 else 0xffcc70)
        cloud(if (blue) 111f else 26f, 26f, if (blue) 1.6f else 0.68f)
        cloud(if (blue) 44f else 157f, 17f, 0.83f)
        shape(if (dusk) 0xd99972 else 0x9fbfa7, 0,34, 29,43, 60,30, 97,50, 132,28, 196,49, 196,87, 0,87)
        shape(if (blue) 0x6a9ea6 else if (dusk) 0xa87560 else 0x6aa38e, 0,53, 38,35, 80,49, 97,57, 137,22, 169,41, 196,31, 196,87, 0,87)
        if (!blue && !dusk) shape(0xf1efd5, 113,43, 137,22, 162,37, 147,33, 150,40, 138,29, 133,36, 129,34)
        shape(if (dusk) 0x836253 else 0x417e70, 0,32, 37,47, 69,52, 99,63, 136,49, 158,45, 196,39, 196,87, 0,87)
        if (blue || dusk) {
            rect(0f, 58f, 196f, 88f, if (dusk) 0xddac7f else 0x7db5b5)
            for (n in 0..5) {
                val left = x - 17 + 2 * n + if (n % 2 == 0) 4 else 0
                val y = 59.5f + n * 4.5f
                rect(left, y, left + 23f - n * 2f, y + 1.4f, 0xffedbc, 1f)
            }
        } else {
            shape(if (pack) 0xe8bd78 else 0x8db675, 0,72, 42,67, 78,58, 122,56, 166,64, 196,73, 196,87, 0,87)
            if (!pack) {
                path.reset()
                path.moveTo(73f,87f)
                path.cubicTo(70f,74f,145f,76f,95f,64f)
                path.quadTo(74f,58f,111f,55f)
                path.quadTo(83f,60f,110f,63f)
                path.cubicTo(160f,72f,103f,78f,99f,87f)
                color(0xf8d99c)
                canvas.drawPath(path,paint)
            }
        }
        val pine = if (dusk) 0x514941 else 0x205b4e
        fun tree(left: Int, y: Int, k: Float) {
            val pin = canvas.save()
            canvas.translate(left.toFloat(), y.toFloat())
            canvas.scale(k, k)
            shape(pine, 0,0, -7,18, -4,16, -11,29, -7,27, -16,43, -2,40, -2,49, 2,49, 2,40, 16,43, 7,27, 11,29, 4,16, 7,18)
            canvas.restoreToCount(pin)
        }
        shape(pine, 0,54, 35,62, 56,73, 85,87, 0,87)
        shape(pine, 196,49, 156,66, 118,87, 196,87)
        tree(9, 8, 1.42f)
        tree(27, 28, 1.04f)
        tree(46, 47, 0.63f)
        tree(171, 31, 0.86f)
        tree(190, 15, 1.22f)
        if (pack) {
            val savePack = canvas.save()
            canvas.rotate(-7f, 98f, 47f)
            rect(87f, 9f, 108f, 19f, 0x62432b, 4f)
            rect(91f, 12f, 104f, 18f, 0xf5deaa, 2f)
            rect(67f, 36f, 128f, 69f, 0x815038, 7f)
            rect(73f, 16f, 122f, 76f, 0xbc653c, 9f)
            rect(73f, 16f, 121f, 71f, 0xe99449, 9f)
            rect(74f, 16f, 121f, 39f, 0xf5b765, 6f)
            for (i in listOf(81f,109f)) {
                rect(i, 16f, i + 4, 47f, 0x694831, 2f)
                rect(i-1f, 34f, i+5f, 38f, 0xffde98)
            }
            rect(79f, 48f, 116f, 68f, 0xbd6037, 4f)
            rect(80f, 48f, 115f, 66f, 0xe88141, 4f)
            rect(82f, 52f, 113f, 54f, 0x72462b)
            rect(86f, 52f, 89f, 58f, 0xffde98, 1f)
            canvas.restoreToCount(savePack)
        }
        if (blue) {
            shape(0xffedc1, 64,40, 64,64, 51,62)
            shape(0xffd98a, 67,47, 77,63, 67,63)
            shape(0x824d37, 50,64, 78,64, 74,68, 55,68)
        }
        if (dusk) {
            rect(66f, 36f, 94f, 63f, 0x754837)
            rect(59f, 41f, 83f, 64f, 0xffd99a)
            shape(0x914632, 54,41, 71,27, 99,40, 83,43)
            rect(66f, 49f, 75f, 64f, 0x79412f)
            rect(86f, 47f, 91f, 53f, 0xffce68)
        }
        canvas.restoreToCount(saved)
    }
}
