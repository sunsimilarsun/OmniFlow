package dev.omniflow.omniflow

import android.view.View
import java.util.concurrent.Future

/** UI-owned binding: rank changes do not change appearance, while target changes do. */
internal data class SearchResultCardSignature(
    val item: NativeLocalSearch.Item,
    val configuredRule: NativeRouteStore.Rule?,
    val saveLabel: String?,
    val dark: Boolean,
    val display: SearchDisplayOptions,
    val iconOverride: String?
)

internal class SearchResultCardBinding(val signature: SearchResultCardSignature) {
    lateinit var view: View
    var active = true
    /** A placeholder/fallback is never reported as the requested icon being ready. */
    var realIconReady = false
    var click: () -> Unit = {}
    var save: (() -> Unit)? = null
    var longClick: (() -> Unit)? = null
    var more: (() -> Unit)? = null
    val iconJobs = mutableListOf<Future<*>>()

    fun deactivate() {
        active = false
        click = {}; save = null; longClick = null; more = null
        iconJobs.forEach { it.cancel(true) }
        if (::view.isInitialized) view.isEnabled = false
    }

    fun open() { if (active) click() }
    fun save() { if (active) save?.invoke() }
    fun more() { if (active) more?.invoke() }
    fun longPress(): Boolean {
        if (!active || longClick == null) return false
        longClick?.invoke()
        return true
    }
}
