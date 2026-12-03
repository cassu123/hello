package org.hello.reader.feature.reader.panelbench

import kotlin.math.ln
import org.hello.reader.feature.reader.ComicPanelDetector
import org.hello.reader.feature.reader.NormalizedPanelRect
import org.hello.reader.feature.reader.panels.GridRegion
import org.hello.reader.feature.reader.panels.PanelConfidence
import org.hello.reader.feature.reader.panels.PanelPageFeatures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Part B4 confidence (Step 4). Expected values are worked out by hand in the comments. */
class PanelConfidenceTest {

    @Test
    fun theLogisticModelMatchesHandComputedValues() {
        // z = −1 + 1×0.5 + 2×0.25 = 0 → 0.5.
        assertEquals(0.5f, PanelConfidence.confidence(floatArrayOf(0.5f, 0.25f), floatArrayOf(1f, 2f), -1f), 1e-6f)
        // z = ln 3 → 1 / (1 + 1/3) = 0.75.
        assertEquals(0.75f, PanelConfidence.confidence(floatArrayOf(0f), floatArrayOf(5f), ln(3f)), 1e-6f)
    }

    @Test
    fun agreementIsTheMatchedF1BetweenTwoLayouts() {
        val a = NormalizedPanelRect(0f, 0f, 0.5f, 0.5f)
        val b = NormalizedPanelRect(0.5f, 0.5f, 1f, 1f)
        // One of two panels matched by a one-panel layout: F1 = 2 × 1 / (2 + 1) = 0.666667.
        assertEquals(0.666667f, PanelConfidence.matchedF1(listOf(a, b), listOf(a)), 1e-5f)
        assertEquals(1f, PanelConfidence.matchedF1(listOf(a, b), listOf(b, a)), 1e-6f)
        assertEquals(0f, PanelConfidence.matchedF1(listOf(a), listOf(b)), 0f)
    }

    @Test
    fun theGutterRingCountsCleanCellsAroundEachBox() {
        // 6×6 grid, one box over cells x 1..2, y 1..2. Its ring is 8 cells (2 above, 2 below,
        // 2 left, 2 right). All gutter except (3, 1): 7 / 8 = 0.875.
        val gw = 6
        val gh = 6
        val gutter = BooleanArray(gw * gh) { true }
        gutter[1 * gw + 3] = false
        val f = PanelPageFeatures(
            srcWidth = 60, srcHeight = 60, gw = gw, gh = gh,
            rgbGrid = IntArray(gw * gh), lumaGrid = IntArray(gw * gh), cellContrast = IntArray(gw * gh),
            gutterColor = null, gutterTolerance = 30, isGutter = gutter,
            horizEdge = IntArray(gw * gh), vertEdge = IntArray(gw * gh), edgeMag = IntArray(gw * gh),
            fgMask = BooleanArray(gw * gh), activeRegion = GridRegion(0, 0, gw, gh),
        )
        assertEquals(0.875f, PanelConfidence.gutterRing(listOf(GridRegion(1, 1, 3, 3)), f), 1e-6f)
        // A box covering the whole grid has no ring to judge: treated as clean.
        assertEquals(1f, PanelConfidence.gutterRing(listOf(GridRegion(0, 0, gw, gh)), f), 0f)
    }

    @Test
    fun aCleanGridIsKeptWhileWrongDarkArtLayoutsFallBackToTheFullPage() {
        val clean = SyntheticPageGenerator.generatePage(ComicLayoutClass.CLEAN_GRID_LIGHT, SyntheticPageGenerator.TRAIN_SEED_BASE)
        val c = ComicPanelDetector.detectDetailed(clean.width, clean.height, clean.isRtl, pixelRgbAt = clean::pixelRgbAt)
        assertFalse("a clean grid must keep its panels (confidence ${c.confidence})", c.gatedToFullPage)
        assertTrue(c.confidence!! >= PanelConfidence.THRESHOLD)

        // On the TRAIN split the detector's dark-art layouts are almost always wrong; the gate must
        // turn most of them into the full page (8 pages, at least 6).
        var wrongBefore = 0
        var gatedWrong = 0
        for (i in 0 until 8) {
            val page = SyntheticPageGenerator.generatePage(
                ComicLayoutClass.DARK_ART_ON_DARK_GUTTER,
                SyntheticPageGenerator.TRAIN_SEED_BASE + ComicLayoutClass.DARK_ART_ON_DARK_GUTTER.ordinal * 1_000L + i,
                index = i,
            )
            val d = ComicPanelDetector.detectDetailed(page.width, page.height, page.isRtl, pixelRgbAt = page::pixelRgbAt)
            val before = PanelMetrics.evaluatePage(page, DetectionResult(d.chosenPanels), 0.0)
            if (before.f1At50 < 0.75f || before.areaCoverage < 0.95f) {
                wrongBefore++
                if (d.gatedToFullPage) gatedWrong++
            }
        }
        assertTrue("expected wrong dark-art layouts to test ($wrongBefore)", wrongBefore >= 6)
        assertTrue("the gate must catch most wrong layouts: $gatedWrong of $wrongBefore", gatedWrong >= wrongBefore - 2)
    }
}
