package dev.omniflow.omniflow

import android.content.Context
import android.content.res.Configuration
import android.content.res.ColorStateList
import android.os.Build
import android.graphics.*
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.Window
import android.view.WindowInsetsController
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.*

/** Search glass: translucent over the previous window; fallback stays legible without blur. */
data class OmniPalette(val dark: Boolean) {
    private fun c(light: String, night: String) = Color.parseColor(if (dark) night else light)
    // ── Surfaces ──
    val surface = c("#f4f7fa", "#171e24")
    val card = c("#ffffff", "#212b33")
    // ── Text ──
    val text = c("#1a2a34", "#edf2f5")
    val textSecondary = c("#54666f", "#b0c0c8")
    val textMuted = c("#7d909a", "#8da0ab")
    // ── Borders ──
    val border = c("#e0e8ee", "#374550")
    val borderStrong = c("#c8d5df", "#506068")
    // ── Accent ──
    val accent = c("#2d6e55", "#6bc49a")
    val accentSoft = c("#e4f2eb", "#263d34")
    val onAccent = c("#ffffff", "#111c18")
    // ── Semantic ──
    val destructive = c("#c44842", "#f0a09a")
    val warn = c("#c48c3a", "#f0d090")
    val wash = c("#eaf0f5", "#29383f")
    // ── Glass / Frosted ──
    val glass = c("#c0ffffff", "#a83e5060")
    val glassFocused = c("#e0ffffff", "#c04a6070")
    val glassBlur = c("#90ffffff", "#8a3e5060")
    // ── Backdrops ──
    val backdrop = c("#20f0f4f8", "#28303c48")
    val fallbackBackdrop = c("#66f5f8fc", "#7044515d")
    val pageBackdrop = c("#85f7f9fd", "#96415160")
    val pageFallbackBackdrop = c("#d9f7f9fd", "#d93b4b59")

    // ── Legacy aliases (eases migration; prefer semantic names in new code) ──
    @Deprecated("Use surface") val screen get() = surface
    @Deprecated("Use card") val panel get() = card
    @Deprecated("Use textSecondary") val secondary get() = textSecondary
    @Deprecated("Use textMuted") val muted get() = textMuted
    @Deprecated("Use border") val line get() = border
    @Deprecated("Use borderStrong") val strongLine get() = borderStrong
    @Deprecated("Use glassFocused") val glassHighlight get() = glassFocused

    companion object {
        fun current(context: Context, mode: OmniThemeMode = OmniUiPreferences.peek().theme): OmniPalette {
            val system = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
                Configuration.UI_MODE_NIGHT_YES
            return OmniPalette(mode.isDark(system))
        }
    }
}

object OmniNativeUi {
    /** Match system status/navigation icon contrast to the Search appearance. */
    fun applySystemBarContrast(window: Window, dark: Boolean) {
        // Some settings pages apply appearance before setContentView. PhoneWindow's
        // API 30+ insetsController getter dereferences its decor, so install it first.
        val decor = window.decorView
        if (Build.VERSION.SDK_INT >= 30) {
            val lightAppearance = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window.insetsController?.setSystemBarsAppearance(
                if (dark) 0 else lightAppearance, lightAppearance)
        } else {
            var mask = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
            if (Build.VERSION.SDK_INT >= 26) mask = mask or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            decor.systemUiVisibility =
                (decor.systemUiVisibility and mask.inv()) or
                    (if (dark) 0 else mask)
        }
    }

    fun styleGlassInput(context: Context, field: EditText, palette: OmniPalette) {
        field.setTextColor(palette.text)
        field.setHintTextColor(palette.muted)
        field.background = glassBackground(context, palette, 16, false)
        field.setPadding(dp(context, 14), dp(context, 8),
            dp(context, 14), dp(context, 8))
    }

    fun styleGlassButton(context: Context, button: Button, palette: OmniPalette) {
        button.isAllCaps = false
        button.setTextColor(palette.text)
        button.background = interactiveGlassBackground(context, palette, 16, false)
        button.minimumHeight = dp(context, 48)
    }

    fun tintGlassSwitch(toggle: Switch, palette: OmniPalette) {
        // Vendor Switch drawables can throw during dynamic tinting.
        // Keep the platform control functional even if the glass tint fails.
        runCatching {
            toggle.thumbTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(palette.accent, palette.muted))
            toggle.trackTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(palette.accentSoft, palette.glass))
        }
    }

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
            palette.glass)
    ).apply {
        cornerRadius = dp(context, radius).toFloat()
        setStroke(dp(context, 1), if (palette.dark) Color.argb(28, 255, 255, 255)
            else Color.argb(196, 255, 255, 255))
    }

    /** Rounded press/focus feedback with the same glass as surrounding cards. */
    fun interactiveGlassBackground(context: Context, palette: OmniPalette, radius: Int,
                                   blurred: Boolean): Drawable = RippleDrawable(
        feedbackColor(palette), glassBackground(context, palette, radius, blurred),
        background(context, Color.WHITE, radius))

    /** Transparent at rest, so Dock and icon actions never acquire a selected fill. */
    fun touchFeedback(context: Context, palette: OmniPalette, radius: Int): Drawable =
        RippleDrawable(feedbackColor(palette), null, background(context, Color.WHITE, radius))

    private fun feedbackColor(palette: OmniPalette): ColorStateList = ColorStateList.valueOf(
        Color.argb(if (palette.dark) 40 else 28, Color.red(palette.accent),
            Color.green(palette.accent), Color.blue(palette.accent)))

    fun label(context: Context, text: String, size: Float, color: Int) = TextView(context).apply {
        this.text = text; textSize = size; setTextColor(color)
    }
    fun iconButton(context: Context, glyph: String, label: String, p: OmniPalette,
                   onClick: () -> Unit) = ImageButton(context).apply {
        contentDescription = label
        setImageDrawable(OmniGlyph(glyph, p.text))
        scaleType = ImageView.ScaleType.FIT_CENTER
        setPadding(dp(context, 12), dp(context, 12), dp(context, 12), dp(context, 12))
        background = touchFeedback(context, p, 16)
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
            "google" -> { pen.strokeWidth = 2.7f
                canvas.drawArc(4.5f,4.5f,19f,19f,38f,305f,false,pen)
                path(12f,12f,19.5f,12f,19.5f,17f) }
            "bing", "bilibili", "zhihu" -> { pen.style = Paint.Style.FILL
                pen.textSize = if (name == "zhihu") 17f else 18f
                pen.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                canvas.drawText(if (name == "zhihu") "知" else "B", 5.2f, 18f, pen) }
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
            "layers" -> {path(12f,3f,21f,8f,12f,13f,3f,8f,12f,3f)
                path(3f,13f,12f,18f,21f,13f);path(3f,18f,12f,23f,21f,18f)}
            "more" -> { pen.style = Paint.Style.FILL
                for (x in listOf(5f,12f,19f)) canvas.drawCircle(x,12f,1.6f,pen) }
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
class FloatingResultScroll(context: Context, private val dismiss: () -> Unit): ScrollView(context) {
    /** Includes pointer-down and fling settling, so asynchronous ranks cannot move a tap target. */
    var interactionActive = false
        private set
    var onInteractionSettled: (() -> Unit)? = null
    private var pointerDown = false
    private val settled = Runnable {
        if (!pointerDown && interactionActive) {
            interactionActive = false
            onInteractionSettled?.invoke()
        }
    }
    /** A paused window may never receive the pointer's terminal event. Do not replay a gesture on resume. */
    internal fun resetInteraction() {
        removeCallbacks(settled)
        pointerDown = false
        interactionActive = false
        moved = true
        blank = false
    }
    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        if (interactionActive) { removeCallbacks(settled); postDelayed(settled, 140) }
    }
    override fun onDetachedFromWindow() {
        removeCallbacks(settled); pointerDown = false; interactionActive = false
        super.onDetachedFromWindow()
    }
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
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> { pointerDown = true; interactionActive = true; removeCallbacks(settled) }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { pointerDown = false; postDelayed(settled, 140) }
        }
        when(event.actionMasked){
            MotionEvent.ACTION_DOWN -> {downX=event.rawX;downY=event.rawY;moved=false;blank=!interactive(this,event.rawX,event.rawY)}
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> {moved=true;blank=false}
            MotionEvent.ACTION_MOVE -> if(!SearchLayoutPolicy.consumesTap(event.rawX-downX,event.rawY-downY,slop))moved=true
            MotionEvent.ACTION_UP -> if(blank&&!moved&&SearchLayoutPolicy.consumesTap(event.rawX-downX,event.rawY-downY,slop)) {
                val cancel=MotionEvent.obtain(event);cancel.action=MotionEvent.ACTION_CANCEL
                super.dispatchTouchEvent(cancel);cancel.recycle();performClick();dismiss();return true
            }
        }
        return super.dispatchTouchEvent(event)
    }
    override fun performClick(): Boolean = super.performClick()
}
