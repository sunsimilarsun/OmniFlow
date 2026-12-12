package dev.omniflow.omniflow

import android.app.Activity
import android.graphics.Rect
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.webkit.WebView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(org.robolectric.RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w360dp-h800dp-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class BrowserAddressBarGestureTest {
    private class Harness {
        val activityController=Robolectric.buildActivity(Activity::class.java).setup()
        val activity=activityController.get()
        val gestures=BrowserGestureController(activity)
        val commands=mutableListOf<String>()
        val panel=BrowserChromePanel(activity,commands::add,{_,_->},{},{})
        val page=WebView(activity)
        private val root=FrameLayout(activity)
        var cancellations=0
        private val downTime=SystemClock.uptimeMillis()
        init {
            root.addView(page,FrameLayout.LayoutParams(360,740))
            root.addView(panel,FrameLayout.LayoutParams(360,800))
            activity.setContentView(root)
            activityController.visible()
            relayout()
        }
        private fun forceLayout(view:View){
            view.forceLayout()
            if(view is ViewGroup)(0 until view.childCount).forEach{forceLayout(view.getChildAt(it))}
        }
        fun relayout(){
            shadowOf(Looper.getMainLooper()).idle()
            forceLayout(root)
            root.measure(View.MeasureSpec.makeMeasureSpec(360,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(800,View.MeasureSpec.EXACTLY))
            root.layout(0,0,360,800)
            // ShadowWebView's proxy ViewDelegate does not apply setFrame.
            // Supply only the fixture viewport; visibility and hit testing
            // still use the real View bounds and attached parent hierarchy.
            page.left=0;page.top=0;page.right=360;page.bottom=740
        }
        private fun describeHierarchy(view:View)=generateSequence(view){it.parent as? View}.joinToString("\n"){item->
            val position=IntArray(2);item.getLocationOnScreen(position)
            "${item.javaClass.name}: bounds=(${item.left},${item.top},${item.right},${item.bottom}) " +
                "measured=${item.measuredWidth}x${item.measuredHeight} visibility=${item.visibility} " +
                "windowVisibility=${item.windowVisibility} shown=${item.isShown} attached=${item.isAttachedToWindow} " +
                "alpha=${item.alpha} screen=(${position[0]},${position[1]})"
        }
        fun bounds(view:View)=Rect().also {
            assertTrue("Expected visible bounds for:\n${describeHierarchy(view)}",view.getGlobalVisibleRect(it))
        }
        fun bar()=Rect(panel.footerBounds())
        fun event(action:Int,x:Float,y:Float):MotionEvent {
            val time=SystemClock.uptimeMillis()
            val event=if(action==MotionEvent.ACTION_POINTER_DOWN||action==MotionEvent.ACTION_POINTER_UP) {
                val pointers=Array(2){index->MotionEvent.PointerProperties().apply{id=index;toolType=MotionEvent.TOOL_TYPE_FINGER}}
                val coordinates=Array(2){index->MotionEvent.PointerCoords().apply{this.x=x+index*20f;this.y=y;pressure=1f;size=1f}}
                MotionEvent.obtain(downTime,time,action or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                    2,pointers,coordinates,0,0,1f,1f,0,0,android.view.InputDevice.SOURCE_TOUCHSCREEN,0)
            } else MotionEvent.obtain(downTime,time,action,x,y,0)
            val position=IntArray(2);panel.getLocationOnScreen(position)
            event.offsetLocation(-position[0].toFloat(),-position[1].toFloat())
            return event
        }
        // Same arbitration protocol as Activity: canceled child input cannot later click.
        fun dispatch(action:Int,x:Float,y:Float,web:WebView?=page):BrowserGestureController.Outcome {
            val event=event(action,x,y)
            try {
                val outcome=gestures.accept(event,web,
                    if(action==MotionEvent.ACTION_DOWN)panel.footerBounds() else Rect(),!panel.overlayOpen)
                if(outcome.cancelTouch){
                    cancellations++
                    val cancel=MotionEvent.obtain(event)
                    try {cancel.action=MotionEvent.ACTION_CANCEL;panel.dispatchTouchEvent(cancel)} finally {cancel.recycle()}
                }
                if(outcome.consume){
                    outcome.direction?.let {
                        commands+=it
                        if(it=="bar_menu")panel.openMenu()
                    }
                }else panel.dispatchTouchEvent(event)
                return outcome
            } finally {
                event.recycle()
                // View posts performClick after UP; PAUSED mode must execute it
                // before assertions can observe the actual result of the tap.
                shadowOf(Looper.getMainLooper()).idle()
            }
        }
        fun close(){activityController.pause().stop().destroy();page.destroy()}
    }

    @Test fun menuIsInsideBarAndBothTapTargetsRemainUsable() {
        val h=Harness()
        try {
            val bar=h.bar()
            val menu=h.bounds(h.panel.menuAnchor)
            assertTrue(bar.contains(menu))
            assertEquals(48,menu.width())
            assertEquals(48,menu.height())
            assertEquals(3,(h.panel.menuAnchor.parent as ViewGroup).childCount)
            val x=menu.exactCenterX();val y=menu.exactCenterY()
            h.dispatch(MotionEvent.ACTION_DOWN,x,y)
            h.dispatch(MotionEvent.ACTION_UP,x,y)
            assertTrue(h.panel.overlayOpen)
            assertFalse(h.panel.isSearching)
            assertEquals(0,h.cancellations)
            h.panel.back()
            val textX=bar.exactCenterX()
            h.dispatch(MotionEvent.ACTION_DOWN,textX,y)
            h.dispatch(MotionEvent.ACTION_UP,textX,y)
            assertTrue(h.panel.isSearching)
            assertTrue(h.panel.footerBounds().isEmpty)
        } finally {h.close()}
    }

    @Test fun dragsTriggerEachShortcutOnceAndCancelButtonClicks() {
        for((dx,dy,expected)in listOf(Triple(100f,0f,"bar_back"),Triple(-100f,0f,"bar_forward"),Triple(0f,-100f,"bar_menu"))){
            val h=Harness()
            try {
                val menu=h.bounds(h.panel.menuAnchor)
                val x=menu.exactCenterX();val y=menu.exactCenterY()
                h.dispatch(MotionEvent.ACTION_DOWN,x,y)
                assertTrue(h.dispatch(MotionEvent.ACTION_MOVE,x+dx*.2f,y+dy*.2f).consume)
                assertEquals(1,h.cancellations)
                assertEquals(expected,h.dispatch(MotionEvent.ACTION_MOVE,x+dx,y+dy).direction)
                h.dispatch(MotionEvent.ACTION_MOVE,x+dx*1.2f,y+dy*1.2f)
                h.dispatch(MotionEvent.ACTION_UP,x+dx*1.2f,y+dy*1.2f)
                assertEquals(listOf(expected),h.commands)
                assertEquals(1,h.cancellations)
                assertFalse(h.panel.isSearching)
                assertEquals(expected=="bar_menu",h.panel.overlayOpen)
            } finally {h.close()}
        }
    }

    @Test fun smallDragAndMultitouchCannotBecomeTapsOrCommands() {
        val h=Harness()
        try {
            val bar=h.bar();val x=bar.exactCenterX();val y=bar.exactCenterY()
            h.dispatch(MotionEvent.ACTION_DOWN,x,y)
            h.dispatch(MotionEvent.ACTION_MOVE,x+25f,y)
            h.dispatch(MotionEvent.ACTION_UP,x+25f,y)
            assertFalse(h.panel.overlayOpen)
            assertTrue(h.commands.isEmpty())
            assertEquals(1,h.cancellations)

            h.dispatch(MotionEvent.ACTION_DOWN,x,y)
            h.dispatch(MotionEvent.ACTION_POINTER_DOWN,x,y)
            h.dispatch(MotionEvent.ACTION_POINTER_UP,x,y)
            h.dispatch(MotionEvent.ACTION_MOVE,x+100f,y)
            h.dispatch(MotionEvent.ACTION_UP,x+100f,y)
            assertFalse(h.panel.overlayOpen)
            assertTrue(h.commands.isEmpty())
            assertEquals(2,h.cancellations)
        } finally {h.close()}
    }

    @Test fun shortDragThenMultitouchOrCancelNeverCancelsChildTwice() {
        for(abort in listOf(MotionEvent.ACTION_POINTER_DOWN,MotionEvent.ACTION_CANCEL)){
            val h=Harness()
            try {
                val button=h.bounds(h.panel.menuAnchor);val x=button.exactCenterX();val y=button.exactCenterY()
                h.dispatch(MotionEvent.ACTION_DOWN,x,y)
                h.dispatch(MotionEvent.ACTION_MOVE,x-25f,y)
                assertEquals(1,h.cancellations)
                val outcome=h.dispatch(abort,x-25f,y)
                assertTrue(outcome.consume)
                assertFalse(outcome.cancelTouch)
                if(abort==MotionEvent.ACTION_POINTER_DOWN){
                    assertTrue(h.dispatch(MotionEvent.ACTION_POINTER_UP,x-25f,y).consume)
                    assertTrue(h.dispatch(MotionEvent.ACTION_MOVE,x-100f,y).consume)
                    assertTrue(h.dispatch(MotionEvent.ACTION_UP,x-100f,y).consume)
                }
                assertEquals(1,h.cancellations)
                assertTrue(h.commands.isEmpty())
                assertFalse(h.panel.overlayOpen)
                h.dispatch(MotionEvent.ACTION_DOWN,x,y)
                h.dispatch(MotionEvent.ACTION_UP,x,y)
                assertTrue(h.panel.overlayOpen)
                assertFalse(h.panel.isSearching)
            } finally {h.close()}
        }
    }

    @Test fun shortcutReachedOnUpDoesNotConsumeNextTap() {
        val h=Harness()
        try {
            val button=h.bounds(h.panel.menuAnchor);val x=button.exactCenterX();val y=button.exactCenterY()
            h.dispatch(MotionEvent.ACTION_DOWN,x,y)
            assertEquals("bar_forward",h.dispatch(MotionEvent.ACTION_UP,x-100f,y).direction)
            assertEquals(listOf("bar_forward"),h.commands)
            assertEquals(1,h.cancellations)
            h.dispatch(MotionEvent.ACTION_DOWN,x,y)
            h.dispatch(MotionEvent.ACTION_UP,x,y)
            assertTrue(h.panel.overlayOpen)
            assertFalse(h.panel.isSearching)
        } finally {h.close()}
    }

    @Test fun menuRemainsAvailableWithoutRendererAndMustStartInsideBar() {
        val h=Harness()
        try {
            val bar=h.bar();val x=bar.exactCenterX();val y=bar.exactCenterY()
            h.dispatch(MotionEvent.ACTION_DOWN,x,y-80f,web=null)
            h.dispatch(MotionEvent.ACTION_MOVE,x,y-180f,web=null)
            h.dispatch(MotionEvent.ACTION_UP,x,y-180f,web=null)
            assertTrue(h.commands.isEmpty())
            h.dispatch(MotionEvent.ACTION_DOWN,x,y,web=null)
            h.dispatch(MotionEvent.ACTION_MOVE,x,y-100f,web=null)
            h.dispatch(MotionEvent.ACTION_UP,x,y-100f,web=null)
            assertEquals(listOf("bar_menu"),h.commands)
            assertTrue(h.panel.overlayOpen)
            assertFalse(h.panel.isSearching)
            assertTrue(h.panel.footerBounds().isEmpty)
        } finally {h.close()}
    }

    @Test fun editFieldAndCanceledWebDomCallbackStayOutsideBarShortcuts() {
        val h=Harness()
        try {
            val page=h.bounds(h.page)
            val down=h.event(MotionEvent.ACTION_DOWN,page.left+40f,page.top+80f)
            h.gestures.accept(down,h.page,Rect(),true);down.recycle()
            val callback=shadowOf(h.page).lastEvaluatedJavascriptCallback
            assertNotNull(callback)
            val cancel=h.event(MotionEvent.ACTION_CANCEL,page.left+40f,page.top+80f)
            h.gestures.accept(cancel,h.page,Rect(),true);cancel.recycle()
            callback.onReceiveValue("true")
            val move=h.event(MotionEvent.ACTION_MOVE,page.left+150f,page.top+80f)
            assertFalse(h.gestures.accept(move,h.page,Rect(),true).consume);move.recycle()

            h.panel.openSearch(false)
            h.relayout()
            assertTrue(h.panel.footerBounds().isEmpty)
            val input=h.bounds(h.panel.input)
            val outcome=h.dispatch(MotionEvent.ACTION_DOWN,input.exactCenterX(),input.exactCenterY())
            assertFalse(outcome.consume)
            assertFalse(h.dispatch(MotionEvent.ACTION_MOVE,input.exactCenterX()+100f,input.exactCenterY()).consume)
            assertFalse(h.dispatch(MotionEvent.ACTION_UP,input.exactCenterX()+100f,input.exactCenterY()).consume)
            assertTrue(h.panel.isSearching)
            assertTrue(h.commands.isEmpty())
        } finally {h.close()}
    }
}
