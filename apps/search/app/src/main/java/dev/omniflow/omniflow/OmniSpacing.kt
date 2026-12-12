package dev.omniflow.omniflow

import android.content.Context

/**
 * 4dp baseline spacing grid. Use these tokens instead of ad-hoc dp values so
 * every screen shares the same visual rhythm. Values are raw dp; convert to
 * pixels through [OmniNativeUi.dp] or [SearchProductStyle.dp].
 */
internal object OmniSpacing {
    /** 4dp — icon-to-text gap, tight inline elements. */
    const val XS = 4
    /** 8dp — intra-card element spacing. */
    const val SM = 8
    /** 12dp — card internal padding. */
    const val MD = 12
    /** 16dp — page horizontal padding. */
    const val LG = 16
    /** 24dp — section / group separation. */
    const val XL = 24
    /** 32dp — page top / bottom safe area. */
    const val XXL = 32

    // ── Corner radii ──

    /** 8dp — small buttons, chips, input fields. */
    const val RADIUS_SM = 8
    /** 12dp — cards, rows. */
    const val RADIUS_MD = 12
    /** 16dp — bottom sheets, large cards. */
    const val RADIUS_LG = 16
    /** 24dp — full-screen modals. */
    const val RADIUS_XL = 24
}
