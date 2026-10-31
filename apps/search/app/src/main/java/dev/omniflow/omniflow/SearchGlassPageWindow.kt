package dev.omniflow.omniflow

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.WindowManager

/**
 * Stable window host for the Search sources manager and catalog.
 *
 * A translucent main Search window is already on screen. Stacking another
 * translucent full-window blur can fail on some devices, so child pages keep
 * an opaque neutral window and render the same frosted cards and controls.
 * This preserves source data and interaction while avoiding experimental
 * blur calls during Activity startup.
 */
internal class SearchGlassPageWindow(
    private val activity: Activity,
    private val palette: () -> OmniPalette
) {
    fun attach() {
        // Window effects are cosmetic. Never let an OEM WindowManager failure
        // prevent access to the source manager or its locally stored rules.
        runCatching {
            val window = activity.window
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            window.clearFlags(
                WindowManager.LayoutParams.FLAG_DIM_BEHIND or
                    WindowManager.LayoutParams.FLAG_BLUR_BEHIND
            )
            window.setDimAmount(0f)
        }.onFailure { android.util.Log.e("OmniFlowSearch", "Safe page window setup", it) }
        refresh()
    }

    fun refresh() {
        val appearance = runCatching { palette() }.getOrElse {
            android.util.Log.e("OmniFlowSearch", "Safe page palette", it)
            OmniPalette(false)
        }
        // The native window itself is opaque. The child glass cards remain
        // translucent over this predictable background instead of black.
        val surface = appearance.screen
        runCatching {
            val window = activity.window
            window.setBackgroundDrawable(ColorDrawable(surface))
            window.statusBarColor = surface
            window.navigationBarColor = surface
            OmniNativeUi.applySystemBarContrast(window, appearance.dark)
        }.onFailure { android.util.Log.e("OmniFlowSearch", "Safe page appearance", it) }
    }

    fun detach() {
        // No WindowManager blur listener or retained window reference.
    }
}
