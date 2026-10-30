package dev.omniflow.omniflow

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.test.core.app.ApplicationProvider
import java.io.File
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Optional component preview; does not simulate system window blur or the IME. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NativeSearchPreviewTest {
    @Test fun exportFallbackLayoutsWhenOutputIsExplicitlyConfigured() {
        val output = System.getProperty("omniflow.searchPreviewDir")
            ?: System.getenv("OMNIFLOW_SEARCH_PREVIEW_DIR")
        assumeTrue("Native preview output was not requested", !output.isNullOrBlank())
        val directory = File(output!!)
        check(directory.isDirectory || directory.mkdirs())
        render(directory,"light-360",360,1f,false)
        render(directory,"dark-360",360,1f,true)
        render(directory,"large-font-320",320,1.6f,false)
    }

    private fun render(directory: File, name: String, width: Int, fontScale: Float, dark: Boolean) {
        val base=ApplicationProvider.getApplicationContext<Context>()
        val context=base.createConfigurationContext(Configuration(base.resources.configuration).apply {
            densityDpi=160;screenWidthDp=width;screenHeightDp=680;this.fontScale=fontScale
        })
        val palette=OmniPalette(dark)
        val panel=FloatingSearchPanel(context,{},{},{},{})
        panel.setPalette(palette)
        panel.setSourceLabelVisibility(true)
        panel.selected("网页搜索","globe")
        panel.input.setText("搜索")
        listOf("网页" to "globe","应用" to "app","百科" to "bookmark","视频" to "play").forEachIndexed { i, source ->
            panel.sources.addView(panel.sourceTile(source.first,source.second,i==0,onTap={}))
        }
        panel.finishSources {}
        panel.results.addView(panel.card("本机应用", "应用名称和包名 · 点击打开", "app") {})
        panel.results.addView(panel.card("长结果标题在窄屏上保留两行，避免覆盖图标",
            "较长的说明按可用宽度换行，超过两行时省略。", "contact") {})
        panel.results.addView(panel.card("显示与亮度", "打开系统设置", "settings") {})
        panel.results.addView(panel.card("使用网页搜索", "只有明确点击后才执行搜索来源", "search") {})
        repeat(2) {
            panel.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(680,View.MeasureSpec.EXACTLY))
            panel.layout(0,0,width,680)
        }
        val bitmap=Bitmap.createBitmap(width,680,Bitmap.Config.ARGB_8888)
        val canvas=Canvas(bitmap)
        canvas.drawColor(palette.screen)
        panel.draw(canvas)
        File(directory,"$name.png").outputStream().use {
            check(bitmap.compress(Bitmap.CompressFormat.PNG,100,it))
        }
        bitmap.recycle()
    }
}
