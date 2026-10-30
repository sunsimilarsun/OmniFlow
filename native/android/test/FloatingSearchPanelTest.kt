package dev.omniflow.omniflow

import android.content.Context
import android.content.res.Configuration
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Geometry and interactions only; no provider query, package discovery or Flutter. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class FloatingSearchPanelTest {
    private fun context(widthDp: Int = 360, fontScale: Float = 1f): Context {
        val base = ApplicationProvider.getApplicationContext<Context>()
        val config = Configuration(base.resources.configuration).apply {
            screenWidthDp = widthDp
            densityDpi = 160
            this.fontScale = fontScale
        }
        return base.createConfigurationContext(config)
    }

    private fun layout(panel: FloatingSearchPanel, width: Int, height: Int = 640) {
        panel.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.EXACTLY))
        panel.layout(0,0,width,height)
    }

    private fun descendants(view: View): List<View> = listOf(view) +
        if(view is ViewGroup) (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) }
        else emptyList()

    @Test fun selectedIconKeepsSquareContentAndFortyEightDpTouchTarget() {
        val panel=FloatingSearchPanel(context(),{},{},{},{})
        panel.selected("特别长的搜索来源名称","globe")
        layout(panel,360)
        val icon=panel.selectedIconView
        assertEquals(48,icon.measuredWidth)
        assertEquals(48,icon.measuredHeight)
        assertEquals(24,icon.measuredWidth-icon.paddingLeft-icon.paddingRight)
        assertEquals(24,icon.measuredHeight-icon.paddingTop-icon.paddingBottom)
        assertEquals(ImageView.ScaleType.FIT_CENTER,icon.scaleType)
        assertTrue(icon.contentDescription.contains("特别长"))
    }

    @Test fun narrowLargeFontLayoutKeepsInputAndPinnedMenuUsable() {
        val panel=FloatingSearchPanel(context(320,1.6f),{},{},{},{})
        repeat(10) { i -> panel.sources.addView(panel.sourceTile("非常长的来源 $i","globe",false,onTap={})) }
        panel.finishSources {}
        panel.input.setText("长搜索内容不会挤压图标和菜单")
        layout(panel,320,350)
        // onSizeChanged shortens the AI label; measure the resulting layout too.
        layout(panel,320,350)
        assertTrue(panel.input.measuredWidth >= 80)
        val menu=descendants(panel).single { it.contentDescription == "搜索菜单" }
        assertTrue(menu.measuredWidth >= 48)
        assertTrue(menu.measuredHeight >= 48)
        assertEquals(48,panel.selectedIconView.measuredWidth)
    }

    @Test fun sourceNamesCanHideWithoutLosingAccessibleIdentityOrMenu() {
        var menuClicks=0
        var configurationClicks=0
        val panel=FloatingSearchPanel(context(),{},{},{configurationClicks++},{})
        panel.setMenuAction { menuClicks++ }
        panel.setSourceLabelVisibility(false)
        val source=panel.sourceTile("自定义来源","search",false,showLabel=false,onTap={})
        panel.sources.addView(source)
        panel.finishSources {}
        layout(panel,360)
        assertTrue(source.contentDescription.contains("自定义来源"))
        assertTrue(descendants(source).none { it is TextView })
        descendants(panel).single { it.contentDescription == "搜索菜单" }.performClick()
        assertEquals(1,menuClicks)
        assertEquals(0,configurationClicks)
    }

    @Test fun darkFallbackAndSystemBlurKeepReadableTextAndCardGeometry() {
        val panel=FloatingSearchPanel(context(),{},{},{},{})
        val palette=OmniPalette(true)
        panel.setPalette(palette)
        val card=panel.card("较长的结果标题允许两行显示，不覆盖右侧图标",
            "联系人或应用的说明文字也限制为两行，超出后省略。","contact") {}
        panel.results.addView(card)
        layout(panel,360)
        val selectedIcon=android.graphics.drawable.ColorDrawable(android.graphics.Color.RED)
        panel.setSelectedIconDrawable(selectedIcon)
        panel.setBackgroundBlurEnabled(true)
        panel.setBackgroundBlurEnabled(false)
        assertSame(selectedIcon,panel.selectedIconView.drawable)
        assertEquals(palette.text,panel.input.currentTextColor)
        assertTrue(card.measuredHeight >= 72)
        assertTrue(descendants(card).filterIsInstance<TextView>().all { it.maxLines == 2 })
    }
}
