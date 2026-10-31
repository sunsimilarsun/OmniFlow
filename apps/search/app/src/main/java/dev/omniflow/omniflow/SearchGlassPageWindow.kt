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
        val window = activity.window
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        window.clearFlags(
            WindowManager.LayoutParams.FLAG_DIM_BEHIND or
                WindowManager.LayoutParams.FLAG_BLUR_BEHIND
        )
        window.setDimAmount(0f)
        refresh()
    }

    fun refresh() {
        val appearance = palette()
        // An opaque window must own a real backing color. An alpha-only decor
        // would composite against a black surface on some ROMs.
        val surface = appearance.screen
        val window = activity.window
        window.setBackgroundDrawable(ColorDrawable(surface))
        window.statusBarColor = surface
        window.navigationBarColor = surface
        OmniNativeUi.applySystemBarContrast(window, appearance.dark)
    }

    fun detach() {
        // No WindowManager blur listener or retained window reference.
    }
}
