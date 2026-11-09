package dev.omniflow.omniflow

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

/** Unmetered alone can include cellular. Wi-Fi policy requires the actual Wi-Fi transport. */
object MediaNetworkPolicy {
    fun allows(wifiOnly: Boolean, wifiTransport: Boolean, metered: Boolean): Boolean =
        !wifiOnly || (wifiTransport && !metered)

    fun needsExtraWifiGate(context: Context): Boolean {
        val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val active = connectivity.activeNetwork ?: return false
        val caps = connectivity.getNetworkCapabilities(active) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) &&
            !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }

    fun allows(context: Context, wifiOnly: Boolean): Boolean {
        if (!wifiOnly) return true
        val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val active = connectivity.activeNetwork ?: return false
        val capabilities = connectivity.getNetworkCapabilities(active) ?: return false
        // Conservatively wait when a VPN does not expose its underlying Wi-Fi transport.
        return allows(true, capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
            !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
    }
}
