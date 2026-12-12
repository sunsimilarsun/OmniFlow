package dev.omniflow.omniflow

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.ColorFilter
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView

/** v0.12 player surface. One video view, one play control, one list/download entry. */
@OptIn(UnstableApi::class)
internal class MediaPlayerPanel(
    private val activity: Activity,
    private val action: (String) -> Unit,
    private val seek: (Int) -> Unit,
) : FrameLayout(activity) {
    private val bg = Color.rgb(16, 24, 23)
    private val panel = Color.rgb(27, 40, 35)
    private val fg = Color.rgb(246, 250, 248)
    private val muted = Color.rgb(167, 190, 177)
    private val accent = Color.rgb(83, 184, 139)
    private val line = Color.rgb(56, 81, 69)
    private fun dp(n: Int) = (n * resources.displayMetrics.density + .5f).toInt()
    private fun label(value: String, sp: Float = 14f, color: Int = fg) = TextView(context).apply {
        text = value; textSize = sp; setTextColor(color)
    }
    private fun round(color: Int, radius: Int, border: Int? = null) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radius).toFloat()
        if (border != null) setStroke(dp(1), border)
    }
    private fun button(text: String, callback: () -> Unit) = label(text, 13f).apply {
        gravity = Gravity.CENTER; minimumHeight = dp(48); setPadding(dp(10), dp(8), dp(10), dp(8))
        background = round(panel, 12, line); isFocusable = true; setOnClickListener { callback() }
    }
    private fun image(key: String, description: String, callback: () -> Unit) = ImageButton(context).apply {
        contentDescription = description; setImageDrawable(PlayerGlyph(key, fg))
        setPadding(dp(13), dp(13), dp(13), dp(13)); background = round(panel, 13, line)
        minimumWidth = dp(48); minimumHeight = dp(48); setOnClickListener { callback() }
    }
    // XML custom Media3 views must resolve through the signed module loader;
    // Android's Activity base context still belongs to Core's APK classloader.
    // ContextThemeWrapper clones its inflater into this context and inherits
    // the actual host Resources/theme; no alternate resource table is invented.
    private val mediaViewContext = MediaModuleViewContext(context,
        requireNotNull(PlayerView::class.java.classLoader))
    val videoView = PlayerView(mediaViewContext).apply {
        useController = false
        setKeepContentOnPlayerReset(true) // Pausing may release a cache loader while retaining this frame.
        setBackgroundColor(Color.BLACK)
    }
    private val stage = FrameLayout(context)
    private val header = LinearLayout(context)
    private val heading = label("媒体播放器", 16f)
    private val back = image("back", "返回媒体入口") { action("back") }
    private val returnWeb = button("返回网页") { action("return_web") }
    private val audioReturnWeb = button("返回网页") { action("return_web") }
    private var browserEntry = false
    private val origin = label("", 12f, muted)
    private val body = ScrollView(context)
    private val details = LinearLayout(context)
    private val title = label("", 18f)
    private val subtitle = label("", 12f, muted)
    private val play = image("play", "播放") { action("play"); showControls() }
    private val stageState = label("准备播放…", 12f, muted)
    private val format = label("", 12f).apply { setPadding(dp(8), dp(4), dp(8), dp(4)); background = round(panel, 8) }
    private val transport = LinearLayout(context)
    private val timeline = SeekBar(context).apply { max = 1000; progressTintList = ColorStateList.valueOf(accent); thumbTintList = ColorStateList.valueOf(accent); contentDescription = "播放进度" }
    private val elapsed = label("00:00", 12f, muted)
    private val duration = label("--:--", 12f, muted)
    private val bufferLabel = label("当前播放缓冲尚未就绪", 11f, muted)
    private val previous = button("−10 秒") { action("seek_back") }
    private val next = button("+10 秒") { action("seek_forward") }
    private val speed = button("1.0× 倍速") { action("speed") }
    private val summary = label("尚未开始保存", 13f)
    private val summaryDetail = label("点击「保存」，缓存完成后自动生成文件", 12f, muted)
    private val cacheControl = button("缓存管理") { action("cache") }
    private val bar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100; progressTintList = ColorStateList.valueOf(accent) }
    private val fullFooter = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(5), dp(16), dp(8)); setBackgroundColor(0xC0101817.toInt()) }
    private val fullBack = image("back", "退出全屏") { action("back") }
    private val fullList = image("list", "播放列表") { action("playlist"); showControls() }
    private var audio = false
    private val audioSurface = AudioPlayerSurface(activity, action, seek)
    private var mode = PlayerDisplayMode.NORMAL
    private var controlsShown = true
    private var playing = false
    private var dragging = false
    private val hideControls = Runnable {
        if (playing && mode != PlayerDisplayMode.NORMAL && mode != PlayerDisplayMode.PIP &&
            !(context.getSystemService(Context.ACCESSIBILITY_SERVICE) as android.view.accessibility.AccessibilityManager).isTouchExplorationEnabled) {
            controlsShown = false; applyControlVisibility()
        }
    }
    init {
        setBackgroundColor(bg)
        stage.background = round(Color.BLACK, 18, line); stage.clipToOutline = true
        stage.addView(videoView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        stage.addView(play, LayoutParams(dp(64), dp(64), Gravity.CENTER))
        stage.addView(stageState, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM).apply { bottomMargin = dp(15) })
        stage.addView(format, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply { topMargin = dp(12); rightMargin = dp(12) })
        val toggleControls=View.OnClickListener { controlsShown = !controlsShown; applyControlVisibility(); if (controlsShown) scheduleHide() }
        stage.setOnClickListener(toggleControls);videoView.setOnClickListener(toggleControls)
        addView(stage)
        header.orientation = LinearLayout.HORIZONTAL; header.gravity = Gravity.CENTER_VERTICAL
        header.setPadding(dp(14), dp(4), dp(14), dp(4))
        header.addView(back, LinearLayout.LayoutParams(dp(48), dp(48)))
        val headText = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(10), 0, 0, 0) }
        heading.maxLines = 1; origin.maxLines = 1; origin.ellipsize = android.text.TextUtils.TruncateAt.END
        headText.addView(heading); headText.addView(origin)
        header.addView(headText, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        header.addView(returnWeb); returnWeb.visibility = View.GONE; addView(header)
        details.orientation = LinearLayout.VERTICAL; details.setPadding(dp(18), dp(16), dp(18), dp(25))
        title.maxLines = 3; subtitle.setPadding(0, dp(8), 0, dp(6))
        details.addView(title); details.addView(subtitle)
        transport.orientation = LinearLayout.VERTICAL
        transport.addView(timeline, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(40)))
        val times = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        times.addView(elapsed, LinearLayout.LayoutParams(0, dp(24), 1f)); duration.gravity = Gravity.END; times.addView(duration, LinearLayout.LayoutParams(0, dp(24), 1f))
        transport.addView(times)
        transport.addView(bufferLabel)
        val seekRow = LinearLayout(context).apply { gravity = Gravity.CENTER; setPadding(0, dp(6), 0, dp(8)) }
        seekRow.addView(previous, LinearLayout.LayoutParams(dp(75), dp(48)))
        seekRow.addView(label("点击画面显示或隐藏控制；按钮播放或暂停", 12f, muted).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(0, dp(48), 1f))
        seekRow.addView(next, LinearLayout.LayoutParams(dp(75), dp(48))); transport.addView(seekRow); details.addView(transport)
        details.addView(label("播放操作", 12f, muted).apply { setPadding(0, dp(10), 0, dp(9)) })
        val operations = LinearLayout(context)
        val defs = listOf(Triple("landscape", "全屏", "expand"), Triple("playlist", "列表", "list"),
            Triple("save", "保存", "download"), Triple("portrait", "竖屏全屏", "portrait"), Triple("pip", "画中画", "pip"))
        defs.forEach { (id, caption, glyph) ->
            val cell = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; isFocusable = true
                contentDescription = caption; minimumHeight = dp(78); setOnClickListener { action(id) }
            }
            val visual = ImageView(context).apply { setImageDrawable(PlayerGlyph(glyph, fg)); setPadding(dp(11), dp(11), dp(11), dp(11)); background = round(Color.rgb(38,53,46),13,line); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
            cell.addView(visual, LinearLayout.LayoutParams(dp(44), dp(44)))
            cell.addView(label(caption, 12f, muted).apply { gravity = Gravity.CENTER; maxLines = 2; setPadding(0, dp(5), 0, 0); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO })
            operations.addView(cell, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        }
        details.addView(operations)
        details.addView(speed, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(48)).apply { topMargin = dp(10); bottomMargin = dp(12) })
        val tracks = LinearLayout(context)
        tracks.addView(button("音轨 / 字幕 / 清晰度") { action("tracks") }, LinearLayout.LayoutParams(0, dp(48), 1f))
        tracks.addView(button("外部播放器") { action("external") }, LinearLayout.LayoutParams(0, dp(48), 1f))
        details.addView(tracks)
        val card = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(13), dp(13), dp(13), dp(13)); background = round(panel,16,line); isClickable = false }
        card.addView(summary); summaryDetail.setPadding(0, dp(6), 0, dp(9)); card.addView(summaryDetail)
        card.addView(bar, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(5))); details.addView(card)
        val cacheActions = LinearLayout(context).apply { setPadding(0, dp(10), 0, 0) }
        cacheActions.addView(cacheControl, LinearLayout.LayoutParams(0, dp(48), 1f))
        cacheActions.addView(button("复制链接") { action("copy") }, LinearLayout.LayoutParams(0, dp(48), 1f))
        cacheActions.addView(button("更多") { action("download") }, LinearLayout.LayoutParams(0, dp(48), 1f))
        details.addView(cacheActions)
        details.addView(label("播放暂停或退出页面后，已启动的完整缓存和保存任务继续。", 12f, muted).apply { setPadding(0, dp(14), 0, 0) })
        body.addView(details); addView(body)
        addView(fullFooter, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM)); fullFooter.visibility = View.GONE
        addView(fullBack, LayoutParams(dp(48), dp(48), Gravity.TOP or Gravity.START).apply { leftMargin = dp(12); topMargin = dp(12) }); fullBack.visibility = View.GONE
        addView(fullList, LayoutParams(dp(48), dp(48), Gravity.TOP or Gravity.END).apply { rightMargin=dp(12);topMargin=dp(12) }); fullList.visibility=View.GONE
        addView(audioSurface, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)); audioSurface.visibility = View.GONE
        addView(audioReturnWeb, LayoutParams(LayoutParams.WRAP_CONTENT, dp(48), Gravity.TOP or Gravity.END).apply { rightMargin = dp(12); topMargin = dp(8) })
        audioReturnWeb.visibility = View.GONE
        timeline.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onStartTrackingTouch(seekBar: SeekBar) { dragging = true; removeCallbacks(hideControls) }
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                // Keyboard and accessibility actions have no touch-up callback.
                if (fromUser && !dragging && seekBar.isEnabled) {
                    seek(progress)
                    showControls()
                }
            }
            override fun onStopTrackingTouch(seekBar: SeekBar) { dragging = false; seek(seekBar.progress); scheduleHide() }
        })
    }
    fun setItem(item: MediaPlaylistStore.Item) {
        audio = item.isAudio()
        title.text = item.displayTitle(); origin.text = item.originLabel()
        format.text = item.kind.ifBlank { "媒体" }
        audioSurface.setItem(item)
        audioSurface.visibility = if (audio) View.VISIBLE else View.GONE
        audioReturnWeb.visibility = if (audio && browserEntry) View.VISIBLE else View.GONE
        stage.visibility = if (audio) View.GONE else View.VISIBLE
        videoView.visibility = if (audio) View.GONE else View.VISIBLE
        if (audio) {
            header.visibility = View.GONE; body.visibility = View.GONE
            fullFooter.visibility = View.GONE; fullBack.visibility = View.GONE; fullList.visibility = View.GONE
        } else {
            setMode(mode)
        }
        requestLayout()
    }
    fun setBrowserEntry(value: Boolean) {
        browserEntry = value
        back.contentDescription = if (value) "返回网页" else "返回媒体入口"
        returnWeb.visibility = if (value) View.VISIBLE else View.GONE
        audioReturnWeb.visibility = if (audio && value) View.VISIBLE else View.GONE
        if (value) { cacheControl.text = "暂停缓存"; cacheControl.isEnabled = false }
    }
    fun setCacheActions(caption: String, enabled: Boolean) {
        cacheControl.text = caption
        cacheControl.isEnabled = enabled
        cacheControl.alpha = if (enabled) 1f else .5f
    }
    fun isAudioItem(): Boolean = audio
    fun setAudioQueue(position: Int, count: Int, previous: Boolean, next: Boolean, repeat: AudioRepeatMode) {
        audioSurface.setQueue(position, count, previous, next, repeat)
    }
    fun setAudioMini(minimized: Boolean) { audioSurface.setMini(minimized) }
    fun isAudioMini(): Boolean = audioSurface.isMini()
    fun render(s: PlayerUiSnapshot) {
        if (audio) { audioSurface.render(s); return }
        val justStarted = !playing && s.playing
        playing = s.playing
        val key = if (s.error.isNotEmpty()) "refresh" else if (s.wantsPlay && !s.ended) "pause" else "play"
        play.setImageDrawable(PlayerGlyph(key, fg)); play.isEnabled = !s.preparing
        play.contentDescription = if (s.error.isNotEmpty()) "重试当前资源" else if (key == "pause") "暂停" else "播放"
        stageState.text = s.message; subtitle.text = if (s.error.isNotEmpty()) s.error else s.cacheLabel
        videoView.keepScreenOn = s.playing
        elapsed.text = PlaybackMath.time(s.positionMs); duration.text = PlaybackMath.time(s.durationMs)
        val seekable = PlaybackMath.canSeek(s.durationMs, s.seekable)
        timeline.isEnabled = seekable && !s.preparing; previous.isEnabled = timeline.isEnabled; next.isEnabled = timeline.isEnabled
        if (!dragging) timeline.progress = PlaybackMath.toSlider(s.positionMs, s.durationMs)
        bufferLabel.text = "播放位置 ${PlaybackMath.time(s.positionMs)} · 当前缓冲至 ${PlaybackMath.time(s.bufferedPositionMs)}（非保存进度）"
        speed.text = "${s.speed}× 倍速"
        if (!s.playing || s.error.isNotEmpty()) { removeCallbacks(hideControls); controlsShown = true }
        applyControlVisibility(); if(justStarted) scheduleHide()
    }
    fun renderDownload(text: String, detail: String, percent: Int?, indeterminate: Boolean) {
        summary.text = "持久保存 · $text"; summaryDetail.text = detail
        bar.isIndeterminate = indeterminate; if (!indeterminate) bar.progress = percent?.coerceIn(0,100) ?: 0
        audioSurface.renderDownload(text, detail)
    }
    fun setMode(value: PlayerDisplayMode) {
        if (audio) {
            mode = PlayerDisplayMode.NORMAL
            audioSurface.visibility = View.VISIBLE
            stage.visibility = View.GONE; header.visibility = View.GONE; body.visibility = View.GONE
            fullFooter.visibility = View.GONE; fullBack.visibility = View.GONE; fullList.visibility = View.GONE
            return
        }
        stage.visibility = View.VISIBLE; videoView.visibility = View.VISIBLE
        if (value == PlayerDisplayMode.PIP_REQUESTED) return
        mode = value
        val full = mode == PlayerDisplayMode.LANDSCAPE || mode == PlayerDisplayMode.PORTRAIT
        val target = if (full) fullFooter else details
        if (transport.parent !== target) {
            (transport.parent as? ViewGroup)?.removeView(transport)
            if (full) target.addView(transport) else target.addView(transport, 2)
        }
        header.visibility = if (mode == PlayerDisplayMode.NORMAL) View.VISIBLE else View.GONE
        body.visibility = header.visibility
        stage.clipToOutline = mode == PlayerDisplayMode.NORMAL
        controlsShown = true; arrange(width - paddingLeft - paddingRight, height - paddingTop - paddingBottom); applyControlVisibility(); scheduleHide()
    }
    private fun applyControlVisibility() {
        val pip = mode == PlayerDisplayMode.PIP
        val show = !pip && controlsShown
        play.visibility = if (show) View.VISIBLE else View.GONE
        stageState.visibility = play.visibility
        format.visibility = if (mode == PlayerDisplayMode.NORMAL) View.VISIBLE else View.GONE
        val full = mode == PlayerDisplayMode.LANDSCAPE || mode == PlayerDisplayMode.PORTRAIT
        fullFooter.visibility = if (full && show) View.VISIBLE else View.GONE
        fullBack.visibility = fullFooter.visibility; fullList.visibility = fullFooter.visibility
    }
    private fun showControls() { controlsShown = true; applyControlVisibility(); scheduleHide() }
    private fun scheduleHide() { removeCallbacks(hideControls); if (playing) postDelayed(hideControls, 3000) }
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) { super.onSizeChanged(w,h,oldw,oldh); arrange(w-paddingLeft-paddingRight,h-paddingTop-paddingBottom) }
    private fun arrange(w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        if (audio) return
        if (mode == PlayerDisplayMode.NORMAL) {
            val headerHeight = dp(64)
            val videoHeight = minOf((w * 10f / 16).toInt(), (h * .43f).toInt()).coerceAtLeast(dp(110))
            stage.layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, videoHeight).apply { setMargins(dp(12),headerHeight,dp(12),0) }
            header.layoutParams = LayoutParams(LayoutParams.MATCH_PARENT,headerHeight)
            body.layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, (h-headerHeight-videoHeight).coerceAtLeast(0)).apply { topMargin = headerHeight+videoHeight }
        } else stage.layoutParams = LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.MATCH_PARENT)
    }
    fun sourceRect(): Rect = Rect().also { videoView.getGlobalVisibleRect(it) }
    fun sheet(title: String, message: String, rows: List<Pair<String, () -> Unit>>): Dialog {
        val dialog = Dialog(activity)
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        val container = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18),dp(18),dp(18),dp(24)); background = round(panel,24,line) }
        val head = LinearLayout(activity).apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(label(title,18f), LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT,1f))
        head.addView(image("close","关闭") { dialog.dismiss() }, LinearLayout.LayoutParams(dp(48),dp(48))); container.addView(head)
        container.addView(label(message,13f,muted).apply { setPadding(0,dp(8),0,dp(15)) })
        val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        rows.forEach { (caption, callback) -> list.addView(button(caption) { dialog.dismiss(); callback() }.apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.WRAP_CONTENT).apply { bottomMargin=dp(7) }) }
        container.addView(list, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.WRAP_CONTENT))
        // Scroll the title/message/actions together: a long message must not
        // consume the entire short-window budget before the actions appear.
        val scroll = ScrollView(activity).apply { addView(container); isFillViewport = false }
        dialog.setContentView(scroll); dialog.setCanceledOnTouchOutside(true)
        dialog.window?.apply { setBackgroundDrawableResource(android.R.color.transparent); setGravity(Gravity.BOTTOM) }
        dialog.show()
        val available = height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        val width = this.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        container.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        dialog.window?.setLayout(LayoutParams.MATCH_PARENT,
            minOf(container.measuredHeight, (available * .85f).toInt()).coerceAtLeast(dp(48)))
        return dialog
    }
    override fun onDetachedFromWindow() { removeCallbacks(hideControls); super.onDetachedFromWindow() }
}

/** Host resources/theme with only class lookup delegated to the signed module. */
internal class MediaModuleViewContext(base: Context, private val moduleLoader: ClassLoader) :
    android.view.ContextThemeWrapper(base, base.theme) {
    override fun getClassLoader(): ClassLoader = moduleLoader
}

internal class PlayerGlyph(private val key: String, color: Int) : Drawable() {
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color=color; style=Paint.Style.STROKE; strokeWidth=1.7f; strokeCap=Paint.Cap.ROUND; strokeJoin=Paint.Join.ROUND }
    override fun draw(c: Canvas) {
        val mark=c.save(); c.translate(bounds.left.toFloat(),bounds.top.toFloat());c.scale(bounds.width()/24f,bounds.height()/24f)
        fun path(vararg n: Float) { val p=Path();p.moveTo(n[0],n[1]);var i=2;while(i<n.size){p.lineTo(n[i],n[i+1]);i+=2};c.drawPath(p,pen) }
        when(key) {
            "expand" -> {path(8f,3f,3f,3f,3f,8f);path(16f,3f,21f,3f,21f,8f);path(3f,16f,3f,21f,8f,21f);path(16f,21f,21f,21f,21f,16f)}
            "portrait" -> {c.drawRoundRect(6f,2f,18f,22f,2f,2f,pen);path(10f,19f,14f,19f)}
            "pip" -> {c.drawRoundRect(2f,4f,22f,20f,2f,2f,pen);c.drawRoundRect(11f,12f,20f,18f,1f,1f,pen)}
            "previous" -> {path(6f,5f,6f,19f);path(19f,5f,8f,12f,19f,19f,19f,5f)}
            "next" -> {path(18f,5f,18f,19f);path(5f,5f,16f,12f,5f,19f,5f,5f)}
            "rewind" -> {path(12f,5f,3f,12f,12f,19f,12f,5f);path(21f,5f,12f,12f,21f,19f,21f,5f)}
            "fast_forward" -> {path(3f,5f,12f,12f,3f,19f,3f,5f);path(12f,5f,21f,12f,12f,19f,12f,5f)}
            "down" -> path(5f,9f,12f,16f,19f,9f)
            "more" -> {c.drawCircle(5f,12f,1.2f,pen);c.drawCircle(12f,12f,1.2f,pen);c.drawCircle(19f,12f,1.2f,pen)}
            else -> {c.restoreToCount(mark); MediaGlyph(key,pen.color).apply{bounds=this@PlayerGlyph.bounds}.draw(c);return}
        }
        c.restoreToCount(mark)
    }
    override fun setAlpha(alpha: Int) { pen.alpha=alpha;invalidateSelf() }
    override fun setColorFilter(colorFilter: ColorFilter?) { pen.colorFilter=colorFilter;invalidateSelf() }
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/**
 * Native audio presentation for the v0.13 design. No WebView, mock clock or second player.
 * All controls delegate to the activity's existing PlaybackSessionOwner.
 */
internal class AudioPlayerSurface(
    private val activity: Activity,
    private val action: (String) -> Unit,
    private val seek: (Int) -> Unit,
) : FrameLayout(activity) {
    private val palette = MediaPalette.current(activity)
    private fun dp(n: Int) = MediaNativeUi.dp(context, n)
    private fun bg(color: Int, radius: Int, outline: Int? = null) =
        MediaNativeUi.background(context, color, radius, outline)
    private fun text(value: String, sp: Float, color: Int = palette.text) =
        MediaNativeUi.label(context, value, sp, color)
    private fun icon(key: String, description: String, onClick: () -> Unit) = ImageButton(context).apply {
        contentDescription = description
        setImageDrawable(PlayerGlyph(key, palette.text))
        background = bg(Color.TRANSPARENT, 22)
        scaleType = ImageView.ScaleType.FIT_CENTER
        setPadding(dp(12), dp(12), dp(12), dp(12))
        minimumWidth = dp(48); minimumHeight = dp(48)
        setOnClickListener { onClick() }
    }
    private val full = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val scroller = ScrollView(context).apply { isFillViewport = false; clipToPadding = false }
    private val content = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(24), 0, dp(24), dp(28))
    }
    private val cover = FrameLayout(context).apply {
        background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
            intArrayOf(if (palette.dark) Color.rgb(62,88,77) else Color.rgb(222,232,216),
                if (palette.dark) Color.rgb(36,59,60) else Color.rgb(191,215,201))).apply {
            cornerRadius = dp(26).toFloat()
        }
        clipToOutline = true
    }
    private val coverMark = text("OMNIFLOW", 12f).apply { letterSpacing = .18f; setTypeface(null, android.graphics.Typeface.BOLD) }
    private val coverTitle = text("AUDIO", 36f).apply { setTypeface(null, android.graphics.Typeface.BOLD) }
    private val coverFoot = text("AUDIO  ·  MEDIA", 11f, palette.secondary).apply { letterSpacing = .09f }
    private val heading = text("音频播放", 15f).apply { gravity = Gravity.CENTER; setTypeface(null, android.graphics.Typeface.BOLD) }
    private val title = text("音频资源", 20f).apply { setTypeface(null, android.graphics.Typeface.BOLD); maxLines = 3 }
    private val subtitle = text("", 12f, palette.secondary).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END }
    private val status = text("准备播放…", 11f, palette.muted).apply { gravity = Gravity.CENTER }
    private val elapsed = text("00:00", 11f, palette.muted)
    private val duration = text("--:--", 11f, palette.muted).apply { gravity = Gravity.END }
    private val progress = SeekBar(context).apply {
        max = 1000
        contentDescription = "音频播放进度"
        progressTintList = ColorStateList.valueOf(palette.accent)
        thumbTintList = ColorStateList.valueOf(palette.accent)
    }
    private val previous = icon("previous", "上一首音频") { action("audio_prev") }
    private val backwards = icon("rewind", "后退15秒") { action("audio_seek_back") }
    private val play = icon("play", "播放音频") { action("play") }.apply {
        background = bg(palette.accent, 38)
        setImageDrawable(PlayerGlyph("play", palette.panel))
        setPadding(dp(17), dp(17), dp(17), dp(17))
    }
    private val forwards = icon("fast_forward", "前进15秒") { action("audio_seek_forward") }
    private val next = icon("next", "下一首音频") { action("audio_next") }
    private val speed = tool("1×", "倍速播放", "speed")
    private val timer = tool("定时", "定时关闭", "audio_timer")
    private val download = tool("下载", "保存音频", "download")
    private val queue = tool("队列", "播放队列", "playlist")
    private val source = text("", 12f, palette.secondary)
    private val note = text("音频由系统媒体会话继续播放。暂停下载后，播放仍可能按需联网；已保存媒体可以严格离线播放。", 11f, palette.muted)
    private val bufferInfo = text("", 11f, palette.muted)
    private val savedInfo = text("持久保存 · 尚无保存记录", 12f, palette.secondary)
    private val miniLayer = FrameLayout(context).apply { setBackgroundColor(palette.screen) }
    private val miniTitle = text("音频资源", 14f).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
    private val miniStatus = text("", 11f, palette.secondary)
    private val miniPlay = icon("play", "迷你播放器播放或暂停") { action("play") }
    private val miniProgress = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
        max = 1000; progressTintList = ColorStateList.valueOf(palette.accent)
        progressBackgroundTintList = ColorStateList.valueOf(palette.line)
    }
    private var minimized = false
    private var dragging = false
    private var displayTitle = ""
    private var queuePosition = 0
    private var queueCount = 0

    private fun tool(value: String, description: String, id: String): LinearLayout {
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            minimumHeight = dp(62)
            contentDescription = description
            isFocusable = true
            isClickable = true
            background = bg(Color.TRANSPARENT, 14)
            setOnClickListener { action(id) }
        }
        root.addView(text(value, 14f, palette.accent).apply {
            gravity = Gravity.CENTER
            setTypeface(null, android.graphics.Typeface.BOLD)
        }, LinearLayout.LayoutParams(-1, dp(27)))
        root.addView(text(description, 10f, palette.secondary).apply { gravity = Gravity.CENTER })
        return root
    }
    private fun column(label: String, value: String, id: String) = tool(value, label, id)
    init {
        setBackgroundColor(palette.screen)
        val bar = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(4), dp(12), dp(4))
        }
        bar.addView(icon("down", "收起到迷你播放器") { action("audio_collapse") },
            LinearLayout.LayoutParams(dp(48), dp(48)))
        bar.addView(heading, LinearLayout.LayoutParams(0, dp(48), 1f))
        bar.addView(icon("more", "音频详情与下载") { action("audio_more") },
            LinearLayout.LayoutParams(dp(48), dp(48)))
        full.addView(bar, LinearLayout.LayoutParams(-1, dp(58)))
        cover.addView(AudioCoverMotif(context, palette), LayoutParams(-1, -1))
        cover.addView(coverMark, LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply {
            topMargin = dp(20); leftMargin = dp(20)
        })
        cover.addView(coverTitle, LayoutParams(-2, -2, Gravity.CENTER))
        cover.addView(coverFoot, LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply {
            bottomMargin = dp(18); leftMargin = dp(20)
        })
        content.addView(cover, LinearLayout.LayoutParams(dp(222), dp(222)).apply {
            gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(11); bottomMargin = dp(25)
        })
        content.addView(title)
        subtitle.setPadding(0, dp(5), 0, dp(6)); content.addView(subtitle)
        progress.setPadding(0, 0, 0, 0)
        content.addView(progress, LinearLayout.LayoutParams(-1, dp(42)).apply { topMargin = dp(11) })
        val times = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        times.addView(elapsed, LinearLayout.LayoutParams(0, -2, 1f))
        times.addView(status, LinearLayout.LayoutParams(0, -2, 2f))
        times.addView(duration, LinearLayout.LayoutParams(0, -2, 1f))
        content.addView(times)
        content.addView(bufferInfo)
        val transport = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        for (button in listOf(previous, backwards)) transport.addView(button, LinearLayout.LayoutParams(0, dp(56), 1f))
        transport.addView(play, LinearLayout.LayoutParams(dp(64), dp(64)).apply { leftMargin = dp(5); rightMargin = dp(5) })
        for (button in listOf(forwards, next)) transport.addView(button, LinearLayout.LayoutParams(0, dp(56), 1f))
        content.addView(transport, LinearLayout.LayoutParams(-1, dp(88)).apply { topMargin = dp(9) })
        val tools = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        listOf(speed, timer, download, queue).forEach { tools.addView(it, LinearLayout.LayoutParams(0, -2, 1f)) }
        content.addView(tools, LinearLayout.LayoutParams(-1, -2))
        val divider = View(context).apply { setBackgroundColor(palette.line) }
        content.addView(divider, LinearLayout.LayoutParams(-1, dp(1)).apply { topMargin = dp(14) })
        content.addView(source.apply { setPadding(0, dp(19), 0, dp(10)) })
        content.addView(savedInfo)
        content.addView(note.apply { setPadding(0, dp(4), 0, 0) })
        scroller.addView(content, FrameLayout.LayoutParams(-1, -2))
        full.addView(scroller, LinearLayout.LayoutParams(-1, 0, 1f))
        addView(full, LayoutParams(-1, -1))

        val miniBack = icon("back", "返回完整播放器") { action("audio_expand") }
        val miniRow = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = bg(palette.panel, 18, palette.strongLine)
            elevation = dp(7).toFloat()
        }
        miniRow.addView(miniBack, LinearLayout.LayoutParams(dp(45), dp(48)))
        val copy = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        copy.addView(miniTitle); copy.addView(miniStatus)
        copy.setOnClickListener { action("audio_expand") }
        miniRow.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
        miniRow.addView(miniPlay, LinearLayout.LayoutParams(dp(48), dp(48)))
        miniLayer.addView(miniRow, LayoutParams(-1, dp(65), Gravity.BOTTOM).apply {
            leftMargin = dp(12); rightMargin = dp(12); bottomMargin = dp(23)
        })
        miniLayer.addView(miniProgress, LayoutParams(-1, dp(3), Gravity.BOTTOM).apply {
            leftMargin = dp(26); rightMargin = dp(26); bottomMargin = dp(23)
        })
        miniLayer.addView(text("当前音频 · 点击下方控件恢复播放器", 13f, palette.secondary).apply {
            gravity = Gravity.CENTER
        }, LayoutParams(-1, dp(40), Gravity.CENTER))
        addView(miniLayer, LayoutParams(-1, -1))
        miniLayer.visibility = View.GONE

        progress.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onStartTrackingTouch(bar: SeekBar) { dragging = true }
            override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) {
                if (fromUser && !dragging && bar.isEnabled) seek(value)
            }
            override fun onStopTrackingTouch(bar: SeekBar) { dragging = false; seek(bar.progress) }
        })
    }
    fun isMini() = minimized
    fun setMini(value: Boolean) {
        minimized = value
        miniLayer.visibility = if (value) View.VISIBLE else View.GONE
        full.visibility = if (value) View.GONE else View.VISIBLE
    }
    fun setItem(item: MediaPlaylistStore.Item) {
        displayTitle = item.displayTitle()
        title.text = displayTitle; miniTitle.text = displayTitle
        subtitle.text = item.originLabel().ifBlank { "音频资源" }
        source.text = "来源 · " + item.originLabel() + " · " + item.kind.ifBlank { "音频" }
        coverFoot.text = item.kind.ifBlank { "AUDIO" } + "  ·  OMNIFLOW"
    }
    fun setQueue(position: Int, count: Int, hasPrevious: Boolean, hasNext: Boolean, repeat: AudioRepeatMode) {
        queuePosition = position; queueCount = count
        previous.isEnabled = hasPrevious; next.isEnabled = hasNext
        previous.alpha = if (hasPrevious) 1f else .35f
        next.alpha = if (hasNext) 1f else .35f
        val description = "队列 " + (position + 1).coerceAtLeast(0) + "/" + count +
            when (repeat) { AudioRepeatMode.ORDER -> " · 顺序"; AudioRepeatMode.ALL -> " · 列表循环"; AudioRepeatMode.ONE -> " · 单曲循环" }
        queue.contentDescription = description
        (queue.getChildAt(0) as TextView).text = count.toString()
    }
    fun render(s: PlayerUiSnapshot) {
        val shownTitle = s.mediaTitle.ifBlank { displayTitle.ifBlank { "音频资源" } }
        title.text = shownTitle
        miniTitle.text = shownTitle
        val loading = s.preparing || s.buffering
        val isPlaying = s.playing
        play.setImageDrawable(PlayerGlyph(if (isPlaying || (s.wantsPlay && loading)) "pause" else "play", palette.panel))
        play.contentDescription = if (s.error.isNotEmpty()) "重试音频" else if (isPlaying) "暂停音频" else "播放音频"
        miniPlay.setImageDrawable(PlayerGlyph(if (isPlaying) "pause" else "play", palette.text))
        miniPlay.contentDescription = if (isPlaying) "迷你播放器暂停" else "迷你播放器播放"
        play.isEnabled = !s.preparing
        miniPlay.isEnabled = !s.preparing
        status.text = if (s.error.isNotBlank()) s.error else s.message
        miniStatus.text = s.message + " · " + PlaybackMath.time(s.positionMs)
        status.setTextColor(if (s.error.isBlank()) palette.muted else Color.rgb(183,72,56))
        elapsed.text = PlaybackMath.time(s.positionMs)
        duration.text = PlaybackMath.time(s.durationMs)
        bufferInfo.text = "当前缓冲至 ${PlaybackMath.time(s.bufferedPositionMs)} · 非持久保存进度"
        val allowed = PlaybackMath.canSeek(s.durationMs, s.seekable) && !s.preparing
        progress.isEnabled = allowed
        backwards.isEnabled = allowed; forwards.isEnabled = allowed
        backwards.alpha = if (allowed) 1f else .35f
        forwards.alpha = if (allowed) 1f else .35f
        if (!dragging) progress.progress = PlaybackMath.toSlider(s.positionMs, s.durationMs)
        miniProgress.progress = PlaybackMath.toSlider(s.positionMs, s.durationMs)
        (speed.getChildAt(0) as TextView).text = s.speed.toString() + "×"
    }
    fun renderDownload(title: String, detail: String) { savedInfo.text = "持久保存 · $title\n$detail" }
}

/** Native, deterministic fallback artwork; never fetches invented album imagery. */
internal class AudioCoverMotif(context: Context, private val palette: MediaPalette) : View(context) {
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = resources.displayMetrics.density
        color = palette.accent; alpha = 70
    }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val r = minOf(width, height).toFloat()
        for (i in 0..5) {
            canvas.drawCircle(width * .12f, height * .88f, r * (.35f + i * .10f), pen)
        }
        val bars = floatArrayOf(.15f,.29f,.19f,.37f,.23f,.33f,.16f)
        pen.strokeWidth = resources.displayMetrics.density * 2.3f
        pen.alpha = 120
        bars.forEachIndexed { i, v ->
            val x = width * (.70f + i * .037f)
            canvas.drawLine(x, height * (.82f - v/2), x, height * (.82f + v/2), pen)
        }
    }
}
