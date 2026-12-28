package com.orchbee.mobile.foldable

enum class Posture { OUTER_SINGLE, INNER_EXPANDED, BOOK_VERTICAL, FLEX_HORIZONTAL }
data class Hinge(val start: Int, val end: Int, val horizontalHalfOpen: Boolean)
data class Layout(
    val posture: Posture, val dualPaneAllowed: Boolean = false,
    val before: Int = 0, val gap: Int = 0, val after: Int = 0, val compact: Boolean = false,
    val stackedAllowed: Boolean = false, val dockTree: Boolean = false
)

object FoldableLayoutCalculator {
    fun hinge(start: Int, end: Int, horizontal: Boolean, separating: Boolean): Hinge? =
        if (separating) Hinge(start, end, horizontal) else null

    fun calculate(width: Int, height: Int, sidebar: Int, hinge: Hinge? = null): Layout {
        if (hinge == null) {
            if (width < 600) return Layout(Posture.OUTER_SINGLE)
            val fits = if (sidebar == 0) width >= 660 else width - sidebar - 8 >= 720
            return Layout(Posture.INNER_EXPANDED, fits, stackedAllowed = height >= 520, dockTree = width >= 920)
        }
        val extent = if (hinge.horizontalHalfOpen) height else width
        val before = hinge.start.coerceIn(0, extent)
        val end = hinge.end.coerceIn(before, extent)
        val after = extent - end
        val gap = end - before
        if (hinge.horizontalHalfOpen) {
            val small = minOf(before, after)
            return Layout(if (small < 112) Posture.OUTER_SINGLE else Posture.FLEX_HORIZONTAL,
                false, before, gap, after, small < 160)
        }
        return Layout(Posture.BOOK_VERTICAL,
            width >= 600 && before - sidebar - 4 >= 360 && after - 4 >= 360, before, gap, after)
    }
}
