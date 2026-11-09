package dev.omniflow.omniflow

import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.webkit.WebView

/** Conservative gesture arbitration. DOM classification is static local JS only.
 * Until its reply is received, web-content gestures remain owned by WebView. */
internal class BrowserGestureController(context: Context) {
    private val density=context.resources.displayMetrics.density
    private val touchSlop=ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val prefs=context.getSharedPreferences("omniflow_browser_gestures_v1",Context.MODE_PRIVATE)
    var settings=readSettings();private set
    private var serial=0L
    private var startX=0f;private var startY=0f
    private var footer=false;private var top=false;private var left=false;private var right=false
    private var safe=false;private var active=false;private var consumed=false
    private var footerDragged=false
    private fun readSettings():BrowserGestureSettings = try {
        BrowserGestureSettings(prefs.getInt("distance",64),prefs.getInt("edge",80),
            prefs.getString("down","refresh")!!,prefs.getString("right","prev")!!,
            prefs.getString("left","next")!!,prefs.getString("up","search")!!)
    } catch (_:Exception){ BrowserGestureSettings() }
    fun save(value:BrowserGestureSettings){
        prefs.edit().putInt("distance",value.distanceDp).putInt("edge",value.edgeDp)
            .putString("down",value.down).putString("right",value.right)
            .putString("left",value.left).putString("up",value.up).apply()
        settings=value
    }
    fun cancel(){serial++;active=false;consumed=false;safe=false;footerDragged=false;footer=false}
    data class Outcome(val consume:Boolean=false,val direction:String?=null,val cancelTouch:Boolean=false)
    fun accept(event:MotionEvent,browser:WebView?,footerRect:Rect,enabled:Boolean):Outcome {
        if (consumed && event.actionMasked != MotionEvent.ACTION_DOWN) {
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) cancel()
            return Outcome(consume = true)
        }
        if(!enabled){cancel();return Outcome()}
        if(event.actionMasked==MotionEvent.ACTION_POINTER_DOWN||event.actionMasked==MotionEvent.ACTION_CANCEL){
            val cancelFooter=active&&footer
            val cancelClick=cancelFooter&&!footerDragged
            cancel()
            // Once another finger joins an address-bar gesture, consume its tail.
            // It must not become a tap or trigger after the second finger leaves.
            if(cancelFooter&&event.actionMasked==MotionEvent.ACTION_POINTER_DOWN)consumed=true
            return Outcome(consume=cancelFooter,cancelTouch=cancelClick)
        }
        if(event.actionMasked==MotionEvent.ACTION_DOWN){
            serial++;val id=serial;consumed=false;safe=false;active=false;footerDragged=false
            startX=event.rawX;startY=event.rawY
            footer=footerRect.contains(startX.toInt(),startY.toInt())&&!footerRect.isEmpty
            if(footer){active=true;return Outcome()}
            if(browser==null)return Outcome()
            val rect=Rect();browser.getGlobalVisibleRect(rect)
            if(!footer&&!rect.contains(startX.toInt(),startY.toInt()))return Outcome()
            active=true;top=!browser.canScrollVertically(-1)
            var startInset=(18*density).toInt()
            var endInset=startInset
            if(Build.VERSION.SDK_INT>=29) {
                browser.rootWindowInsets?.systemGestureInsets?.let { insets ->
                    startInset=maxOf(insets.left,startInset)
                    endInset=maxOf(insets.right,endInset)
                }
            }
            val edge=(settings.edgeDp*density).coerceAtMost(rect.width()/2f)
            val px=startX-rect.left
            left=px>=startInset&&px<=edge
            right=px>=rect.width()-edge&&px<=rect.width()-endInset
            if(!footer){
                if(!BrowserGesturePolicy.needsDomInspection(top,left,right,settings)){
                    active=false;return Outcome()
                }
                val x=(event.rawX-rect.left)/density;val y=(event.rawY-rect.top)/density
                // CSS viewport scale may differ after page zoom: use current viewport ratio.
                val script="""(function(){try{
                    var x=$x * (window.innerWidth / ${rect.width()/density}), y=$y * (window.innerHeight / ${rect.height()/density});
                    if(window.getSelection && !window.getSelection().isCollapsed)return false;
                    var n=document.elementFromPoint(x,y);
                    if(!n)return false;
                    while(n&&n!==document.documentElement){
                      if(/^(INPUT|TEXTAREA|SELECT|BUTTON|A|VIDEO|AUDIO|CANVAS|IFRAME)$/.test(n.tagName)||n.isContentEditable)return false;
                      var s=getComputedStyle(n);
                      if(n.scrollWidth>n.clientWidth+2&&/(auto|scroll)/.test(s.overflowX))return false;
                      if(n!==document.body&&n.scrollHeight>n.clientHeight+2&&/(auto|scroll)/.test(s.overflowY))return false;
                      n=n.parentElement;
                    }return true;
                  }catch(e){return false;}})();""".trimIndent()
                browser.evaluateJavascript(script){answer->if(serial==id&&active)safe=answer=="true"}
            }
            return Outcome()
        }
        if(!active)return Outcome()
        if(footer){
            if(event.actionMasked!=MotionEvent.ACTION_MOVE&&event.actionMasked!=MotionEvent.ACTION_UP)return Outcome()
            val dx=event.rawX-startX;val dy=event.rawY-startY
            val cancelClick=!footerDragged&&dx*dx+dy*dy>touchSlop*touchSlop
            footerDragged=footerDragged||cancelClick
            val direction=BrowserGesturePolicy.addressBarDirection(dx/density,dy/density,settings.distanceDp)
            if(direction!=null){consumed=true;return Outcome(true,direction,cancelClick)}
            val intercept=footerDragged
            if(event.actionMasked==MotionEvent.ACTION_UP)cancel()
            return Outcome(consume=intercept,cancelTouch=cancelClick)
        }
        if(browser==null){cancel();return Outcome()}
        if(consumed){if(event.actionMasked==MotionEvent.ACTION_UP)cancel();return Outcome(consume=true)}
        if(event.actionMasked!=MotionEvent.ACTION_MOVE&&event.actionMasked!=MotionEvent.ACTION_UP)return Outcome()
        val direction=BrowserGesturePolicy.classify((event.rawX-startX)/density,(event.rawY-startY)/density,
            footer,top&&(!browser.canScrollVertically(-1)),left,right,safe,settings)
        if(direction!=null&&settings.action(direction)!="none"){
            consumed=true
            return Outcome(true,direction,cancelTouch=true)
        }
        if(event.actionMasked==MotionEvent.ACTION_UP)cancel()
        return Outcome()
    }
}
