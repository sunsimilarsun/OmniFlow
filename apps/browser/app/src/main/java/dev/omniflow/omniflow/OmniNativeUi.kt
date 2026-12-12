package dev.omniflow.omniflow

import android.content.Context
import android.content.res.Configuration
import android.graphics.*
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.*

/** Native glass palette. Opaque-enough fallback remains readable without system blur. */
data class OmniPalette(val dark: Boolean) {
    private fun c(light: String, night: String) = Color.parseColor(if (dark) night else light)
    val screen = c("#f7f8f5", "#1b2523")
    val panel = c("#ffffff", "#1f2928")
    val text = c("#1b2424", "#eff3ef")
    val secondary = c("#536461", "#bac5bf")
    val muted = c("#6d7e76", "#a3b5aa")
    val line = c("#e4e9e5", "#33413d")
    val strongLine = c("#cdd7d1", "#566960")
    val accent = c("#214a45", "#d7e9de")
    val accentSoft = c("#e7efea", "#35483f")
    val wash = c("#edf2ee", "#23332d")
    val glass = c("#f5ffffff", "#f523302c")
    val glassHighlight = c("#ffffffff", "#ff33463e")
    val glassBlur = c("#d9ffffff", "#df23302c")
    val backdrop = c("#243d5a4a", "#66202d27")
    val fallbackBackdrop = c("#493d5a4a", "#99202d27")
    companion object {
        fun current(context: Context): OmniPalette {
            val system = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
                Configuration.UI_MODE_NIGHT_YES
            val dark = when (BrowserPreferences(context).theme) {
                "light" -> false
                "dark" -> true
                else -> system
            }
            return OmniPalette(dark)
        }
    }
}

object OmniNativeUi {
    fun dp(context: Context, value: Int) = (value * context.resources.displayMetrics.density + .5f).toInt()
    fun background(context: Context, color: Int, radius: Int, border: Int? = null): GradientDrawable =
        GradientDrawable().apply {
            setColor(color); cornerRadius = dp(context, radius).toFloat()
            if (border != null) setStroke(dp(context, 1), border)
        }
    fun glassBackground(context: Context, palette: OmniPalette, radius: Int,
                        blurred: Boolean): GradientDrawable = GradientDrawable(
        GradientDrawable.Orientation.TL_BR,
        intArrayOf(if (blurred) palette.glassBlur else palette.glassHighlight,
            if (blurred) palette.glassBlur else palette.glass)
    ).apply {
        cornerRadius = dp(context, radius).toFloat()
        setStroke(dp(context, 1), palette.strongLine)
    }
    fun label(context: Context, text: String, size: Float, color: Int) = TextView(context).apply {
        this.text = text; textSize = size; setTextColor(color)
    }
    fun iconButton(context: Context, glyph: String, label: String, p: OmniPalette,
                   onClick: () -> Unit) = ImageButton(context).apply {
        contentDescription = label
        setImageDrawable(OmniGlyph(glyph, p.text))
        scaleType = ImageView.ScaleType.FIT_CENTER
        setPadding(dp(context, 12), dp(context, 12), dp(context, 12), dp(context, 12))
        background = OmniNativeUi.background(context, Color.TRANSPARENT, 13)
        minimumWidth = dp(context, 48); minimumHeight = dp(context, 48)
        setOnClickListener { onClick() }
    }
}

/** Small built-in line-icon pack. No network, embedded font, or remote code. */
class OmniGlyph(private val name: String, private val tint: Int): Drawable() {
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = tint; style = Paint.Style.STROKE; strokeWidth = 1.7f
        strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    override fun draw(canvas: Canvas) {
        val checkpoint = canvas.save()
        val side = minOf(bounds.width(), bounds.height()).toFloat()
        canvas.translate(bounds.left + (bounds.width() - side) / 2f,
            bounds.top + (bounds.height() - side) / 2f)
        canvas.scale(side / 24f, side / 24f)
        fun line(x: Float, y: Float, a: Float, b: Float) = canvas.drawLine(x,y,a,b,pen)
        fun path(vararg v: Float) { val p=Path(); p.moveTo(v[0],v[1]); var i=2
            while(i<v.size){p.lineTo(v[i],v[i+1]);i+=2}; canvas.drawPath(p,pen) }
        when(name) {
            "search" -> { canvas.drawCircle(10.5f,10.5f,6.5f,pen);line(16f,16f,21f,21f) }
            "back" -> path(15f,4f,7f,12f,15f,20f)
            "forward" -> path(9f,4f,17f,12f,9f,20f)
            "close" -> {line(5f,5f,19f,19f);line(19f,5f,5f,19f)}
            "play" -> path(8f,4f,21f,12f,8f,20f,8f,4f)
            "pause" -> {line(8f,5f,8f,19f);line(16f,5f,16f,19f)}
            "shield" -> path(12f,2f,20f,6f,19f,16f,12f,22f,5f,16f,4f,6f,12f,2f)
            "sparkle", "zap" -> path(12f,2f,15f,9f,22f,12f,15f,15f,12f,22f,9f,15f,2f,12f,9f,9f,12f,2f)
            "grid", "app" -> for(y in listOf(3f,14f))for(x in listOf(3f,14f))canvas.drawRoundRect(x,y,x+7f,y+7f,1.5f,1.5f,pen)
            "sliders" -> {for(y in listOf(6f,12f,18f))line(3f,y,21f,y)
                canvas.drawCircle(8f,6f,2f,pen);canvas.drawCircle(16f,12f,2f,pen);canvas.drawCircle(10f,18f,2f,pen)}
            "menu" -> for(y in listOf(5f,12f,19f)) line(4f,y,20f,y)
            "calculator" -> {canvas.drawRoundRect(5f,2f,19f,22f,2f,2f,pen)
                canvas.drawRect(8f,5f,16f,9f,pen)
                for(y in listOf(13f,17f))for(x in listOf(9f,15f))canvas.drawCircle(x,y,.7f,pen)}
            "shortcut" -> {path(4f,18f,4f,8f,15f,8f);path(11f,4f,16f,8f,11f,12f)
                line(9f,20f,20f,20f)}
            "theme" -> {canvas.drawCircle(12f,12f,9f,pen);canvas.drawArc(3f,3f,21f,21f,90f,180f,false,pen)
                line(12f,3f,12f,21f)}
            "settings" -> {canvas.drawCircle(12f,12f,7f,pen);canvas.drawCircle(12f,12f,3f,pen)
                for (angle in 0 until 360 step 45) { val t=canvas.save();canvas.rotate(angle.toFloat(),12f,12f);line(12f,1f,12f,4f);canvas.restoreToCount(t) }}
            "compass" -> {canvas.drawCircle(12f,12f,9f,pen);path(16f,8f,13f,13f,8f,16f,11f,11f,16f,8f)}
            "chat" -> {canvas.drawRoundRect(3f,3f,21f,18f,4f,4f,pen);path(6f,18f,3f,22f,11f,18f)}
            "todo" -> {canvas.drawRoundRect(4f,4f,20f,20f,3f,3f,pen);path(7f,12f,10f,15f,17f,8f)}
            "bookmark", "article" -> path(5f,3f,19f,3f,19f,22f,12f,17f,5f,22f,5f,3f)
            "clock", "calendar" -> {canvas.drawCircle(12f,12f,9f,pen);path(12f,6f,12f,12f,16f,14f)}
            "user", "contact" -> {canvas.drawCircle(12f,7f,4f,pen);canvas.drawArc(4f,13f,20f,27f,180f,180f,false,pen)}
            "refresh" -> {canvas.drawArc(4f,4f,20f,20f,30f,300f,false,pen);path(16f,4f,21f,4f,21f,9f)}
            "download" -> {path(12f,3f,12f,16f);path(7f,11f,12f,16f,17f,11f);line(5f,21f,19f,21f)}
            "home" -> {path(2f,11f,12f,3f,22f,11f);path(5f,10f,5f,21f,19f,21f,19f,10f)}
            "list", "reader" -> for(y in listOf(5f,12f,19f)){line(3f,y,5f,y);line(9f,y,21f,y)}
            "rss" -> {canvas.drawCircle(5f,19f,1f,pen);canvas.drawArc(-4f,10f,14f,28f,270f,90f,false,pen);canvas.drawArc(-11f,3f,21f,35f,270f,90f,false,pen)}
            else -> {canvas.drawCircle(12f,12f,9f,pen);line(3f,12f,21f,12f)
                canvas.drawOval(8f,3f,16f,21f,pen)}
        }
        canvas.restoreToCount(checkpoint)
    }
    override fun setAlpha(alpha: Int) { pen.alpha=alpha;invalidateSelf() }
    override fun setColorFilter(filter: ColorFilter?) { pen.colorFilter=filter;invalidateSelf() }
    @Deprecated("Opacity is not used") override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/** A tap between floating cards dismisses; a scroll must never dismiss. */
// Created only in code with the owning panel's required dismissal callback, never inflated from XML.
@android.annotation.SuppressLint("ViewConstructor")
class FloatingResultScroll(context: Context, private val dismiss: () -> Unit): ScrollView(context) {
    private var downX=0f;private var downY=0f;private var moved=false;private var blank=false
    private val slop=ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private fun interactive(v: View, rawX: Float, rawY: Float): Boolean {
        if(v.visibility!=View.VISIBLE)return false
        val r=Rect();if(!v.getGlobalVisibleRect(r)||!r.contains(rawX.toInt(),rawY.toInt()))return false
        if(v!==this&&v.isClickable)return true
        if(v is ViewGroup)for(i in 0 until v.childCount)if(interactive(v.getChildAt(i),rawX,rawY))return true
        return false
    }
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        when(event.actionMasked){
            MotionEvent.ACTION_DOWN -> {downX=event.rawX;downY=event.rawY;moved=false;blank=!interactive(this,event.rawX,event.rawY)}
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> {moved=true;blank=false}
            MotionEvent.ACTION_MOVE -> if(!browserConsumesTap(event.rawX-downX,event.rawY-downY,slop))moved=true
            MotionEvent.ACTION_UP -> if(blank&&!moved&&browserConsumesTap(event.rawX-downX,event.rawY-downY,slop)) {
                val cancel=MotionEvent.obtain(event);cancel.action=MotionEvent.ACTION_CANCEL
                super.dispatchTouchEvent(cancel);cancel.recycle();performClick();dismiss();return true
            }
        }
        return super.dispatchTouchEvent(event)
    }
    override fun performClick(): Boolean = super.performClick()
}

private fun browserConsumesTap(dx: Float, dy: Float, slop: Float): Boolean =
    slop >= 0 && dx * dx + dy * dy <= slop * slop
