package dev.omniflow.omniflow

import android.annotation.TargetApi
import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.view.WindowManager
import java.util.function.Consumer

/**
 * Shared transparent/frosted window for long-form Search pages.
 * SearchMainActivity keeps its lightweight panel-specific blur controller.
 * No overlay permission, Flutter, media engine, or external UI dependency.
 */
internal class SearchGlassPageWindow(
    private val activity: Activity,
    private val palette: () -> OmniPalette
) {
    private var blurEnabled = false
    private var blurListener: Consumer<Boolean>? = null

    fun attach() {
        val window = activity.window
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        window.setDimAmount(0f)
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= 31) {
            val listener = Consumer<Boolean> { allowed ->
                if (!activity.isFinishing && !activity.isDestroyed) applyBlur(allowed)
            }
            blurListener = listener
            val available = runCatching {
                activity.windowManager.addCrossWindowBlurEnabledListener(
                    activity.mainExecutor, listener)
                activity.windowManager.isCrossWindowBlurEnabled
            }.getOrDefault(false)
            applyBlur(available)
        } else {
            refresh()
        }
    }

    @TargetApi(31)
    private fun applyBlur(allowed: Boolean) {
        val window = activity.window
        val success = runCatching {
            if (allowed) window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
            else window.clearFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
            val attributes = window.attributes
            attributes.setBlurBehindRadius(if (allowed) OmniNativeUi.dp(activity, 38) else 0)
            window.attributes = attributes
            true
        }.getOrElse {
            window.clearFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
            false
        }
        blurEnabled = allowed && success
        refresh()
    }

    fun refresh() {
        val appearance = palette()
        val backdrop = if (blurEnabled) appearance.pageBackdrop
            else appearance.pageFallbackBackdrop
        activity.window.setBackgroundDrawable(ColorDrawable(backdrop))
        OmniNativeUi.applySystemBarContrast(activity.window, appearance.dark)
    }

    fun detach() {
        if (Build.VERSION.SDK_INT >= 31) {
            blurListener?.let { listener ->
                runCatching {
                    activity.windowManager.removeCrossWindowBlurEnabledListener(listener)
                }
            }
        }
        blurListener = null
    }
}
