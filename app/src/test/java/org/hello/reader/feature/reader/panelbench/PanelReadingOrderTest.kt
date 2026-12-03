package org.hello.reader.feature.reader.panelbench

import org.hello.reader.feature.reader.NormalizedPanelRect
import org.hello.reader.feature.reader.panels.PanelReadingOrder
import org.junit.Assert.assertEquals
import org.junit.Test

/** Part C reading order (Step 5): each rule on a hand-made layout, shuffled input. */
class PanelReadingOrderTest {
    private fun r(l: Float, t: Float, rt: Float, b: Float) = NormalizedPanelRect(l, t, rt, b)
    private fun order(ps: List<NormalizedPanelRect>, rtl: Boolean = false, aspect: Float = 0.66f) =
        PanelReadingOrder.order(ps.reversed(), rtl, aspect)

    @Test
    fun rowsTopToBottomThenLeftToRightOrRightToLeft() {
        val banner = r(0.02f, 0.02f, 0.98f, 0.40f)
        val bl = r(0.02f, 0.42f, 0.49f, 0.98f)
        val br = r(0.51f, 0.42f, 0.98f, 0.98f)
        assertEquals(listOf(banner, bl, br), order(listOf(banner, bl, br)))
        assertEquals(listOf(banner, br, bl), order(listOf(banner, bl, br), rtl = true))
    }

    @Test
    fun staggeredColumnsAreReadAcrossInRows() {
        // Left column breaks at 0.40, right column at 0.62: no full-width break.
        val p1 = r(0.02f, 0.02f, 0.49f, 0.40f)
        val p2 = r(0.51f, 0.02f, 0.98f, 0.62f)
        val p3 = r(0.02f, 0.42f, 0.49f, 0.98f)
        val p4 = r(0.51f, 0.64f, 0.98f, 0.98f)
        assertEquals(listOf(p1, p2, p3, p4), order(listOf(p1, p2, p3, p4)))
    }

    @Test
    fun aColumnBesideOneTallPanelIsReadDownFirst() {
        val l1 = r(0.02f, 0.02f, 0.49f, 0.32f)
        val l2 = r(0.02f, 0.34f, 0.49f, 0.65f)
        val l3 = r(0.02f, 0.67f, 0.49f, 0.98f)
        val tall = r(0.51f, 0.02f, 0.98f, 0.98f)
        assertEquals(listOf(l1, l2, l3, tall), order(listOf(l1, l2, l3, tall)))
        // RTL: the tall right panel comes first, then the left column top to bottom.
        assertEquals(listOf(tall, l1, l2, l3), order(listOf(l1, l2, l3, tall), rtl = true))
    }

    @Test
    fun aSpreadIsReadOnePageAtATime() {
        val lt = r(0.02f, 0.03f, 0.49f, 0.49f)
        val lb = r(0.02f, 0.51f, 0.49f, 0.97f)
        val rt = r(0.51f, 0.03f, 0.98f, 0.49f)
        val rb = r(0.51f, 0.51f, 0.98f, 0.97f)
        assertEquals(listOf(lt, lb, rt, rb), order(listOf(lt, rt, lb, rb), aspect = 1.5f))
        assertEquals(listOf(rt, rb, lt, lb), order(listOf(lt, rt, lb, rb), rtl = true, aspect = 1.5f))
        // A portrait page with the same boxes is read in rows instead.
        assertEquals(listOf(lt, rt, lb, rb), order(listOf(lt, rt, lb, rb)))
    }

    @Test
    fun insetsAreReadBeforeOrAfterTheirHostByPosition() {
        val host = r(0.02f, 0.02f, 0.98f, 0.60f)
        val below = r(0.02f, 0.62f, 0.98f, 0.98f)
        val topLeft = r(0.05f, 0.05f, 0.35f, 0.25f)
        val bottomRight = r(0.60f, 0.35f, 0.95f, 0.57f)
        assertEquals(listOf(topLeft, host, below), order(listOf(host, topLeft, below)))
        assertEquals(listOf(host, bottomRight, below), order(listOf(host, bottomRight, below)))
        // In RTL the leading corner is top-right, so a top-left inset comes after its host.
        assertEquals(listOf(host, topLeft, below), order(listOf(host, topLeft, below), rtl = true))
    }
}
