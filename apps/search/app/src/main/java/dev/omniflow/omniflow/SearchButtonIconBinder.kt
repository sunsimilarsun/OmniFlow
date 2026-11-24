package dev.omniflow.omniflow

import android.content.Context
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import java.util.concurrent.Future
import java.util.WeakHashMap

/** A single bounded group of icon requests. Caller cancels on repaint/pause/detach. */
internal class SearchButtonIconBinder(private val context: Context) {
    private var generation = 0L
    private val jobs = mutableListOf<Future<*>>()
    private val bindings = WeakHashMap<View, Any>()
    fun cancel() { generation++; jobs.forEach { it.cancel(true) }; jobs.clear(); bindings.clear() }
    private fun bind(view: View, value: String?, fallback: String?, tint: Int, sizeDp: Int,
                     targetPackage: String? = null, targetActivity: String? = null,
                     apply: (Drawable?) -> Unit) {
        val pixels = OmniNativeUi.dp(context, sizeDp)
        // User values stay strict. Fallback is supplied by trusted native UI code and may use
        // glyphs (close/more/settings/sparkle) deliberately absent from the user icon schema.
        val chosen = value?.takeIf { SourceIconSpec.parse(it) != null } ?: fallback
        val spec = SourceIconSpec.parse(chosen)
        val asyncKinds = setOf("app", "pack", "asset", "text")
        val fallbackGlyph = fallback?.takeUnless { ':' in it && it.substringBefore(':') in asyncKinds }
        fun size(icon: Drawable?): Drawable? = icon?.apply { setBounds(0, 0, pixels, pixels) }
        val base = if (spec?.kind == "glyph") OmniGlyph(requireNotNull(spec.resource), tint)
            else if (fallbackGlyph != null) OmniGlyph(fallbackGlyph, tint)
            else if (fallback != null) OmniGlyph("app", tint) else null
        apply(size(base))
        val epoch = generation
        val token = Any().also { bindings[view] = it }
        fun current() = epoch == generation && bindings[view] === token && view.isAttachedToWindow
        fun request(requested: String?, mayFallback: Boolean) {
            if (requested == null || SourceIconSpec.parse(requested)?.kind !in asyncKinds) return
            val job = NativeSearchIconResolver.load(context.applicationContext, requested,
                targetPackage, targetActivity, pixels, tint) { bitmap ->
                if (current()) {
                    if (bitmap != null) apply(size(BitmapDrawable(context.resources, bitmap)))
                    else if (mayFallback && fallback != requested) request(fallback, false)
                }
            }
            if (job != null) {
                jobs.removeAll { it.isDone || it.isCancelled }; jobs.add(job)
            } else if (mayFallback && fallback != requested) request(fallback, false)
        }
        if (spec?.kind in asyncKinds) request(chosen, true)
    }
    fun image(view: ImageView, value: String?, fallback: String?, tint: Int, sizeDp: Int = 24,
              targetPackage: String? = null, targetActivity: String? = null) =
        bind(view, value, fallback, tint, sizeDp, targetPackage, targetActivity) { view.setImageDrawable(it) }
    /** Shared manager/editor/result presentation; custom values win, native system icons are optional. */
    fun imageTarget(view: ImageView, item: NativeLocalSearch.Item, prefs: SearchUiPreferences,
                    overrides: Map<String, String>, tint: Int, sizeDp: Int = 32) {
        val custom = SearchIconTarget.resolve(SearchIconTarget.key(item), prefs, overrides, null)
        var nativeApplied = false
        bind(view, custom, SearchIconTarget.fallback(item), tint, sizeDp, item.packageName,
            item.componentName) { if (!nativeApplied) view.setImageDrawable(it) }
        if (custom != null || item.kind != "shortcut" || item.packageName == null || item.shortcutId == null) return
        val epoch = generation
        val token = bindings[view]
        SearchShortcutIcons.load(context.applicationContext, item.packageName, item.shortcutId,
            OmniNativeUi.dp(context, sizeDp)) { bitmap ->
            if (bitmap != null && epoch == generation && bindings[view] === token && view.isAttachedToWindow) {
                nativeApplied = true
                view.setImageDrawable(BitmapDrawable(context.resources, bitmap))
            }
        }?.let { jobs.removeAll { job -> job.isDone || job.isCancelled }; jobs.add(it) }
    }
    fun text(view: TextView, value: String?, fallback: String?, tint: Int, sizeDp: Int = 18) =
        bind(view, value, fallback, tint, sizeDp) {
            view.compoundDrawablePadding = if (it == null) 0 else OmniNativeUi.dp(context, 5)
            view.setCompoundDrawablesRelative(it, null, null, null)
        }
}
