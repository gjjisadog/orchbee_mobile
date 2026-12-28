package com.orchbee.mobile.foldable

enum class Posture { OUTER_SINGLE, INNER_EXPANDED, FLEX_HORIZONTAL }
data class Hinge(val start: Int, val end: Int, val horizontalHalfOpen: Boolean)
data class Layout(
    val posture: Posture, val dualPaneAllowed: Boolean = false,
    val before: Int = 0, val gap: Int = 0, val after: Int = 0, val compact: Boolean = false
)

object FoldableLayoutCalculator {
    fun calculate(width: Int, height: Int, sidebar: Int, hinge: Hinge? = null): Layout {
        if (hinge == null) return if (width < 600) Layout(Posture.OUTER_SINGLE)
            else Layout(Posture.INNER_EXPANDED, width - sidebar - 8 >= 720)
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
        return Layout(if (width >= 600) Posture.INNER_EXPANDED else Posture.OUTER_SINGLE,
            width >= 600 && before - sidebar - 4 >= 360 && after - 4 >= 360, before, gap, after)
    }
}
