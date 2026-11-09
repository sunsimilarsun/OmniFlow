package dev.omniflow.omniflow

import android.content.Context
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import java.util.concurrent.Future

/** A single bounded group of icon requests. Caller cancels on repaint/pause/detach. */
internal class SearchButtonIconBinder(private val context: Context) {
    private var generation = 0L
    private val jobs = mutableListOf<Future<*>>()
    fun cancel() { generation++; jobs.forEach { it.cancel(true) }; jobs.clear() }
    private fun bind(view: View, value: String?, fallback: String?, tint: Int, sizeDp: Int,
                     apply: (Drawable?) -> Unit) {
        val pixels = OmniNativeUi.dp(context, sizeDp)
        val spec = SourceIconSpec.parse(value)
        fun size(icon: Drawable?): Drawable? = icon?.apply { setBounds(0, 0, pixels, pixels) }
        val base = if (spec?.kind == "glyph") OmniGlyph(requireNotNull(spec.resource), tint)
            else fallback?.let { OmniGlyph(it, tint) }
        apply(size(base))
        if (spec?.kind !in setOf("app", "pack")) return
        val epoch = generation
        NativeSearchIconResolver.load(context.applicationContext, value, null, null, pixels, tint) { bitmap ->
            if (epoch == generation && view.isAttachedToWindow && bitmap != null) {
                apply(size(BitmapDrawable(context.resources, bitmap)))
            }
        }?.let(jobs::add)
    }
    fun image(view: ImageView, value: String?, fallback: String, tint: Int, sizeDp: Int = 24) =
        bind(view, value, fallback, tint, sizeDp) { view.setImageDrawable(it) }
    fun text(view: TextView, value: String?, fallback: String?, tint: Int, sizeDp: Int = 18) =
        bind(view, value, fallback, tint, sizeDp) {
            view.compoundDrawablePadding = if (it == null) 0 else OmniNativeUi.dp(context, 5)
            view.setCompoundDrawablesRelative(it, null, null, null)
        }
}
