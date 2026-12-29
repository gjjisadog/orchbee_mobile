package com.orchbee.mobile.foldable

enum class Posture { OUTER_SINGLE, INNER_EXPANDED, BOOK_VERTICAL, FLEX_HORIZONTAL }
data class Hinge(val start: Int, val end: Int, val horizontalHalfOpen: Boolean)
data class Layout(
    val posture: Posture, val dualPaneAllowed: Boolean = false,
    val before: Int = 0, val gap: Int = 0, val after: Int = 0, val compact: Boolean = false,
    val stackedAllowed: Boolean = false, val dockTree: Boolean = false,
    val threePaneAllowed: Boolean = false, val sidebarsExclusive: Boolean = false,
    val leftSidebarWidthDp: Int = 236, val rightSidebarWidthDp: Int = 288
)

object FoldableLayoutCalculator {
    fun hinge(start: Int, end: Int, horizontal: Boolean, separating: Boolean): Hinge? =
        if (separating) Hinge(start, end, horizontal) else null

    fun calculate(width: Int, height: Int, sidebar: Int = 0, hinge: Hinge? = null,
                  leftSidebarWidthDp: Int = 236, rightSidebarWidthDp: Int = 288): Layout {
        val left = leftSidebarWidthDp.coerceIn(196, 300)
        val cap = if (hinge == null && width in 600..959) minOf(340, (width * 0.45).toInt()) else 380
        val right = rightSidebarWidthDp.coerceIn(240, cap)
        if (hinge == null) {
            if (width < 600) return Layout(Posture.OUTER_SINGLE, leftSidebarWidthDp = left, rightSidebarWidthDp = right)
            val fits = if (sidebar == 0) width >= 660 else width - sidebar - 8 >= 720
            return Layout(Posture.INNER_EXPANDED, fits, stackedAllowed = height >= 520, dockTree = width >= 920,
                threePaneAllowed = width >= 960, sidebarsExclusive = width < 960,
                leftSidebarWidthDp = left, rightSidebarWidthDp = right)
        }
        val extent = if (hinge.horizontalHalfOpen) height else width
        val before = hinge.start.coerceIn(0, extent)
        val end = hinge.end.coerceIn(before, extent)
        val after = extent - end
        val gap = end - before
        if (hinge.horizontalHalfOpen) {
            val small = minOf(before, after)
            return Layout(if (small < 112) Posture.OUTER_SINGLE else Posture.FLEX_HORIZONTAL,
                false, before, gap, after, small < 160, leftSidebarWidthDp = left, rightSidebarWidthDp = right)
        }
        return Layout(Posture.BOOK_VERTICAL,
            width >= 600 && before - sidebar - 4 >= 360 && after - 4 >= 360, before, gap, after,
            leftSidebarWidthDp = minOf(left, before), rightSidebarWidthDp = minOf(right, after))
    }
}
