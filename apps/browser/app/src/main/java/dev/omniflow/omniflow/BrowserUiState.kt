package dev.omniflow.omniflow

/** Browser-owned extraction of the existing chrome and gesture state machines. */
data class BrowserUiState(
    val search: Boolean = false, val menu: Boolean = false, val chromeHidden: Boolean = false,
) {
    fun openSearch(allActions: Boolean) = copy(search = true, menu = allActions, chromeHidden = false)
    fun closeSearch() = BrowserUiState()
    fun revealChrome() = copy(chromeHidden = false)
    fun toggleMenu() = copy(menu = !menu, chromeHidden = false)
    fun back(): BrowserUiState? = when {
        menu -> copy(menu = false)
        search -> closeSearch()
        else -> null // web history owns the next Back
    }
    fun scrolled(delta: Int, atTop: Boolean): BrowserUiState = when {
        search || menu -> this
        atTop || delta <= -13 -> copy(chromeHidden = false)
        delta >= 18 -> copy(chromeHidden = true)
        else -> this
    }
}

data class BrowserGestureSettings(
    val distanceDp: Int = 64, val edgeDp: Int = 80,
    val down: String = "refresh", val right: String = "prev",
    val left: String = "next", val up: String = "search",
) {
    init {
        require(distanceDp in 45..110 && edgeDp in 60..110)
        require(listOf(down,right,left,up).all { it in actions })
    }
    fun action(direction: String) = when(direction){"down"->down;"right"->right;"left"->left;"up"->up;else->"none"}
    companion object {val actions=setOf("refresh","prev","next","search","reader","media","tabs","none")}
}
object BrowserGesturePolicy {
    /** Native address bar shortcuts do not depend on web DOM or page gesture preferences. */
    fun addressBarDirection(dx:Float,dy:Float,distanceDp:Int):String? {
        if(kotlin.math.abs(dx)>=distanceDp&&kotlin.math.abs(dx)>kotlin.math.abs(dy)*1.4)
            return if(dx>0)"bar_back" else "bar_forward"
        if(dy<=-distanceDp&&-dy>kotlin.math.abs(dx)*1.25)return "bar_menu"
        return null
    }

    fun needsDomInspection(atTop:Boolean,left:Boolean,right:Boolean,settings:BrowserGestureSettings):Boolean =
        (atTop&&settings.down!="none")||(left&&settings.right!="none")||(right&&settings.left!="none")

    fun classify(dx:Float,dy:Float,footer:Boolean,atTop:Boolean,left:Boolean,right:Boolean,
                 webSafe:Boolean,settings:BrowserGestureSettings): String? {
        val distance=settings.distanceDp
        if(footer)return addressBarDirection(dx,dy,distance)
        if(!webSafe)return null
        if(kotlin.math.abs(dx)>=distance&&kotlin.math.abs(dx)>kotlin.math.abs(dy)*1.4){
            if(dx>0&&left)return "right"
            if(dx<0&&right)return "left"
        }
        if(dy>=distance&&dy>kotlin.math.abs(dx)*1.35&&atTop)return "down"
        return null
    }
}

/** UI-thread gate: one DOM inspection per document; repeated user taps share its result. */
internal class BrowserDomScanGate {
    private var serial = 0L
    private var pending: Long? = null
    private var panelRequested = false

    fun request(showResults: Boolean): Long? {
        panelRequested = panelRequested || showResults
        if (pending != null) return null
        return (++serial).also { pending = it }
    }

    /** null means an old document's callback; false is a completed background inspection. */
    fun complete(token: Long): Boolean? {
        if (pending != token) return null
        val showResults = panelRequested
        pending = null
        panelRequested = false
        return showResults
    }

    fun cancelPanelRequest() { panelRequested = false }
    fun invalidate() { serial++; pending = null; panelRequested = false }
}
