package dev.omniflow.omniflow

/** API 35+ owns edge-to-edge padding; older windows keep framework adjustResize.
 * With decorFitsSystemWindows=false Android passes insets without fitting the
 * content a second time. Values are absolute pixels, never additions to padding.
 */
internal object RouterInsetsPolicy {
    data class Edges(val left: Int, val top: Int, val right: Int, val bottom: Int)

    fun padding(sdk: Int, barsAndCutout: Edges, ime: Edges): Edges? {
        if (sdk < 35) return null
        return Edges(
            maxOf(0,barsAndCutout.left,ime.left),
            maxOf(0,barsAndCutout.top,ime.top),
            maxOf(0,barsAndCutout.right,ime.right),
            maxOf(0,barsAndCutout.bottom,ime.bottom),
        )
    }
}
