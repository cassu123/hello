package org.hello.reader.feature.reader

import kotlinx.serialization.json.Json
import org.hello.reader.core.model.ComicReadingMode
import org.hello.reader.core.model.ReaderSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ComicPanelDetectorTest {

    private data class RectPx(val x0: Int, val y0: Int, val x1: Int, val y1: Int, val color: Int = 0xFF336699.toInt())

    private fun renderComicCanvas(
        width: Int,
        height: Int,
        gutterRgb: Int,
        panels: List<RectPx>,
        borderThickness: Int = 2,
        borderColor: Int = 0xFF101010.toInt(),
    ): (Int, Int) -> Int {
        val buf = IntArray(width * height) { gutterRgb }
        for (p in panels) {
            for (y in p.y0.coerceAtLeast(0) until p.y1.coerceAtMost(height)) {
                val off = y * width
                val onHorizEdge = y < p.y0 + borderThickness || y >= p.y1 - borderThickness
                for (x in p.x0.coerceAtLeast(0) until p.x1.coerceAtMost(width)) {
                    val onVertEdge = x < p.x0 + borderThickness || x >= p.x1 - borderThickness
                    buf[off + x] = if (onHorizEdge || onVertEdge) borderColor else p.color
                }
            }
        }
        return { x, y -> buf[y * width + x] }
    }

    private fun textSentence(id: String): ReaderSentenceItem = ReaderSentenceItem(
        elementId = id,
        textHref = "ch1.xhtml",
        text = "A paragraph of novel text.",
        clipBeginMs = 0L,
        clipEndMs = 0L,
    )

    private fun fullPageImageSentence(id: String): ReaderSentenceItem = ReaderSentenceItem(
        elementId = id,
        textHref = "$id.xhtml",
        text = "",
        clipBeginMs = 0L,
        clipEndMs = 0L,
        imagePath = "/tmp/$id.png",
        imageWidth = 1000,
        imageHeight = 1500,
        isFullPageImage = true,
    )

    private fun inlineImageSentence(id: String): ReaderSentenceItem = ReaderSentenceItem(
        elementId = id,
        textHref = "ch1.xhtml",
        text = "Caption under illustration.",
        clipBeginMs = 0L,
        clipEndMs = 0L,
        imagePath = "/tmp/$id.png",
        imageWidth = 600,
        imageHeight = 400,
        isFullPageImage = false,
    )

    @Test
    fun `isComicBookContent excludes novels with covers or illustrations and includes fixed-layout or image-majority comics`() {
        val novelWithCoverAndIllustrations = listOf(fullPageImageSentence("cover")) +
            (1..20).map { textSentence("p_$it") } +
            listOf(inlineImageSentence("fig_1"), inlineImageSentence("fig_2"))
        assertFalse(
            "A novel with a full-page cover and inline illustrations must NOT be treated as a comic",
            isComicBookContent(isFixedLayoutOrComic = false, sentences = novelWithCoverAndIllustrations),
        )

        val singleCoverBook = listOf(fullPageImageSentence("cover"))
        assertFalse(
            "A single image without fixed-layout metadata must not trigger comic mode",
            isComicBookContent(isFixedLayoutOrComic = false, sentences = singleCoverBook),
        )

        // CBZ / PDF / fixed-layout EPUB sets isFixedLayoutOrComic = true
        assertTrue(isComicBookContent(isFixedLayoutOrComic = true, sentences = singleCoverBook))

        // Reflowable image-only EPUB comic (majority of content items fill page, >= 2 full-page images)
        val reflowableComic = listOf(textSentence("credits")) +
            (1..6).map { fullPageImageSentence("page_$it") }
        assertTrue(isComicBookContent(isFixedLayoutOrComic = false, sentences = reflowableComic))
    }

    @Test
    fun `detectPanels segments 2x2 grid in Western LTR and Manga RTL reading orders`() {
        val w = 200
        val h = 300
        val rects = listOf(
            RectPx(10, 12, 95, 144),
            RectPx(105, 12, 190, 144),
            RectPx(10, 156, 95, 288),
            RectPx(105, 156, 190, 288),
        )
        val canvas = renderComicCanvas(w, h, gutterRgb = 0xFFFFFFFF.toInt(), panels = rects)

        val ltr = ComicPanelDetector.detectPanels(w, h, isRtl = false, pixelRgbAt = canvas)
        assertEquals(4, ltr.size)
        assertTrue(ltr[0].centerX < 0.5f && ltr[0].centerY < 0.5f)
        assertTrue(ltr[1].centerX > 0.5f && ltr[1].centerY < 0.5f)
        assertTrue(ltr[2].centerX < 0.5f && ltr[2].centerY > 0.5f)
        assertTrue(ltr[3].centerX > 0.5f && ltr[3].centerY > 0.5f)

        val rtl = ComicPanelDetector.detectPanels(w, h, isRtl = true, pixelRgbAt = canvas)
        assertEquals(4, rtl.size)
        assertTrue(rtl[0].centerX > 0.5f && rtl[0].centerY < 0.5f)
        assertTrue(rtl[1].centerX < 0.5f && rtl[1].centerY < 0.5f)
        assertTrue(rtl[2].centerX > 0.5f && rtl[2].centerY > 0.5f)
        assertTrue(rtl[3].centerX < 0.5f && rtl[3].centerY > 0.5f)
    }

    @Test
    fun `detectPanels handles asymmetric banner plus multi-column comic with light-gray gutters`() {
        val w = 240
        val h = 360
        val rects = listOf(
            RectPx(10, 10, 230, 110, color = 0xFFCC8844.toInt()),
            RectPx(10, 122, 76, 230, color = 0xFF5599AA.toInt()),
            RectPx(86, 122, 154, 230, color = 0xFF66AA55.toInt()),
            RectPx(164, 122, 230, 230, color = 0xFFAA5577.toInt()),
            RectPx(10, 242, 114, 350, color = 0xFF8877BB.toInt()),
            RectPx(126, 242, 230, 350, color = 0xFFBB8855.toInt()),
        )
        val canvas = renderComicCanvas(w, h, gutterRgb = 0xFFDCDCDC.toInt(), panels = rects)

        val panels = ComicPanelDetector.detectPanels(w, h, isRtl = false, pixelRgbAt = canvas)
        assertEquals(6, panels.size)
        assertTrue("Banner width should be > 0.80, got ${panels[0].width}", panels[0].width > 0.80f)
        assertTrue(panels[0].centerY < 0.35f)
        assertTrue(panels[1].centerX < panels[2].centerX && panels[2].centerX < panels[3].centerX)
        assertTrue(panels[4].centerY > 0.65f && panels[5].centerY > 0.65f)
        assertTrue(panels[4].centerX < panels[5].centerX)
    }

    @Test
    fun `detectPanels segments dark black-gutter comic pages`() {
        val w = 200
        val h = 300
        val rects = listOf(
            RectPx(12, 12, 188, 96, color = 0xFFDDAA44.toInt()),
            RectPx(12, 108, 188, 192, color = 0xFF44AADD.toInt()),
            RectPx(12, 204, 188, 288, color = 0xFFAA44DD.toInt()),
        )
        val canvas = renderComicCanvas(
            w,
            h,
            gutterRgb = 0xFF080808.toInt(),
            panels = rects,
            borderColor = 0xFFEEEEEE.toInt(),
        )

        val panels = ComicPanelDetector.detectPanels(w, h, isRtl = false, pixelRgbAt = canvas)
        assertEquals(3, panels.size)
        assertTrue(panels[0].centerY < panels[1].centerY)
        assertTrue(panels[1].centerY < panels[2].centerY)
    }

    @Test
    fun `detectPanels composites transparent PNG gutters over white instead of reading them as black`() {
        val w = 200
        val h = 300
        // Transparent gutter (0x00000000) with dark-ink panels (0xFF080808) would merge into black without compositing.
        val rects = listOf(
            RectPx(10, 12, 95, 144, color = 0xFF101010.toInt()),
            RectPx(105, 12, 190, 144, color = 0xFF101010.toInt()),
            RectPx(10, 156, 95, 288, color = 0xFF101010.toInt()),
            RectPx(105, 156, 190, 288, color = 0xFF101010.toInt()),
        )
        val canvas = renderComicCanvas(
            w,
            h,
            gutterRgb = 0x00000000,
            panels = rects,
            borderColor = 0xFF000000.toInt(),
        )

        val panels = ComicPanelDetector.detectPanels(w, h, isRtl = false, pixelRgbAt = canvas)
        assertEquals(4, panels.size)
        assertEquals(0xFFFFFFFF.toInt(), ComicPanelDetector.compositeOverWhite(0x00000000))
    }

    @Test
    fun `detectPanels handles L-shaped column-first layouts in LTR and RTL`() {
        val w = 200
        val h = 300
        val rects = listOf(
            RectPx(10, 12, 94, 288, color = 0xFF4466AA.toInt()),
            RectPx(106, 12, 190, 144, color = 0xFF66AA44.toInt()),
            RectPx(106, 156, 190, 288, color = 0xFFAA6644.toInt()),
        )
        val canvas = renderComicCanvas(w, h, gutterRgb = 0xFFFFFFFF.toInt(), panels = rects)

        val ltr = ComicPanelDetector.detectPanels(w, h, isRtl = false, pixelRgbAt = canvas)
        assertEquals(3, ltr.size)
        assertTrue("First LTR panel should be tall left panel", ltr[0].centerX < 0.5f && ltr[0].height > 0.8f)
        assertTrue("Second LTR panel should be top-right", ltr[1].centerX > 0.5f && ltr[1].centerY < 0.5f)
        assertTrue("Third LTR panel should be bottom-right", ltr[2].centerX > 0.5f && ltr[2].centerY > 0.5f)

        val rtl = ComicPanelDetector.detectPanels(w, h, isRtl = true, pixelRgbAt = canvas)
        assertEquals(3, rtl.size)
        assertTrue(rtl[0].centerX > 0.5f && rtl[0].centerY < 0.5f)
        assertTrue(rtl[1].centerX > 0.5f && rtl[1].centerY > 0.5f)
        assertTrue(rtl[2].centerX < 0.5f && rtl[2].height > 0.8f)
    }

    @Test
    fun `detectPanels wall guards prevent slicing framed panels with thin borders and large white interiors`() {
        // At 1600x2400 with 8px borders, each border downsamples to ~1px on the 240x360 grid
        // (~0.9% non-gutter across the row/column, well under the 3% gutter allowance). With
        // artwork on both sides of an interior white strip (e.g. a speech bubble above a character,
        // or two characters separated by white space), ONLY crossesVerticalWalls /
        // crossesHorizontalWalls prevent slicing the framed panel in two.
        val w = 1600
        val h = 2400
        val white = 0xFFFFFFFF.toInt()
        val black = 0xFF000000.toInt()
        val art = 0xFF557799.toInt()
        val border = 8

        // Case 1: Horizontal wall test (framed panel with speech-bubble artwork near top, wide pure-white
        // middle sky y in [360..700], and foreground artwork below, over a second panel at the bottom)
        val skyPanels = ComicPanelDetector.detectPanels(w, h, isRtl = false) { x, y ->
            when {
                x in 60 until 1540 && y in 60 until 1140 -> {
                    val onBorder = x < 60 + border || x >= 1540 - border || y < 60 + border || y >= 1140 - border
                    val inTopSpeechBubble = x in 200 until 1100 && y in 120 until 340
                    val inBottomArtwork = y >= 720
                    when {
                        onBorder -> black
                        inTopSpeechBubble || inBottomArtwork -> art
                        else -> white
                    }
                }
                x in 60 until 1540 && y in 1260 until 2340 -> {
                    val onBorder = x < 60 + border || x >= 1540 - border || y < 1260 + border || y >= 2340 - border
                    if (onBorder) black else art
                }
                else -> white
            }
        }
        assertEquals("crossesVerticalWalls must keep framed white sky intact as 2 panels", 2, skyPanels.size)
        assertTrue(skyPanels[0].height > 0.40f)
        assertTrue(skyPanels[1].height > 0.40f)

        // Case 2: Vertical wall test (framed left panel with artwork on left & right separated by a pure-white
        // vertical gap x in [290..480] inside continuous top/bottom borders, next to a second right panel)
        val sidePanels = ComicPanelDetector.detectPanels(w, h, isRtl = false) { x, y ->
            when {
                x in 60 until 740 && y in 60 until 2340 -> {
                    val onBorder = x < 60 + border || x >= 740 - border || y < 60 + border || y >= 2340 - border
                    val inLeftSubject = x in 100 until 280 && y in 300 until 2000
                    val inRightSubject = x in 500 until 700 && y in 300 until 2000
                    when {
                        onBorder -> black
                        inLeftSubject || inRightSubject -> art
                        else -> white
                    }
                }
                x in 860 until 1540 && y in 60 until 2340 -> {
                    val onBorder = x < 860 + border || x >= 1540 - border || y < 60 + border || y >= 2340 - border
                    if (onBorder) black else art
                }
                else -> white
            }
        }
        assertEquals("crossesHorizontalWalls must keep framed white vertical strip intact as 2 panels", 2, sidePanels.size)
        assertTrue(sidePanels[0].width > 0.35f)
        assertTrue(sidePanels[1].width > 0.35f)
    }

    @Test
    fun `detectPanels falls back to full page overview rather than slicing dense grids over 12 panels`() {
        val w = 1500
        val h = 2250
        val cols = 3
        val rows = 5
        val gutter = 36
        val panelW = (w - gutter * (cols + 1)) / cols
        val panelH = (h - gutter * (rows + 1)) / rows
        val rects = mutableListOf<RectPx>()
        for (r in 0 until rows) {
            for (c in 0 until cols) {
                val x0 = gutter + c * (panelW + gutter)
                val y0 = gutter + r * (panelH + gutter)
                rects += RectPx(x0, y0, x0 + panelW, y0 + panelH, color = 0xFF4477AA.toInt())
            }
        }
        val canvas = renderComicCanvas(
            w,
            h,
            gutterRgb = 0xFFFFFFFF.toInt(),
            panels = rects,
            borderThickness = 6,
        )

        val detected = ComicPanelDetector.detectPanels(w, h, isRtl = false, pixelRgbAt = canvas)
        assertEquals(
            "15-panel (3x5) grid must fall back to full page overview instead of slicing middle column",
            listOf(ComicPanelDetector.FULL_PAGE_OVERVIEW),
            detected,
        )
    }

    @Test
    fun `detectPanels falls back to full page for splash covers and two halves for double-page spreads`() {
        val splash = ComicPanelDetector.detectPanels(200, 300, isRtl = false) { x, y ->
            val r = (x * 3) and 0xFF
            val g = (y * 2) and 0xFF
            (0xFF shl 24) or (r shl 16) or (g shl 8) or 0x80
        }
        assertEquals(1, splash.size)
        assertTrue(splash[0].isOverview)

        val spreadLtr = ComicPanelDetector.detectPanels(360, 240, isRtl = false) { x, y ->
            val r = (x * 2) and 0xFF
            val g = (y * 3) and 0xFF
            (0xFF shl 24) or (r shl 16) or (g shl 8) or 0x60
        }
        assertEquals(2, spreadLtr.size)
        assertTrue(spreadLtr[0].centerX < 0.5f)
        assertTrue(spreadLtr[1].centerX > 0.5f)

        val spreadRtl = ComicPanelDetector.detectPanels(360, 240, isRtl = true) { x, y ->
            val r = (x * 2) and 0xFF
            val g = (y * 3) and 0xFF
            (0xFF shl 24) or (r shl 16) or (g shl 8) or 0x60
        }
        assertEquals(2, spreadRtl.size)
        assertTrue(spreadRtl[0].centerX > 0.5f)
        assertTrue(spreadRtl[1].centerX < 0.5f)
    }

    @Test
    fun `ComicZoomState keeps every guided panel fully inside phone, fold, and tablet viewports without cropping`() {
        val pageW = 1000f
        val pageH = 1500f
        val panels = listOf(
            NormalizedPanelRect(0.0f, 0.0f, 1.0f, 0.28f),       // full-bleed 0..1 strip
            NormalizedPanelRect(0.015f, 0.30f, 0.985f, 0.52f),  // wide banner with thin margins
            NormalizedPanelRect(0.015f, 0.54f, 0.485f, 0.78f),  // middle-left
            NormalizedPanelRect(0.515f, 0.54f, 0.985f, 0.78f),  // middle-right
            NormalizedPanelRect(0.0f, 0.80f, 1.0f, 1.0f),       // full-bleed bottom strip
        )
        val viewports = listOf(
            Triple("phone_1080x2280", 1080f, 2280f),
            Triple("fold_2076x2152", 2076f, 2152f),
            Triple("tablet_landscape_2560x1520", 2560f, 1520f),
        )

        for ((label, vw, vh) in viewports) {
            val zoom = ComicZoomState()
            zoom.updateViewport(vw, vh)
            zoom.updateImageGeometry(pageW, pageH)
            zoom.configureGuidedMode(enabled = true, panels = panels, enterFromEnd = false)

            // Independent ContentScale.Fit geometry
            val fit = minOf(vw / pageW, vh / pageH)
            val drawnW = pageW * fit
            val drawnH = pageH * fit
            val imgLeft = (vw - drawnW) * 0.5f
            val imgTop = (vh - drawnH) * 0.5f
            val centerX = vw * 0.5f
            val centerY = vh * 0.5f

            for (idx in panels.indices) {
                zoom.focusPanel(idx)
                assertTrue("$label panel $idx must keep panel stepping active even at 1.0x", zoom.isPanelStepActive)

                val p = panels[idx]
                // Independently transform the unscaled panel corners with TransformOrigin.Center graphicsLayer math
                val unscaledLeft = imgLeft + p.left * drawnW
                val unscaledRight = imgLeft + p.right * drawnW
                val unscaledTop = imgTop + p.top * drawnH
                val unscaledBottom = imgTop + p.bottom * drawnH

                val screenLeft = centerX + (unscaledLeft - centerX) * zoom.scale + zoom.offsetX
                val screenRight = centerX + (unscaledRight - centerX) * zoom.scale + zoom.offsetX
                val screenTop = centerY + (unscaledTop - centerY) * zoom.scale + zoom.offsetY
                val screenBottom = centerY + (unscaledBottom - centerY) * zoom.scale + zoom.offsetY

                assertTrue("$label panel $idx left=$screenLeft cropped (< -1)", screenLeft >= -1f)
                assertTrue("$label panel $idx top=$screenTop cropped (< -1)", screenTop >= -1f)
                assertTrue("$label panel $idx right=$screenRight cropped (> ${vw + 1f})", screenRight <= vw + 1f)
                assertTrue("$label panel $idx bottom=$screenBottom cropped (> ${vh + 1f})", screenBottom <= vh + 1f)
            }

            // Full-page peek disengages isPanelStepActive while remembering activePanelIndex, then resumes
            zoom.focusPanel(2)
            zoom.toggleFullPagePeek()
            assertTrue(zoom.isPeekingFullPage)
            assertFalse(zoom.isPanelStepActive)
            assertEquals(1.0f, zoom.scale, 0.001f)
            assertNull(zoom.currentGuidedPanelNumber)
            zoom.toggleFullPagePeek()
            assertFalse(zoom.isPeekingFullPage)
            assertTrue(zoom.isPanelStepActive)
            assertEquals(2, zoom.activePanelIndex)
        }
    }

    @Test
    fun `ComicZoomState steps forward and backward cleanly and resets when switching back to Full Page`() {
        val panels = listOf(
            NormalizedPanelRect(0.0f, 0.0f, 1.0f, 0.32f),
            NormalizedPanelRect(0.02f, 0.35f, 0.48f, 0.66f),
            NormalizedPanelRect(0.52f, 0.35f, 0.98f, 0.66f),
            NormalizedPanelRect(0.02f, 0.69f, 0.98f, 0.98f),
        )
        val zoom = ComicZoomState()
        zoom.updateViewport(1080f, 2280f)
        zoom.updateImageGeometry(1000f, 1500f)
        zoom.configureGuidedMode(enabled = true, panels = panels, enterFromEnd = false)

        // Panel 0 fits at 1.0x on 1080x2280 phone, yet stepPanel(+1) still advances to panel 1
        assertEquals(0, zoom.activePanelIndex)
        assertEquals(1.0f, zoom.scale, 0.001f)
        assertTrue(zoom.isPanelStepActive)
        assertTrue(zoom.stepPanel(1, isRtl = false))
        assertEquals(1, zoom.activePanelIndex)
        assertTrue(zoom.stepPanel(1, isRtl = false))
        assertEquals(2, zoom.activePanelIndex)
        assertTrue(zoom.stepPanel(1, isRtl = false))
        assertEquals(3, zoom.activePanelIndex)
        // Past last panel returns false so caller advances page
        assertFalse(zoom.stepPanel(1, isRtl = false))

        // Enter from end lands on last panel and steps backward
        val prevZoom = ComicZoomState()
        prevZoom.updateViewport(1080f, 2280f)
        prevZoom.updateImageGeometry(1000f, 1500f)
        prevZoom.configureGuidedMode(enabled = true, panels = panels, enterFromEnd = true)
        assertEquals(3, prevZoom.activePanelIndex)
        assertTrue(prevZoom.stepPanel(-1, isRtl = false))
        assertEquals(2, prevZoom.activePanelIndex)

        // Switching back to Full Page resets cleanly
        zoom.configureGuidedMode(enabled = false, panels = emptyList())
        assertFalse(zoom.isGuidedMode)
        assertFalse(zoom.isPanelStepActive)
        assertFalse(zoom.isZoomed)
        assertEquals(1.0f, zoom.scale, 0.001f)
        assertEquals(-1, zoom.activePanelIndex)
    }

    @Test
    fun `GuidedEntryEdgeTracker only enters from end on explicit backward step and clears on jump or mode switch`() {
        val tracker = GuidedEntryEdgeTracker()

        // Default navigation starts at panel 1 (fromEnd = false)
        assertFalse(tracker.shouldEnterFromEnd(4))
        assertFalse(tracker.consume(4))

        // Explicit backward step marks ONLY that target spread, and is one-shot when consumed
        tracker.recordExplicitStep(targetSpread = 4, isBackward = true)
        assertTrue(tracker.shouldEnterFromEnd(4))
        assertFalse(tracker.shouldEnterFromEnd(5))
        assertTrue(tracker.consume(4))
        assertFalse("One-shot entry edge must clear after consume", tracker.consume(4))

        // Explicit forward step clears any pending backward mark for that spread
        tracker.recordExplicitStep(targetSpread = 3, isBackward = true)
        tracker.recordExplicitStep(targetSpread = 3, isBackward = false)
        assertFalse(tracker.consume(3))

        // TOC / bookmark / search jump or Full Page -> Guided toggle clears all pending edges
        tracker.recordExplicitStep(targetSpread = 2, isBackward = true)
        tracker.clearAll()
        assertFalse(tracker.consume(2))

        // retainOnly drops stale pending marks on other spreads when currentSpread changes
        tracker.recordExplicitStep(targetSpread = 4, isBackward = true)
        tracker.recordExplicitStep(targetSpread = 7, isBackward = true)
        tracker.retainOnly(spreadIndex = 7)
        assertFalse("Stale mark on previous spread 4 must be dropped", tracker.shouldEnterFromEnd(4))
        assertFalse("Stale mark on spread 4 must not survive consume", tracker.consume(4))
        assertTrue("Active spread 7 mark must stay available until consumed", tracker.consume(7))

        // A fresh ComicZoomState configured after stale mark is dropped lands on panel 0
        val freshZoom = ComicZoomState()
        freshZoom.updateViewport(1080f, 2280f)
        freshZoom.updateImageGeometry(1000f, 1500f)
        val panels = listOf(
            NormalizedPanelRect(0.02f, 0.02f, 0.98f, 0.45f),
            NormalizedPanelRect(0.02f, 0.55f, 0.98f, 0.98f),
        )
        freshZoom.configureGuidedMode(enabled = true, panels = panels, enterFromEnd = tracker.consume(4))
        assertEquals(0, freshZoom.activePanelIndex)
    }

    @Test
    fun `canStepGuidedComic hides dead edge chevrons while peeking on first or last page`() {
        val panels = listOf(
            NormalizedPanelRect(0.02f, 0.02f, 0.48f, 0.48f),
            NormalizedPanelRect(0.52f, 0.02f, 0.98f, 0.48f),
            NormalizedPanelRect(0.02f, 0.52f, 0.98f, 0.98f),
        )
        val zoom = ComicZoomState()
        zoom.updateViewport(1080f, 2280f)
        zoom.updateImageGeometry(1000f, 1500f)
        zoom.configureGuidedMode(enabled = true, panels = panels, enterFromEnd = false)
        zoom.focusPanel(1) // middle panel: activePanelIndex > 0 and < lastIndex

        // While actively focused on middle panel: both directions can step on page 0 and on last page
        assertTrue(canStepGuidedComic(logicalDelta = -1, currentSpread = 0, spreadCount = 5, zoom = zoom))
        assertTrue(canStepGuidedComic(logicalDelta = 1, currentSpread = 4, spreadCount = 5, zoom = zoom))

        // While peeking at full page: in-page panel stepping is disabled, so dead edge chevrons hide
        zoom.toggleFullPagePeek()
        assertFalse(zoom.isPanelStepActive)
        assertFalse(
            "On first page while peeking, backward chevron must hide instead of doing nothing",
            canStepGuidedComic(logicalDelta = -1, currentSpread = 0, spreadCount = 5, zoom = zoom),
        )
        assertTrue(
            "On first page while peeking, forward chevron can still turn to page 2",
            canStepGuidedComic(logicalDelta = 1, currentSpread = 0, spreadCount = 5, zoom = zoom),
        )
        assertFalse(
            "On last page while peeking, forward chevron must hide instead of doing nothing",
            canStepGuidedComic(logicalDelta = 1, currentSpread = 4, spreadCount = 5, zoom = zoom),
        )
        assertTrue(
            "On last page while peeking, backward chevron can still turn to previous page",
            canStepGuidedComic(logicalDelta = -1, currentSpread = 4, spreadCount = 5, zoom = zoom),
        )
    }

    @Test
    fun `ReaderSettings comicReadingMode defaults to PAGE, toggles cleanly, and decodes legacy JSON`() {
        val defaultSettings = ReaderSettings()
        assertEquals(ComicReadingMode.PAGE, defaultSettings.comicReadingMode)

        val guided = defaultSettings.toggleComicReadingMode()
        assertEquals(ComicReadingMode.GUIDED_PANELS, guided.comicReadingMode)
        assertEquals(ComicReadingMode.PAGE, guided.toggleComicReadingMode().comicReadingMode)
        assertEquals(ComicReadingMode.GUIDED_PANELS, defaultSettings.withComicReadingMode(ComicReadingMode.GUIDED_PANELS).comicReadingMode)

        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val encoded = json.encodeToString(ReaderSettings.serializer(), guided)
        val decoded = json.decodeFromString(ReaderSettings.serializer(), encoded)
        assertEquals(ComicReadingMode.GUIDED_PANELS, decoded.comicReadingMode)

        val legacy = json.decodeFromString(ReaderSettings.serializer(), """{"fontScalePercent":110}""")
        assertEquals(ComicReadingMode.PAGE, legacy.comicReadingMode)
    }

    @Test
    fun `detectPanels segments Cyberpunk-style dark-gutter page with top banner, 3-column row, and bottom banner`() {
        val w = 240
        val h = 360
        val rects = listOf(
            RectPx(0, 14, 240, 198, color = 0xFF3A4E7A.toInt()),
            RectPx(0, 204, 80, 270, color = 0xFF8A7A3A.toInt()),
            RectPx(86, 204, 144, 270, color = 0xFF7A4A8A.toInt()),
            RectPx(150, 204, 240, 270, color = 0xFFAA3A2A.toInt()),
            RectPx(0, 276, 240, 358, color = 0xFF5A5238.toInt()),
        )
        val canvas = renderComicCanvas(
            w,
            h,
            gutterRgb = 0xFF060606.toInt(),
            panels = rects,
            borderThickness = 0,
        )

        val ltr = ComicPanelDetector.detectPanels(w, h, isRtl = false, pixelRgbAt = canvas)
        assertEquals(5, ltr.size)
        assertTrue("Top panel should span full width", ltr[0].width > 0.90f && ltr[0].centerY < 0.45f)
        assertTrue("Middle row should read left-to-right", ltr[1].centerX < ltr[2].centerX && ltr[2].centerX < ltr[3].centerX)
        assertTrue("Bottom panel should span full width", ltr[4].width > 0.90f && ltr[4].centerY > 0.75f)

        val rtl = ComicPanelDetector.detectPanels(w, h, isRtl = true, pixelRgbAt = canvas)
        assertEquals(5, rtl.size)
        assertTrue("Middle row in RTL should read right-to-left", rtl[1].centerX > rtl[2].centerX && rtl[2].centerX > rtl[3].centerX)
    }

    // Panels the detector finds on page 10 of the owner's Cyberpunk 2077: Kickdown (3975x6113).
    private val kickdownPage10 = listOf(
        NormalizedPanelRect(0.000f, 0.027f, 1.000f, 0.568f),
        NormalizedPanelRect(0.000f, 0.543f, 1.000f, 0.768f),
        NormalizedPanelRect(0.036f, 0.782f, 0.327f, 1.000f),
        NormalizedPanelRect(0.301f, 0.788f, 0.468f, 1.000f),
        NormalizedPanelRect(0.502f, 0.749f, 1.000f, 1.000f),
    )

    private fun screenRect(zoom: ComicZoomState, p: NormalizedPanelRect, vw: Float, vh: Float, pageW: Float, pageH: Float): FloatArray {
        val fit = minOf(vw / pageW, vh / pageH)
        val dw = pageW * fit
        val dh = pageH * fit
        val imgLeft = (vw - dw) / 2f
        val imgTop = (vh - dh) / 2f
        fun sx(x: Float) = vw / 2f + (imgLeft + x * dw - vw / 2f) * zoom.scale + zoom.offsetX
        fun sy(y: Float) = vh / 2f + (imgTop + y * dh - vh / 2f) * zoom.scale + zoom.offsetY
        return floatArrayOf(sx(p.left), sy(p.top), sx(p.right), sy(p.bottom))
    }

    @Test
    fun `panels configured before the page is measured are framed once the size arrives, never a centred 2x guess`() {
        // Regression: on device every page zoomed 2x into its centre because the state never got the
        // viewport (the curl flipper reuses one image block for each page) and fell back to a 2x guess.
        val vw = 1080f
        val vh = 1880f
        val zoom = ComicZoomState()
        zoom.configureGuidedMode(enabled = true, panels = kickdownPage10)
        assertEquals("Unmeasured page must show the whole page", 1f, zoom.scale, 0.001f)
        assertEquals(0f, zoom.offsetX, 0.001f)
        assertEquals(0f, zoom.offsetY, 0.001f)

        zoom.updateViewport(vw, vh)
        zoom.updateImageGeometry(3975f, 6113f)
        for (idx in kickdownPage10.indices) {
            zoom.focusPanel(idx)
            val r = screenRect(zoom, kickdownPage10[idx], vw, vh, 3975f, 6113f)
            assertTrue("panel $idx left ${r[0]}", r[0] >= -1f)
            assertTrue("panel $idx top ${r[1]}", r[1] >= -1f)
            assertTrue("panel $idx right ${r[2]}", r[2] <= vw + 1f)
            assertTrue("panel $idx bottom ${r[3]}", r[3] <= vh + 1f)
            // The panel fills the screen in at least one direction, or is at the zoom cap (it is framed).
            val fillsWidth = (r[2] - r[0]) >= vw * 0.9f
            val fillsHeight = (r[3] - r[1]) >= vh * 0.85f
            val atZoomCap = zoom.scale >= ComicZoomState.MAX_SCALE - 0.001f
            assertTrue("panel $idx is framed, not left small", fillsWidth || fillsHeight || atZoomCap)
        }
        // Panel 3 (the small middle one at the bottom) needs real zoom and must not sit at the centre.
        zoom.focusPanel(3)
        assertTrue(zoom.scale > 2.5f)
        assertTrue("camera must move to the bottom row", zoom.offsetY < -vh * 0.5f)
    }

    @Test
    fun `peek drag shows past the panel edge inside the page and returnToPanel restores the framing`() {
        val vw = 1080f
        val vh = 1880f
        val zoom = ComicZoomState()
        zoom.updateViewport(vw, vh)
        zoom.updateImageGeometry(3975f, 6113f)
        zoom.configureGuidedMode(enabled = true, panels = kickdownPage10)
        zoom.focusPanel(3)
        val framedX = zoom.offsetX
        val framedY = zoom.offsetY
        val framedScale = zoom.scale

        zoom.peekPan(150f, -40f)
        assertTrue(zoom.isPeekPanned)
        assertEquals(framedX + 150f, zoom.offsetX, 0.5f)
        assertEquals(framedScale, zoom.scale, 0.001f)

        // A huge drag stops at the page edge: the image never leaves the screen.
        zoom.peekPan(1_000_000f, 1_000_000f)
        val page = screenRect(zoom, NormalizedPanelRect(0f, 0f, 1f, 1f), vw, vh, 3975f, 6113f)
        assertEquals("page left edge pinned to the screen edge", 0f, page[0], 1f)
        assertEquals("page top edge pinned to the screen edge", 0f, page[1], 1f)

        zoom.returnToPanel()
        assertFalse(zoom.isPeekPanned)
        assertEquals(framedX, zoom.offsetX, 0.001f)
        assertEquals(framedY, zoom.offsetY, 0.001f)
        assertEquals(framedScale, zoom.scale, 0.001f)

        // Stepping to another panel also ends the peek.
        zoom.peekPan(-80f, 0f)
        zoom.focusPanel(4)
        assertFalse(zoom.isPeekPanned)
        // Peeking at the full page is not a panel, so dragging there does not peek-pan.
        zoom.toggleFullPagePeek()
        zoom.peekPan(50f, 50f)
        assertFalse(zoom.isPeekPanned)
    }
}
