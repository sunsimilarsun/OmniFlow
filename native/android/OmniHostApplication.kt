package dev.omniflow.omniflow

import android.app.Application

/**
 * Application context for Android 28+ component creation. ComponentFactory
 * receives a ClassLoader but no Context; never load a ZIP without a live
 * application, Core signature verification and a hardcoded class allowlist.
 */
class OmniHostApplication : Application() {
    companion object {
        @Volatile private var current: OmniHostApplication? = null
        fun active(): OmniHostApplication? = current
    }

    override fun onCreate() {
        super.onCreate()
        current = this
    }
}
