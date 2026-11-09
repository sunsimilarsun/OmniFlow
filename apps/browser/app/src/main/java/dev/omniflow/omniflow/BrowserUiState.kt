package dev.omniflow.omniflow

/** Browser-owned extraction of the existing chrome and gesture state machines. */
data class BrowserUiState(
    val search: Boolean = false, val menu: Boolean = false, val chromeHidden: Boolean = false,
) {
    fun openSearch(allActions: Boolean) = copy(search = true, menu = allActions, chromeHidden = false)
    fun closeSearch() = BrowserUiState()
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
    fun classify(dx:Float,dy:Float,footer:Boolean,atTop:Boolean,left:Boolean,right:Boolean,
                 webSafe:Boolean,settings:BrowserGestureSettings): String? {
        val distance=settings.distanceDp
        if(footer)return if(dy<=-distance&&-dy>kotlin.math.abs(dx)*1.25)"up" else null
        if(!webSafe)return null
        if(kotlin.math.abs(dx)>=distance&&kotlin.math.abs(dx)>kotlin.math.abs(dy)*1.4){
            if(dx>0&&left)return "right"
            if(dx<0&&right)return "left"
        }
        if(dy>=distance&&dy>kotlin.math.abs(dx)*1.35&&atTop)return "down"
        return null
    }
}
