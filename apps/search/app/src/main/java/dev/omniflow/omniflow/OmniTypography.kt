package dev.omniflow.omniflow

import android.graphics.Typeface
import android.os.Build

/**
 * Unified type scale. Six levels from [display] down to [caption], each with
 * a size (sp), weight ([Typeface]) and line-height (sp). All sizes honour the
 * user's [SearchDisplayOptions.textScale] when applied through [SearchProductStyle.sp].
 *
 * On API 28+ the system can synthesise exact integer weights via
 * [Typeface.create]; on older devices Medium falls back to Bold.
 */
internal object OmniTypography {
    // ── Weights ──
    val medium: Typeface = if (Build.VERSION.SDK_INT >= 28)
        Typeface.create(Typeface.DEFAULT, 500, false) else Typeface.DEFAULT_BOLD
    val bold: Typeface = Typeface.DEFAULT_BOLD
    val regular: Typeface = Typeface.DEFAULT

    // ── Scale ──
    data class Level(val size: Float, val lineHeight: Float, val typeface: Typeface)

    val display  = Level(24f, 32f, bold)
    val title    = Level(18f, 24f, bold)
    val headline = Level(15f, 22f, medium)
    val body     = Level(13f, 20f, regular)
    val label    = Level(12f, 16f, medium)
    val caption  = Level(11f, 16f, regular)
}
