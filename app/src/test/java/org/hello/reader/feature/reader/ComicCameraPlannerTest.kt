package org.hello.reader.feature.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Camera v2 planning (Step 6a). Expected values are worked out by hand in the comments.
 *
 * Reference screen: a 1200×2000 px viewport showing a 600×1000 page, so the page is drawn at
 * 1200×2000 (fit scale 2). At 20 px/mm the drawn page is 100 mm tall; the page's aspect 0.6 is
 * narrower than print (168/259 = 0.649), so its printed height is 259 mm and the print ratio at
 * zoom 1 is 100 / 259 = 0.386100. Readable zoom = 0.75 / 0.386100 = 1.942500.
 */
class ComicCameraPlannerTest {

    private fun geom(
        pxPerMm: Float = 20f,
        detailWidth: Float = 2400f,
        viewportW: Float = 1200f,
        viewportH: Float = 2000f,
        drawnW: Float = 1200f,
        drawnH: Float = 2000f,
    ) = CameraGeometry(
        viewportWidth = viewportW,
        viewportHeight = viewportH,
        drawnWidth = drawnW,
        drawnHeight = drawnH,
        pxPerMmX = pxPerMm,
        pxPerMmY = pxPerMm,
        detailWidth = detailWidth,
    )

    private fun rect(l: Float, t: Float, r: Float, b: Float) = NormalizedPanelRect(l, t, r, b)

    // ── Readable zoom and caps ──────────────────────────────────────────────────────────────────

    @Test
    fun printRatioReadableZoomAndCapsFollowTheScreenAndThePage() {
        val g = geom()
        assertEquals(0.386100f, ComicCameraPlanner.printRatioAtScale1(g), 1e-5f)
        assertEquals(1.942500f, ComicCameraPlanner.readableScale(g), 1e-4f)
        // Comfort cap 2.5 / 0.386100 = 6.475; detail cap 2 × 2400 / 1200 = 4.0 → 4.0.
        assertEquals(4.0f, ComicCameraPlanner.maxScale(g), 1e-4f)
        // No detail figure: only the comfort cap applies.
        assertEquals(6.475f, ComicCameraPlanner.maxScale(geom(detailWidth = 0f)), 1e-3f)
        // A low-detail page (600 px across, drawn 1200 wide): 2 × 600 / 1200 = 1.0, never below 1.
        assertEquals(1.0f, ComicCameraPlanner.maxScale(geom(detailWidth = 600f)), 1e-4f)
        // A tablet-like density (8 px/mm): 250 mm drawn / 259 = 0.965251 → readable 0.777000.
        assertEquals(0.777000f, ComicCameraPlanner.readableScale(geom(pxPerMm = 8f)), 1e-4f)
    }

    @Test
    fun aSpreadIsMeasuredAgainstTwoPrintedPagesSideBySide() {
        // 2400×1200 drawn (aspect 2.0) is wider than two pages (336/259 = 1.297): printed height
        // 336 / 2 = 168 mm. Drawn height 1200 / 20 = 60 mm → ratio 60 / 168 = 0.357143.
        val g = geom(viewportW = 2400f, viewportH = 1200f, drawnW = 2400f, drawnH = 1200f)
        assertEquals(0.357143f, ComicCameraPlanner.printRatioAtScale1(g), 1e-5f)
    }

    @Test
    fun withoutAKnownScreenSizeTheLegacyRulesApply() {
        val g = geom(pxPerMm = 0f)
        assertEquals(0f, ComicCameraPlanner.readableScale(g), 0f)
        assertEquals(ComicCameraPlanner.LEGACY_MAX_SCALE, ComicCameraPlanner.maxScale(g), 0f)
        // A tall panel is fitted, not stepped: padded fit min(0.96×1200/480, 0.94×2000/1800) = 1.044444.
        val shots = ComicCameraPlanner.plan(listOf(rect(0.05f, 0.05f, 0.45f, 0.95f)), g, isRtl = false)
        assertEquals(1, shots.size)
        assertEquals(1.044444f, shots[0].scale, 1e-4f)
    }

    @Test
    fun anUnmeasuredPageGetsOneWholePageShotPerPanel() {
        val g = geom(viewportW = 0f, viewportH = 0f)
        val shots = ComicCameraPlanner.plan(listOf(rect(0f, 0f, 0.5f, 0.5f), rect(0.5f, 0.5f, 1f, 1f)), g, false)
        assertEquals(2, shots.size)
        assertTrue(shots.all { it.scale == 1f && it.offsetX == 0f && it.offsetY == 0f })
    }

    // ── One shot per panel ──────────────────────────────────────────────────────────────────────

    @Test
    fun aPanelThatFitsReadablyGetsOneCentredShot() {
        // 480×600 px panel: fit min(0.96×1200/480 = 2.4, 0.94×2000/600 = 3.1333) = 2.4 ≥ 1.9425.
        // Centre (0.3, 0.25): raw offsets (+240×2.4, +500×2.4) = (576, 1200), inside the clamps
        // (±840 horizontally, ±1400 vertically).
        val shots = ComicCameraPlanner.plan(listOf(rect(0.1f, 0.1f, 0.5f, 0.4f)), geom(), false)
        assertEquals(1, shots.size)
        val s = shots[0]
        assertEquals(2.4f, s.scale, 1e-4f)
        assertEquals(576f, s.offsetX, 0.01f)
        assertEquals(1200f, s.offsetY, 0.01f)
        assertFalse(s.isStepped)
        assertFalse(s.isGroup)
    }

    @Test
    fun theCameraNeverShowsPastThePageEdge() {
        // A corner panel at 2.4×: raw offsetX = +0.4×1200×2.4 = 1152, clamped to 840.
        val s = ComicCameraPlanner.plan(listOf(rect(0f, 0f, 0.2f, 0.2f)), geom(detailWidth = 1440f), false)[0]
        // Detail cap 2×1440/1200 = 2.4; the 240×400 panel would fit at min(4.8, 4.7) = 4.7, capped to 2.4.
        assertEquals(2.4f, s.scale, 1e-4f)
        assertEquals(840f, s.offsetX, 0.01f)
    }

    // ── Stepping through tall and wide panels ───────────────────────────────────────────────────

    @Test
    fun aTallPanelIsReadInTwoOverlappingStepsTopToBottom() {
        // 480×1800 px: fit 1.044444 < readable 1.9425. Short side fills at 1152/480 = 2.4, so the
        // zoom is min(2.4, 4.0, max(1.9425, 1.0444)) = 1.9425. Window 1880 / 1.9425 = 967.82 px;
        // steps = ceil((1800/967.82 − 1) / 0.9) + 1 = 2. Window 0.483912 of the page height;
        // span 0.9 − 0.483912 = 0.416088: steps at top 0.05 and 0.466088.
        val shots = ComicCameraPlanner.plan(listOf(rect(0.05f, 0.05f, 0.45f, 0.95f)), geom(), false)
        assertEquals(2, shots.size)
        assertTrue(shots.all { it.firstPanel == 0 && it.subStepCount == 2 })
        assertEquals(listOf(0, 1), shots.map { it.subStep })
        assertEquals(1.9425f, shots[0].scale, 1e-3f)
        assertEquals(0.05f, shots[0].focus.top, 1e-4f)
        assertEquals(0.533912f, shots[0].focus.bottom, 1e-3f)
        assertEquals(0.466088f, shots[1].focus.top, 1e-3f)
        assertEquals(0.95f, shots[1].focus.bottom, 1e-4f)
        // Consecutive windows overlap by at least 10% of a window.
        val overlap = shots[0].focus.bottom - shots[1].focus.top
        assertTrue("overlap $overlap", overlap >= 0.1f * 0.483912f - 1e-4f)
    }

    @Test
    fun aVeryTallPanelIsCappedAtThreeStepsWithALowerZoom() {
        // At 30 px/mm: 66.67 mm / 259 = 0.257400 → readable 2.913752. Panel 96×2000 px fits at 1.0.
        // At 2.9138 the window is 645.2 px → 4 steps, too many, so the zoom drops to
        // 1880 × (1 + 0.9 × 2) / 2000 = 2.632: window 714.29 px (0.357143), three steps at
        // 0, 0.321429 and 0.642857.
        val shots = ComicCameraPlanner.plan(listOf(rect(0.40f, 0f, 0.48f, 1f)), geom(pxPerMm = 30f), false)
        assertEquals(3, shots.size)
        assertEquals(2.632f, shots[0].scale, 1e-3f)
        assertEquals(0f, shots[0].focus.top, 1e-4f)
        assertEquals(0.321429f, shots[1].focus.top, 1e-3f)
        assertEquals(0.642857f, shots[2].focus.top, 1e-3f)
        assertEquals(1f, shots[2].focus.bottom, 1e-4f)
    }

    @Test
    fun aWidePanelStepsInTheReadingDirection() {
        // 1200×200 px strip: fit 1.0. Readable 1.9425; window 1152 / 1.9425 = 593.05 px →
        // steps = ceil((1200/593.05 − 1)/0.9) + 1 = 3.
        val strip = listOf(rect(0f, 0.40f, 1f, 0.50f))
        val ltr = ComicCameraPlanner.plan(strip, geom(), isRtl = false)
        val rtl = ComicCameraPlanner.plan(strip, geom(), isRtl = true)
        assertEquals(3, ltr.size)
        assertEquals(3, rtl.size)
        assertEquals(0f, ltr.first().focus.left, 1e-4f)
        assertEquals(1f, ltr.last().focus.right, 1e-4f)
        assertEquals(1f, rtl.first().focus.right, 1e-4f)
        assertEquals(0f, rtl.last().focus.left, 1e-4f)
    }

    @Test
    fun steppingIsSkippedWhenItWouldBarelyZoomIn() {
        // 576×1044.4 px: fit min(2.0, 1.8) = 1.8 < readable 1.9425, but stepping would zoom to
        // 1.9425 < 1.8 × 1.15 = 2.07: not worth the extra tap, so one shot at 1.8.
        val shots = ComicCameraPlanner.plan(listOf(rect(0.1f, 0.1f, 0.58f, 0.62222f)), geom(), false)
        assertEquals(1, shots.size)
        assertEquals(1.8f, shots[0].scale, 1e-3f)
    }

    @Test
    fun aWholePageRegionIsNeverZoomedOrStepped() {
        val shots = ComicCameraPlanner.plan(listOf(ComicPanelDetector.FULL_PAGE_OVERVIEW), geom(pxPerMm = 30f), false)
        assertEquals(1, shots.size)
        assertEquals(1f, shots[0].scale, 0f)
    }

    // ── Grouping tiny panels ────────────────────────────────────────────────────────────────────

    @Test
    fun tinyNeighboursOnOneRowAreShownTogether() {
        // Each 120×100 px panel fits at 9.6, capped to 4.0: 480×400 px = 8% of the view → tiny.
        // Their union (264×100 px) fits at min(4.3636, 18.8) → capped 4.0 ≥ readable: one group.
        val panels = listOf(
            rect(0.10f, 0.10f, 0.20f, 0.15f),
            rect(0.22f, 0.10f, 0.32f, 0.15f),
            rect(0.10f, 0.30f, 0.50f, 0.60f), // 480×600 px: fits readably at 2.4, not tiny
        )
        val shots = ComicCameraPlanner.plan(panels, geom(), false)
        assertEquals(2, shots.size)
        assertEquals(0, shots[0].firstPanel)
        assertEquals(1, shots[0].lastPanel)
        assertTrue(shots[0].isGroup)
        assertEquals(4.0f, shots[0].scale, 1e-4f)
        assertEquals(2, shots[1].firstPanel)
    }

    @Test
    fun tinyPanelsOnDifferentRowsOrAroundAnotherPanelStayApart() {
        val differentRows = listOf(rect(0.10f, 0.10f, 0.20f, 0.15f), rect(0.10f, 0.20f, 0.20f, 0.25f))
        assertEquals(2, ComicCameraPlanner.plan(differentRows, geom(), false).size)

        // A third tiny panel sits between them in the union box but later in reading order.
        val wrapped = listOf(
            rect(0.10f, 0.10f, 0.20f, 0.15f),
            rect(0.40f, 0.10f, 0.50f, 0.15f),
            rect(0.25f, 0.105f, 0.35f, 0.145f),
        )
        val shots = ComicCameraPlanner.plan(wrapped, geom(), false)
        // Panel 0 stays on its own (grouping it with 1 would wrap panel 2); 1 and 2 may group.
        assertEquals(0, shots[0].firstPanel)
        assertEquals("panel 0 must not group around panel 2", 0, shots[0].lastPanel)
    }

    @Test
    fun onALowDetailPageTinyPanelsGroupAtTheCap() {
        // Detail 1000 px across, drawn 1200: cap 2 × 1000 / 1200 = 1.666667, below readable 1.9425.
        // Two 240×400 px panels each fit at 4.7 (> cap) and fill 400×667 px = 11% at the cap: tiny.
        // Their union (504×400 px) fits at min(2.2857, 4.7) → capped 1.666667 = the cap: they group.
        // A third one makes the union 768 px wide: fit 1.5 < cap, so it starts its own shot.
        val g = geom(detailWidth = 1000f)
        assertEquals(1.666667f, ComicCameraPlanner.maxScale(g), 1e-4f)
        val row = listOf(
            rect(0.05f, 0.10f, 0.25f, 0.30f),
            rect(0.27f, 0.10f, 0.47f, 0.30f),
            rect(0.49f, 0.10f, 0.69f, 0.30f),
        )
        val shots = ComicCameraPlanner.plan(row, g, false)
        assertEquals(2, shots.size)
        assertEquals(0 to 1, shots[0].firstPanel to shots[0].lastPanel)
        assertEquals(1.666667f, shots[0].scale, 1e-4f)
        assertEquals(2 to 2, shots[1].firstPanel to shots[1].lastPanel)
    }

    @Test
    fun tallPanelsThatFitReadablyAreNotTinyEvenIfTheyFillLittleOfTheView() {
        // 240×940 px each: fit min(4.8, 0.94×2000/940 = 2.0) = 2.0 ≥ readable, so one shot each.
        // Shown 480×1880 px = 37.6% of the view, but limited by height, not by the 4.0 cap:
        // not tiny, so the two columns are not merged into one shot.
        val columns = listOf(rect(0.05f, 0.05f, 0.25f, 0.52f), rect(0.27f, 0.05f, 0.47f, 0.52f))
        val shots = ComicCameraPlanner.plan(columns, geom(), false)
        assertEquals(2, shots.size)
        assertTrue(shots.none { it.isGroup })
    }

    @Test
    fun withoutAKnownScreenSizeTinyPanelsAreNotGrouped() {
        val panels = listOf(rect(0.10f, 0.10f, 0.20f, 0.15f), rect(0.22f, 0.10f, 0.32f, 0.15f))
        assertEquals(2, ComicCameraPlanner.plan(panels, geom(pxPerMm = 0f), false).size)
    }

    // ── Physical density ────────────────────────────────────────────────────────────────────────

    @Test
    fun implausibleXdpiFallsBackToTheDensityBucket() {
        val (x, y) = physicalPxPerMm(xdpi = 409.4f, ydpi = 411f, densityDpi = 420)
        assertEquals(409.4f / 25.4f, x, 1e-4f)
        assertEquals(411f / 25.4f, y, 1e-4f)
        // An emulator reporting 160 dpi on a 420 dpi bucket is not believed.
        val (bx, by) = physicalPxPerMm(xdpi = 160f, ydpi = 0f, densityDpi = 420)
        assertEquals(420f / 25.4f, bx, 1e-4f)
        assertEquals(420f / 25.4f, by, 1e-4f)
    }

    // ── ComicZoomState steps through shots ──────────────────────────────────────────────────────

    private fun zoomOnPhone(panels: List<NormalizedPanelRect>, enterFromEnd: Boolean = false): ComicZoomState {
        val zoom = ComicZoomState()
        zoom.updateViewport(1200f, 2000f)
        zoom.updateImageGeometry(600f, 1000f)
        zoom.updateDisplayDensity(20f, 20f)
        zoom.updateDetailWidth(1200f) // decoded 1200 px wide → detail cap 2 × 1200 / 1200 = 2.0
        zoom.configureGuidedMode(enabled = true, panels = panels, enterFromEnd = enterFromEnd)
        return zoom
    }

    private val tallThenSmall = listOf(
        NormalizedPanelRect(0.05f, 0.05f, 0.45f, 0.95f), // tall: 2 steps
        NormalizedPanelRect(0.55f, 0.05f, 0.95f, 0.40f), // fits: 1 shot
    )

    @Test
    fun zoomStateStepsThroughEverySubStepThenTheNextPanelThenLeavesThePage() {
        val zoom = zoomOnPhone(tallThenSmall)
        assertEquals(3, zoom.shots.size)
        assertEquals(0, zoom.activeShotIndex)
        assertEquals(1, zoom.currentGuidedPanelNumber)
        assertTrue(zoom.canStepWithinPage(1))
        assertFalse(zoom.canStepWithinPage(-1))

        assertTrue(zoom.stepPanel(1))
        assertEquals(1, zoom.activeShotIndex)
        assertEquals("still panel 1, second step", 1, zoom.currentGuidedPanelNumber)
        assertEquals(1, zoom.activeShot!!.subStep)

        assertTrue(zoom.stepPanel(1))
        assertEquals(2, zoom.currentGuidedPanelNumber)
        assertFalse(zoom.canStepWithinPage(1))
        assertFalse("past the last shot the page turns", zoom.stepPanel(1))

        assertTrue(zoom.stepPanel(-1))
        assertEquals(1, zoom.activeShotIndex)
    }

    @Test
    fun aBackStepOntoThePageOpensItsLastShot() {
        val zoom = zoomOnPhone(listOf(NormalizedPanelRect(0.55f, 0.05f, 0.95f, 0.40f), tallThenSmall[0]), enterFromEnd = true)
        assertEquals(zoom.shots.lastIndex, zoom.activeShotIndex)
        assertEquals("the last step of the tall last panel", 1, zoom.activeShot!!.subStep)
    }

    @Test
    fun rotatingReplansButKeepsThePanel() {
        val zoom = zoomOnPhone(tallThenSmall)
        zoom.stepPanel(1); zoom.stepPanel(1) // panel 2
        assertEquals(2, zoom.currentGuidedPanelNumber)
        // Landscape: 2000×1200 view, page drawn 720×1200, 60 mm tall → print ratio 0.231660,
        // readable 3.237500, caps: detail 2×1200/720 = 3.3333, comfort 10.79. Panel 2 is now
        // 288×420 px: fit min(6.667, 2.686) = 2.686 < readable, and it is taller than the view's
        // shape, so it steps top to bottom at min(6.667, 3.3333, 3.2375) = 3.2375 in
        // ceil((420 / (1128/3.2375) − 1) / 0.9) + 1 = 2 steps.
        zoom.updateViewport(2000f, 1200f)
        assertEquals("rotation keeps panel 2", 2, zoom.currentGuidedPanelNumber)
        val shot = zoom.activeShot!!
        assertEquals(1, shot.firstPanel)
        assertEquals(2, shot.subStepCount)
        assertEquals("restarts at the panel's first step", 0, shot.subStep)
        assertEquals(3.2375f, zoom.scale, 1e-3f)
        assertEquals(shot.offsetX, zoom.offsetX, 1e-5f)
    }

    @Test
    fun aPeekReturnsToTheActiveStepNotThePanelStart() {
        val zoom = zoomOnPhone(tallThenSmall)
        zoom.stepPanel(1) // second step of the tall panel
        val target = zoom.activeShot!!
        zoom.peekPan(0f, 300f)
        assertTrue(zoom.isPeekPanned)
        zoom.returnToPanel()
        assertEquals(target.offsetY, zoom.offsetY, 1e-4f)
        assertEquals(1, zoom.activeShot!!.subStep)
    }

    @Test
    fun pinchKeepsAtLeastTheOldRange() {
        val zoom = zoomOnPhone(tallThenSmall) // framing cap 2.0 here
        zoom.onPinchZoom(10f, 0f, 0f, 600f, 1000f)
        assertEquals(ComicZoomState.MAX_SCALE, zoom.scale, 1e-4f)
    }
}
