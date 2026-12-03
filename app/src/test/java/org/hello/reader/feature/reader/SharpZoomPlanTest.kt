package org.hello.reader.feature.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Sharp zoom tile planning (Step 6b). Reference: a 1000×2000 px view showing a 4000×8000 source
 * page drawn at exactly 1000×2000 (4 source px per page-layer px); the page bitmap on screen was
 * decoded 2000 px wide unless a test says otherwise.
 */
class SharpZoomPlanTest {

    private fun plan(
        scale: Float,
        ox: Float = 0f,
        oy: Float = 0f,
        decodedWidth: Float = 2000f,
        viewportWidth: Float = 1000f,
        resolution: Float = 1f,
    ) = SharpZoom.plan(
        viewportWidth = viewportWidth,
        viewportHeight = 2000f,
        drawnWidth = 1000f,
        drawnHeight = 2000f,
        alignBias = 0f,
        scale = scale,
        offsetX = ox,
        offsetY = oy,
        sourceWidth = 4000,
        sourceHeight = 8000,
        decodedWidth = decodedWidth,
        resolution = resolution,
    )

    private fun tile(p: SharpTilePlan?): SharpTilePlan {
        assertNotNull("expected a tile", p)
        return p!!
    }

    @Test
    fun aCentredZoomShowsTheVisibleRegionAtScreenResolution() {
        // At 3× the view covers page-layer x 333.33..666.67, y 666.67..1333.33. A 5% margin
        // (16.67 px, 33.33 px) gives x 316.67..683.33, y 633.33..1366.67 → source x 1266..2734,
        // y 2533..5467 (1468 × 2934 px). On screen the region is 1100 × 2200 px, so the tile is
        // 1100 × 2200 (one pixel per screen pixel). Decoding needs no subsample: 1468 / 2 < 1100.
        val p = tile(plan(scale = 3f))
        assertEquals(1266, p.srcLeft)
        assertEquals(2734, p.srcRight)
        assertEquals(2533, p.srcTop)
        assertEquals(5467, p.srcBottom)
        assertEquals(1, p.sampleSize)
        assertEquals(1100f, p.outWidth.toFloat(), 1f)
        assertEquals(2200f, p.outHeight.toFloat(), 1f)
        assertEquals(1266 / 4f, p.dstLeft, 1e-3f)
        assertEquals(2533 / 4f, p.dstTop, 1e-3f)
        assertEquals(1468 / 4f, p.dstWidth, 1e-3f)
        assertEquals(2934 / 4f, p.dstHeight, 1e-3f)
    }

    @Test
    fun theTileFollowsTheCamerasOffset() {
        // Offset +600 at 3×: the view's left edge is at layer 500 + (0 − 500 − 600) / 3 = 133.33;
        // minus the 16.67 margin = 116.67 → source x floor(466.67) = 466.
        assertEquals(466, tile(plan(scale = 3f, ox = 600f)).srcLeft)
    }

    @Test
    fun justPastTheThresholdTheRegionIsSubsampledToScreenResolution() {
        // At 1.3× the margin-padded view covers layer x 76.92..923.08 → source 307..3693
        // (3386 px) shown on 1100 screen px: subsample 2 still decodes ≥ 1100 px (1693), 4 doesn't.
        // A bitmap decoded only 1000 px wide shows 1000 / 1300 = 0.77 detail per screen pixel, so
        // the full-resolution tile is a gain.
        val p = tile(plan(scale = 1.3f, decodedWidth = 1000f))
        assertEquals(2, p.sampleSize)
        assertEquals(1100f, p.outWidth.toFloat(), 1f)
    }

    @Test
    fun noTileWhenThePageBitmapIsAlreadyDetailedEnough() {
        // A bitmap decoded at full size shows min(1, 4000 / 3000) = 1 detail per screen pixel.
        assertNull(plan(scale = 3f, decodedWidth = 4000f))
        // Same at 1.3× with the usual 2000 px bitmap: 2000 / 1300 > 1.
        assertNull(plan(scale = 1.3f))
        // And below the zoom threshold no tile is planned at all.
        assertNull(plan(scale = 1.2f, decodedWidth = 500f))
    }

    @Test
    fun constrainedDevicesGetAReducedResolutionTile() {
        // Resolution 0.7: the 1100 × 2200 px screen region gets a 770 × 1540 tile (detail 0.7 per
        // screen px), a gain over a 1600 px bitmap (1600 / 3000 = 0.53).
        val p = tile(plan(scale = 3f, decodedWidth = 1600f, resolution = SharpZoom.CONSTRAINED_RESOLUTION))
        assertEquals(770f, p.outWidth.toFloat(), 1f)
        assertEquals(1540f, p.outHeight.toFloat(), 1f)
        // Against a 2100 px bitmap (2100 / 3000 = 0.70) a 0.7 tile is no gain at all: no tile.
        assertNull(plan(scale = 3f, decodedWidth = 2100f, resolution = SharpZoom.CONSTRAINED_RESOLUTION))
    }

    @Test
    fun aDeepZoomNeverMakesATileBiggerThanTheSourceRegion() {
        // At 8× the view covers layer x 437.5..562.5; with the 6.25 px margin 431.25..568.75 →
        // source x 1725..2275: 550 source px on 1100 screen px. The tile holds the 550 source px.
        val p = tile(plan(scale = 8f))
        assertEquals(1725, p.srcLeft)
        assertEquals(2275, p.srcRight)
        assertEquals(1, p.sampleSize)
        assertEquals(550, p.outWidth)
    }

    @Test
    fun aLetterboxedPageIsMeasuredFromWhereItIsDrawn() {
        // A 1600 px wide view with the 1000 px wide page centred: the page starts at layer x 300.
        // At 3× centred, the view covers layer x 533.33..1066.67 (± 26.67 margin) → page x
        // 206.67..793.33 → source x floor(826.67) = 826 .. ceil(3173.33) = 3174.
        val p = tile(plan(scale = 3f, viewportWidth = 1600f))
        assertEquals(826, p.srcLeft)
        assertEquals(3174, p.srcRight)
        assertEquals(300f + 826 / 4f, p.dstLeft, 1e-3f)
    }
}
