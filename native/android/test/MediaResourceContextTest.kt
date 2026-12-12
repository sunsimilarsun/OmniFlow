package dev.omniflow.omniflow

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class MediaResourceContextTest {
    @Test fun actualMedia3XmlInflationUsesModuleLoaderAndHostResources() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val requested = mutableListOf<String>()
        val loader = object : ClassLoader(javaClass.classLoader) {
            override fun loadClass(name: String): Class<*> {
                requested += name
                return super.loadClass(name)
            }
        }
        val context = MediaModuleViewContext(app, loader)
        assertSame(app.resources, context.resources)
        assertSame(app.theme, context.theme)
        val inflater = LayoutInflater.from(context)
        assertSame(loader, inflater.context.classLoader)
        // Media3's real layout has a <merge> root, as used by PlayerView.
        val view = inflater.inflate(androidx.media3.ui.R.layout.exo_player_view, FrameLayout(context), true)
        assertNotNull(view.findViewById<View>(androidx.media3.ui.R.id.exo_content_frame))
        assertTrue(requested.contains("androidx.media3.ui.AspectRatioFrameLayout"))
        val player = androidx.media3.ui.PlayerView(context)
        assertSame(context, player.context)
        assertNotNull(player.findViewById<View>(androidx.media3.ui.R.id.exo_controller))
        player.useController = false
        // Reusing host resources must not mutate the parent Application loader.
        assertNotSame(loader, app.classLoader)
    }
}
