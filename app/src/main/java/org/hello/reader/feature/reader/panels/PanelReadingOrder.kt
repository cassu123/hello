package org.hello.reader.feature.reader.panels

import kotlin.math.max
import kotlin.math.min
import org.hello.reader.feature.reader.NormalizedPanelRect

/**
 * Part C of the Guided Panels engine plan: the order panels are read in.
 *
 * Works on the final panel boxes, whatever method found them:
 * 1. **Spreads** (pages wider than 1.25:1): when no panel crosses the spine, each page is read on
 *    its own (left page first; right page first in RTL).
 * 2. **Rows:** where a break runs across the whole group, read top to bottom.
 * 3. **Columns:** where only a vertical break exists, a column beside a single tall panel is read
 *    down first; two columns that are both subdivided at different heights (staggered) are read
 *    across in rows, the way the eye moves from one top panel to its neighbour.
 * 4. **Insets** (a box at least 80% inside a bigger one): read just before their host when they sit
 *    in its leading top corner (top-left, top-right in RTL), otherwise just after it.
 *
 * Box edges include the detector's breathing margin, so neighbours across a thin gutter overlap a
 * little: breaks and rows allow [TOLERANCE] of overlap.
 */
internal object PanelReadingOrder {

    private const val TOLERANCE = 0.03f
    private const val SPREAD_ASPECT = 1.25f
    private const val SPINE_LEFT = 0.52f
    private const val SPINE_RIGHT = 0.48f
    private const val INSET_INSIDE = 0.80f

    fun order(panels: List<NormalizedPanelRect>, isRtl: Boolean, pageAspect: Float): List<NormalizedPanelRect> {
        if (panels.size < 2) return panels
        val insets = panels.filter { p -> hostOf(p, panels) != null }
        val blocks = panels.filter { it !in insets }
        val ordered = orderSpreadOrBlock(blocks, isRtl, pageAspect).toMutableList()
        for (inset in insets) {
            val host = hostOf(inset, panels) ?: continue
            val hostIdx = ordered.indexOf(host)
            if (hostIdx < 0) {
                ordered += inset
                continue
            }
            val leadingX = if (isRtl) inset.centerX > host.centerX else inset.centerX < host.centerX
            val leading = leadingX && inset.centerY < host.centerY
            if (leading) {
                ordered.add(hostIdx, inset)
            } else {
                // After the host and after any inset already placed after it.
                var at = hostIdx + 1
                while (at < ordered.size && hostOf(ordered[at], panels) == host) at++
                ordered.add(at, inset)
            }
        }
        return ordered
    }

    /** The smallest box that holds at least 80% of [p], or null when [p] is not an inset. */
    private fun hostOf(p: NormalizedPanelRect, all: List<NormalizedPanelRect>): NormalizedPanelRect? =
        all.filter { it !== p && it.area > p.area && insideFraction(p, it) >= INSET_INSIDE }.minByOrNull { it.area }

    private fun insideFraction(inner: NormalizedPanelRect, outer: NormalizedPanelRect): Float {
        val iw = (min(inner.right, outer.right) - max(inner.left, outer.left)).coerceAtLeast(0f)
        val ih = (min(inner.bottom, outer.bottom) - max(inner.top, outer.top)).coerceAtLeast(0f)
        val area = (inner.right - inner.left) * (inner.bottom - inner.top)
        return if (area <= 0f) 0f else iw * ih / area
    }

    private fun orderSpreadOrBlock(ps: List<NormalizedPanelRect>, isRtl: Boolean, pageAspect: Float): List<NormalizedPanelRect> {
        if (pageAspect > SPREAD_ASPECT && ps.size >= 2) {
            val left = ps.filter { it.right <= SPINE_LEFT }
            val right = ps.filter { it.left >= SPINE_RIGHT }
            if (left.isNotEmpty() && right.isNotEmpty() && left.size + right.size == ps.size) {
                val first = if (isRtl) right else left
                val second = if (isRtl) left else right
                return xyOrder(first, isRtl) + xyOrder(second, isRtl)
            }
        }
        return xyOrder(ps, isRtl)
    }

    private fun xyOrder(ps: List<NormalizedPanelRect>, isRtl: Boolean): List<NormalizedPanelRect> {
        if (ps.size < 2) return ps
        horizontalBreak(ps)?.let { y ->
            val above = ps.filter { it.bottom <= y + TOLERANCE }
            return xyOrder(above, isRtl) + xyOrder(ps - above.toSet(), isRtl)
        }
        verticalBreak(ps)?.let { x ->
            val left = ps.filter { it.right <= x + TOLERANCE }
            val right = ps - left.toSet()
            if (left.size >= 2 && right.size >= 2) return rowOrder(ps, isRtl)
            val first = if (isRtl) right else left
            val second = if (isRtl) left else right
            return xyOrder(first, isRtl) + xyOrder(second, isRtl)
        }
        return rowOrder(ps, isRtl)
    }

    /** The highest y where every box ends above it or starts below it (within tolerance). */
    private fun horizontalBreak(ps: List<NormalizedPanelRect>): Float? =
        ps.map { it.bottom }.sorted().firstOrNull { y ->
            val above = ps.count { it.bottom <= y + TOLERANCE }
            above in 1 until ps.size && ps.all { it.bottom <= y + TOLERANCE || it.top >= y - TOLERANCE }
        }

    /** The leftmost x where every box ends left of it or starts right of it (within tolerance). */
    private fun verticalBreak(ps: List<NormalizedPanelRect>): Float? =
        ps.map { it.right }.sorted().firstOrNull { x ->
            val left = ps.count { it.right <= x + TOLERANCE }
            left in 1 until ps.size && ps.all { it.right <= x + TOLERANCE || it.left >= x - TOLERANCE }
        }

    /** Rows by top edge: a box joins the current row while it starts above the row's first bottom. */
    private fun rowOrder(ps: List<NormalizedPanelRect>, isRtl: Boolean): List<NormalizedPanelRect> {
        val byTop = ps.sortedWith(compareBy({ it.top }, { if (isRtl) -it.right else it.left }))
        val rows = ArrayList<MutableList<NormalizedPanelRect>>()
        var rowBottom = 0f
        for (p in byTop) {
            if (rows.isNotEmpty() && p.top < rowBottom - TOLERANCE) {
                rows.last() += p
                rowBottom = min(rowBottom, p.bottom)
            } else {
                rows += mutableListOf(p)
                rowBottom = p.bottom
            }
        }
        return rows.flatMap { row -> if (isRtl) row.sortedByDescending { it.right } else row.sortedBy { it.left } }
    }
}
