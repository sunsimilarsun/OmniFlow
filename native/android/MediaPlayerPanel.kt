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
    val videoView = PlayerView(context).apply { useController = false; setBackgroundColor(Color.BLACK) }
    private val stage = FrameLayout(context)
    private val header = LinearLayout(context)
    private val heading = label("媒体播放器", 16f)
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
    private val previous = button("−10 秒") { action("seek_back") }
    private val next = button("+10 秒") { action("seek_forward") }
    private val speed = button("1.0× 倍速") { action("speed") }
    private val summary = label("尚未开始保存", 13f)
    private val summaryDetail = label("点击上方「下载」按钮保存资源", 12f, muted)
    private val bar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100; progressTintList = ColorStateList.valueOf(accent) }
    private val fullFooter = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(5), dp(16), dp(8)); setBackgroundColor(0xC0101817.toInt()) }
    private val fullBack = image("back", "退出全屏") { action("back") }
    private val fullList = image("list", "播放列表") { action("playlist"); showControls() }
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
        header.addView(image("back", "返回网页") { action("back") }, LinearLayout.LayoutParams(dp(48), dp(48)))
        val headText = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(10), 0, 0, 0) }
        heading.maxLines = 1; origin.maxLines = 1; origin.ellipsize = android.text.TextUtils.TruncateAt.END
        headText.addView(heading); headText.addView(origin)
        header.addView(headText, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)); addView(header)
        details.orientation = LinearLayout.VERTICAL; details.setPadding(dp(18), dp(16), dp(18), dp(25))
        title.maxLines = 3; subtitle.setPadding(0, dp(8), 0, dp(6))
        details.addView(title); details.addView(subtitle)
        transport.orientation = LinearLayout.VERTICAL
        transport.addView(timeline, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(40)))
        val times = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        times.addView(elapsed, LinearLayout.LayoutParams(0, dp(24), 1f)); duration.gravity = Gravity.END; times.addView(duration, LinearLayout.LayoutParams(0, dp(24), 1f))
        transport.addView(times)
        val seekRow = LinearLayout(context).apply { gravity = Gravity.CENTER; setPadding(0, dp(6), 0, dp(8)) }
        seekRow.addView(previous, LinearLayout.LayoutParams(dp(75), dp(48)))
        seekRow.addView(label("点击画面播放或暂停", 12f, muted).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(0, dp(48), 1f))
        seekRow.addView(next, LinearLayout.LayoutParams(dp(75), dp(48))); transport.addView(seekRow); details.addView(transport)
        details.addView(label("播放操作", 12f, muted).apply { setPadding(0, dp(10), 0, dp(9)) })
        val operations = LinearLayout(context)
        val defs = listOf(Triple("landscape", "全屏", "expand"), Triple("playlist", "列表", "list"),
            Triple("download", "下载", "download"), Triple("portrait", "竖屏全屏", "portrait"), Triple("pip", "画中画", "pip"))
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
        val card = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(13), dp(13), dp(13), dp(13)); background = round(panel,16,line); isClickable = false }
        card.addView(summary); summaryDetail.setPadding(0, dp(6), 0, dp(9)); card.addView(summaryDetail)
        card.addView(bar, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(5))); details.addView(card)
        details.addView(label("播放与下载相互独立；退出播放不会主动取消保存任务。", 12f, muted).apply { setPadding(0, dp(14), 0, 0) })
        body.addView(details); addView(body)
        addView(fullFooter, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM)); fullFooter.visibility = View.GONE
        addView(fullBack, LayoutParams(dp(48), dp(48), Gravity.TOP or Gravity.START).apply { leftMargin = dp(12); topMargin = dp(12) }); fullBack.visibility = View.GONE
        addView(fullList, LayoutParams(dp(48), dp(48), Gravity.TOP or Gravity.END).apply { rightMargin=dp(12);topMargin=dp(12) }); fullList.visibility=View.GONE
        timeline.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onStartTrackingTouch(seekBar: SeekBar) { dragging = true; removeCallbacks(hideControls) }
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar) { dragging = false; seek(seekBar.progress); scheduleHide() }
        })
    }
    fun setItem(item: MediaPlaylistStore.Item) {
        title.text = item.title.ifBlank { "媒体资源" }; origin.text = item.originLabel()
        format.text = item.kind.ifBlank { "媒体" }
    }
    fun render(s: PlayerUiSnapshot) {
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
        speed.text = "${s.speed}× 倍速"
        if (!s.playing || s.error.isNotEmpty()) { removeCallbacks(hideControls); controlsShown = true }
        applyControlVisibility(); if(justStarted) scheduleHide()
    }
    fun renderDownload(text: String, detail: String, percent: Int?, indeterminate: Boolean) {
        summary.text = text; summaryDetail.text = detail
        bar.isIndeterminate = indeterminate; if (!indeterminate) bar.progress = percent?.coerceIn(0,100) ?: 0
    }
    fun setMode(value: PlayerDisplayMode) {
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
        val scroll = ScrollView(activity).apply { addView(list) }
        container.addView(scroll, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.WRAP_CONTENT))
        dialog.setContentView(container); dialog.setCanceledOnTouchOutside(true)
        dialog.window?.apply { setBackgroundDrawableResource(android.R.color.transparent); setGravity(Gravity.BOTTOM) }
        dialog.show()
        dialog.window?.setLayout(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        // Bound the body so large playlists remain scrollable, including small landscape windows.
        val available = (height * .68f).toInt().coerceAtLeast(dp(96))
        val rowLimit = (available - dp(120)).coerceAtLeast(dp(48))
        if (rows.size * dp(55) > rowLimit) scroll.layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT,rowLimit)
        return dialog
    }
    override fun onDetachedFromWindow() { removeCallbacks(hideControls); super.onDetachedFromWindow() }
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
            else -> {c.restoreToCount(mark); OmniGlyph(key,pen.color).apply{bounds=this@PlayerGlyph.bounds}.draw(c);return}
        }
        c.restoreToCount(mark)
    }
    override fun setAlpha(alpha: Int) { pen.alpha=alpha;invalidateSelf() }
    override fun setColorFilter(colorFilter: ColorFilter?) { pen.colorFilter=colorFilter;invalidateSelf() }
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
}
