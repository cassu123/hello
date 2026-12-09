package org.hello.reader.feature.reader

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import org.hello.reader.core.model.AnnotationType
import org.hello.reader.core.model.BookAnnotation
import org.hello.reader.core.model.EInkImageFilterMode
import org.hello.reader.core.model.HighlightColor
import org.hello.reader.core.model.ReaderSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class ReaderUiLogicTest {

    private val window = IntSize(1080, 2000)
    private val popup = IntSize(600, 120)

    @Test
    fun `jump to audio remains offered while a resolved narration target is off screen`() {
        assertTrue(shouldShowJumpToAudio(true, NarrationVisibility.OFF_SCREEN, false))
        assertTrue(shouldShowJumpToAudio(true, NarrationVisibility.OFF_SCREEN, true))
        assertFalse(shouldShowJumpToAudio(true, NarrationVisibility.VISIBLE, true))
        assertFalse(shouldShowJumpToAudio(false, NarrationVisibility.OFF_SCREEN, true))
    }

    @Test
    fun `jump to audio stays hidden before the narration target resolves`() {
        assertFalse(shouldShowJumpToAudio(true, NarrationVisibility.UNRESOLVED, false))
        assertFalse(shouldShowJumpToAudio(true, NarrationVisibility.UNRESOLVED, true))
    }

    @Test
    fun `only an active auto scroll temporarily hides jump to audio`() {
        assertFalse(shouldShowJumpToAudio(true, NarrationVisibility.AUTO_SCROLLING, false))
        assertTrue(shouldShowJumpToAudio(true, NarrationVisibility.AUTO_SCROLLING, true))
    }

    @Test
    fun `selection menu sits centered above the selection when there is room`() {
        val anchor = Rect(left = 400f, top = 1000f, right = 600f, bottom = 1040f)
        assertEquals(IntOffset(200, 1000 - 120 - 16), selectionMenuOffset(anchor, window, popup))
    }

    @Test
    fun `selection menu flips below near the top and clamps to the window edges`() {
        val nearTopLeft = Rect(left = 0f, top = 40f, right = 80f, bottom = 80f)
        assertEquals(IntOffset(0, 80 + 16), selectionMenuOffset(nearTopLeft, window, popup))
        val nearRight = Rect(left = 1000f, top = 1000f, right = 1080f, bottom = 1040f)
        assertEquals(1080 - 600, selectionMenuOffset(nearRight, window, popup).x)
    }

    @Test
    fun `selection menu stays on screen when neither above nor below fits`() {
        val tall = Rect(left = 400f, top = 50f, right = 600f, bottom = 1950f)
        assertEquals(2000 - 120, selectionMenuOffset(tall, window, popup).y)
    }

    @Test
    fun `page turn zones are the outer fifths`() {
        assertEquals(-1, pageTurnZone(100f, 1000f))
        assertEquals(0, pageTurnZone(500f, 1000f))
        assertEquals(1, pageTurnZone(900f, 1000f))
        assertEquals(0, pageTurnZone(10f, 0f))
    }

    private fun highlight(id: String, elementId: String?, start: Int, end: Int, created: Long = 0L) = BookAnnotation(
        id = id, bookId = "b", serverId = "s", userId = "u", type = AnnotationType.HIGHLIGHT, selectedText = "x",
        color = HighlightColor.BLUE, elementId = elementId, startOffset = start, endOffset = end, createdAt = created,
    )

    @Test
    fun `highlight marks skip bookmarks and empty or unanchored ranges, and dim on dark pages`() {
        val list = listOf(
            highlight("1", "p1", 0, 4),
            highlight("2", "p1", 3, 3),
            highlight("3", null, 0, 4),
            highlight("4", "p2", 1, 2).copy(type = AnnotationType.BOOKMARK),
        )
        val light = highlightMarks(list, darkPage = false)
        assertEquals(setOf("p1"), light.keys)
        assertEquals(listOf(CharSpan(0, 4)), light.getValue("p1").map { it.range })
        assertEquals(1f, light.getValue("p1").single().color.alpha, 0.001f)
        assertEquals(0.35f, highlightMarks(list, darkPage = true).getValue("p1").single().color.alpha, 0.01f)
    }

    @Test
    fun `notebook lists annotations in book order, not id order`() {
        val order = mapOf("s2" to 1, "s10" to 9)
        val sorted = annotationsInReadingOrder(
            listOf(
                highlight("late", "s10", 0, 1),
                highlight("orphan", "gone", 0, 1),
                highlight("early-second", "s2", 5, 6),
                highlight("early-first", "s2", 0, 1),
            ),
            order,
        )
        assertEquals(listOf("early-first", "early-second", "late", "orphan"), sorted.map { it.id })
    }

    @Test
    fun `boldness maps to font weights and clamps`() {
        fun weight(b: Int) = readerTextStyle(ReaderSettings(boldWeight = b), Color.Black, FontFamily.Serif).fontWeight
        assertEquals(FontWeight.Normal, weight(0))
        assertEquals(FontWeight.Medium, weight(1))
        assertEquals(FontWeight.SemiBold, weight(2))
        assertEquals(FontWeight.Bold, weight(3))
        assertEquals(FontWeight.Bold, weight(9))
    }

    @Test
    fun `speed labels drop trailing zeros`() {
        assertEquals("1×", formatSpeed(1.0f))
        assertEquals("1.25×", formatSpeed(1.25f))
        assertEquals("1.5×", formatSpeed(1.5f))
        assertEquals("0.8×", formatSpeed(0.8f))
    }

    @Test
    fun `reading status shows the page only when paginated`() {
        val book = org.hello.reader.core.model.Book(
            id = "b", serverId = "s", title = "T", authors = emptyList(),
            mediaType = org.hello.reader.core.model.BookMediaType.EBOOK_ONLY,
        )
        val mode = org.hello.reader.core.engine.reader.ReaderMode.ReadingOnly(
            book = book, chapterIndex = 2, chapterTitle = null, readingCfi = null,
            activeSentenceId = null, progressPercent = 42f,
        )
        fun status(layout: org.hello.reader.core.model.ReadingLayoutMode) = readerStatus(
            mode = mode,
            progress = readerProgress(
                mode, layout, page = 11, pageCount = 40,
                chapters = org.hello.reader.core.engine.smil.BookChapters.EMPTY,
                index = null, visibleElementId = null, isFollowingNarration = true, wordsPerMinute = 250f,
            ),
            choice = org.hello.reader.core.model.ReaderProgressDisplay.PAGE,
            labels = FakeProgressLabels,
        )
        val paged = status(org.hello.reader.core.model.ReadingLayoutMode.PAGED)
        assertEquals("Chapter 3", paged.chapter)
        assertEquals("Page 12 of 40", paged.label)
        assertEquals(0.42f, paged.progress, 0.001f)
        // Scrolling has no pages, so the next choice that applies is shown.
        val scroll = status(org.hello.reader.core.model.ReadingLayoutMode.CONTINUOUS_SCROLL)
        assertEquals("42% of book", scroll.label)
    }

    @Test
    fun `tabletop split subtracts layout window Y offset from fold bounds`() {
        val split = computeTabletopSplitHeightsPx(
            foldTopInWindow = 900,
            foldBottomInWindow = 930,
            layoutWindowY = 120,
            totalHeightPx = 1600,
        )
        org.junit.Assert.assertNotNull(split)
        assertEquals(780, split!!.topHeightPx)
        assertEquals(30, split.hingeHeightPx)

        // Fold above the layout's top returns null
        org.junit.Assert.assertNull(
            computeTabletopSplitHeightsPx(
                foldTopInWindow = 100,
                foldBottomInWindow = 120,
                layoutWindowY = 120,
                totalHeightPx = 1600,
            ),
        )
    }

    @Test
    fun `horizontal page-turn drag in NONE mode is disabled while text selection is active`() {
        org.junit.Assert.assertTrue(shouldAllowHorizontalPageTurnDrag(hasActiveSelection = false))
        org.junit.Assert.assertFalse(shouldAllowHorizontalPageTurnDrag(hasActiveSelection = true))
    }

    @Test
    fun `auto hide chrome allowed when controls visible, audio playing in synced mode, and no blockers`() {
        assertEquals(5_000L, AUTO_HIDE_CHROME_DELAY_MS)
        org.junit.Assert.assertTrue(
            shouldAutoHideChrome(
                chromeVisible = true,
                isAudioPlaying = true,
                isAudioOnly = false,
                isReadaloudSynced = true,
            ),
        )
    }

    @Test
    fun `auto hide chrome blocked when controls already hidden`() {
        org.junit.Assert.assertFalse(
            shouldAutoHideChrome(
                chromeVisible = false,
                isAudioPlaying = true,
                isAudioOnly = false,
                isReadaloudSynced = true,
            ),
        )
    }

    @Test
    fun `auto hide chrome blocked when audio is paused`() {
        org.junit.Assert.assertFalse(
            shouldAutoHideChrome(
                chromeVisible = true,
                isAudioPlaying = false,
                isAudioOnly = false,
                isReadaloudSynced = true,
            ),
        )
    }

    @Test
    fun `auto hide chrome blocked in audio only view`() {
        org.junit.Assert.assertFalse(
            shouldAutoHideChrome(
                chromeVisible = true,
                isAudioPlaying = true,
                isAudioOnly = true,
                isReadaloudSynced = true,
            ),
        )
    }

    @Test
    fun `auto hide chrome blocked when mode is not readaloud synced`() {
        org.junit.Assert.assertFalse(
            shouldAutoHideChrome(
                chromeVisible = true,
                isAudioPlaying = true,
                isAudioOnly = false,
                isReadaloudSynced = false,
            ),
        )
    }

    @Test
    fun `auto hide chrome blocked when sheets or dialogs are open`() {
        // Settings sheet
        org.junit.Assert.assertFalse(
            shouldAutoHideChrome(
                chromeVisible = true, isAudioPlaying = true, isAudioOnly = false, isReadaloudSynced = true,
                showSettingsSheet = true,
            ),
        )
        // Notebook / TOC sheet
        org.junit.Assert.assertFalse(
            shouldAutoHideChrome(
                chromeVisible = true, isAudioPlaying = true, isAudioOnly = false, isReadaloudSynced = true,
                showNotebook = true,
            ),
        )
        // Search sheet
        org.junit.Assert.assertFalse(
            shouldAutoHideChrome(
                chromeVisible = true, isAudioPlaying = true, isAudioOnly = false, isReadaloudSynced = true,
                showSearchSheet = true,
            ),
        )
        // Download format sheet
        org.junit.Assert.assertFalse(
            shouldAutoHideChrome(
                chromeVisible = true, isAudioPlaying = true, isAudioOnly = false, isReadaloudSynced = true,
                showDownloadFormatSheet = true,
            ),
        )
        // Sync conflict dialog
        org.junit.Assert.assertFalse(
            shouldAutoHideChrome(
                chromeVisible = true, isAudioPlaying = true, isAudioOnly = false, isReadaloudSynced = true,
                hasActiveConflict = true,
            ),
        )
        // Dictionary sheet
        org.junit.Assert.assertFalse(
            shouldAutoHideChrome(
                chromeVisible = true, isAudioPlaying = true, isAudioOnly = false, isReadaloudSynced = true,
                hasDictionary = true,
            ),
        )
    }

    @Test
    fun `auto hide chrome blocked when text selection is active`() {
        org.junit.Assert.assertFalse(
            shouldAutoHideChrome(
                chromeVisible = true, isAudioPlaying = true, isAudioOnly = false, isReadaloudSynced = true,
                hasTextSelection = true,
            ),
        )
    }

    @Test
    fun `auto hide chrome blocked when control menu is open or scrubber is dragging`() {
        org.junit.Assert.assertFalse(
            shouldAutoHideChrome(
                chromeVisible = true, isAudioPlaying = true, isAudioOnly = false, isReadaloudSynced = true,
                isMenuOrDragActive = true,
            ),
        )
    }

    @Test
    fun `auto hide chrome blocked when touch exploration accessibility is enabled`() {
        org.junit.Assert.assertFalse(
            shouldAutoHideChrome(
                chromeVisible = true, isAudioPlaying = true, isAudioOnly = false, isReadaloudSynced = true,
                isTouchExplorationEnabled = true,
            ),
        )
    }

    @Test
    fun `auto hide countdown hides chrome after 5 seconds`() = runTest {
        var hidden = false
        val interactions = MutableSharedFlow<Unit>(
            extraBufferCapacity = 1,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )
        val job = launch {
            autoHideChromeCountdown(
                shouldAutoHide = true,
                interactions = interactions,
                delayMs = AUTO_HIDE_CHROME_DELAY_MS,
                onHide = { hidden = true },
            )
        }
        advanceTimeBy(4_999L)
        assertFalse(hidden)
        advanceTimeBy(2L)
        assertTrue(hidden)
        job.cancel()
    }

    @Test
    fun `auto hide countdown resets when press or release interaction occurs`() = runTest {
        var hideCount = 0
        val interactions = MutableSharedFlow<Unit>(
            extraBufferCapacity = 1,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )
        val job = launch {
            autoHideChromeCountdown(
                shouldAutoHide = true,
                interactions = interactions,
                delayMs = AUTO_HIDE_CHROME_DELAY_MS,
                onHide = { hideCount++ },
            )
        }
        advanceTimeBy(4_000L)
        assertEquals(0, hideCount)
        interactions.tryEmit(Unit)
        advanceTimeBy(4_000L) // 8s total, but only 4s since interaction
        assertEquals(0, hideCount)
        advanceTimeBy(1_001L) // 5s since interaction
        assertEquals(1, hideCount)
        job.cancel()
    }

    @Test
    fun `auto hide countdown does nothing when shouldAutoHide is false`() = runTest {
        var hidden = false
        val interactions = MutableSharedFlow<Unit>(
            extraBufferCapacity = 1,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )
        val job = launch {
            autoHideChromeCountdown(
                shouldAutoHide = false,
                interactions = interactions,
                delayMs = AUTO_HIDE_CHROME_DELAY_MS,
                onHide = { hidden = true },
            )
        }
        advanceTimeBy(10_000L)
        assertFalse(hidden)
        job.cancel()
    }

    @Test
    fun `auto hide countdown cancels when coroutine scope is cancelled`() = runTest {
        var hidden = false
        val interactions = MutableSharedFlow<Unit>(
            extraBufferCapacity = 1,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )
        val job = launch {
            autoHideChromeCountdown(
                shouldAutoHide = true,
                interactions = interactions,
                delayMs = AUTO_HIDE_CHROME_DELAY_MS,
                onHide = { hidden = true },
            )
        }
        advanceTimeBy(3_000L)
        job.cancel()
        advanceTimeBy(5_000L)
        assertFalse(hidden)
    }

    @Test
    fun `ComicZoomState supports double-tap zoom, clamped pan, and LTR and RTL panel stepping`() {
        val zoom = ComicZoomState()
        zoom.updateViewport(1000f, 1500f)
        assertFalse(zoom.isZoomed)
        // Unzoomed step does not consume turn
        assertFalse(zoom.stepPanel(1, isRtl = false))

        // Double tap top-left quadrant zooms to 2.0x
        zoom.onDoubleTap(tapX = 200f, tapY = 300f, width = 1000f, height = 1500f)
        assertTrue(zoom.isZoomed)
        assertEquals(2.0f, zoom.scale, 0.001f)
        assertEquals(ComicQuadrant.TOP_LEFT, zoom.activeQuadrant)
        assertEquals(1, zoom.currentPanelNumber(isRtl = false))

        // LTR stepping moves TOP_LEFT -> TOP_RIGHT -> BOTTOM_LEFT -> BOTTOM_RIGHT -> reset(false)
        assertTrue(zoom.stepPanel(1, isRtl = false))
        assertEquals(ComicQuadrant.TOP_RIGHT, zoom.activeQuadrant)
        assertTrue(zoom.stepPanel(1, isRtl = false))
        assertEquals(ComicQuadrant.BOTTOM_LEFT, zoom.activeQuadrant)
        assertTrue(zoom.stepPanel(1, isRtl = false))
        assertEquals(ComicQuadrant.BOTTOM_RIGHT, zoom.activeQuadrant)
        assertFalse(zoom.stepPanel(1, isRtl = false))
        assertFalse(zoom.isZoomed)
        assertEquals(1.0f, zoom.scale, 0.001f)

        // RTL manga stepping starts TOP_RIGHT -> TOP_LEFT -> BOTTOM_RIGHT -> BOTTOM_LEFT -> reset(false)
        zoom.zoomToQuadrant(ComicQuadrant.TOP_RIGHT)
        assertEquals(1, zoom.currentPanelNumber(isRtl = true))
        assertTrue(zoom.stepPanel(1, isRtl = true))
        assertEquals(ComicQuadrant.TOP_LEFT, zoom.activeQuadrant)
        assertTrue(zoom.stepPanel(-1, isRtl = true))
        assertEquals(ComicQuadrant.TOP_RIGHT, zoom.activeQuadrant)
        assertFalse(zoom.stepPanel(-1, isRtl = true))
        assertFalse(zoom.isZoomed)

        // Double tap while zoomed resets to 1.0x
        zoom.onDoubleTap(tapX = 500f, tapY = 500f, width = 1000f, height = 1500f)
        assertTrue(zoom.isZoomed)
        zoom.onDoubleTap(tapX = 500f, tapY = 500f, width = 1000f, height = 1500f)
        assertFalse(zoom.isZoomed)
    }

    @Test
    fun `eInkComicColorMatrix tunes contrast and saturation for color E-Ink vs monochrome E-Ink vs LCD`() {
        org.junit.Assert.assertNull(eInkComicColorMatrix(isEInk = false, isColorEInk = false))
        org.junit.Assert.assertNull(eInkComicColorMatrix(isEInk = false, isColorEInk = true))

        val colorEInk = eInkComicColorMatrix(isEInk = true, isColorEInk = true)
        val monoEInk = eInkComicColorMatrix(isEInk = true, isColorEInk = false)
        org.junit.Assert.assertNotNull(colorEInk)
        org.junit.Assert.assertNotNull(monoEInk)
        org.junit.Assert.assertNotEquals(
            colorEInk!!.values.toList(),
            monoEInk!!.values.toList(),
        )
        // Color E-Ink matrix preserves pure white without muddying speech bubbles (R=G=B=255 stays >= 255)
        val m = colorEInk.values
        val whiteR = m[0] * 255f + m[1] * 255f + m[2] * 255f + m[4]
        assertTrue("Pure white must remain >= 255 on color E-Ink, got $whiteR", whiteR >= 254.9f)

        // Explicit ORIGINAL bypasses all image color filters
        org.junit.Assert.assertNull(
            eInkComicColorMatrix(isEInk = true, isColorEInk = true, filterMode = EInkImageFilterMode.ORIGINAL),
        )

        // VIVID_COLOR forces the Kaleido 3 color matrix even when isColorEInk is false
        val forcedVivid = eInkComicColorMatrix(
            isEInk = true,
            isColorEInk = false,
            filterMode = EInkImageFilterMode.VIVID_COLOR,
        )
        assertEquals(colorEInk.values.toList(), forcedVivid!!.values.toList())

        // CRISP_INK forces a high-contrast B&W matrix (distinct from both AUTO color and monochrome 1.15x)
        val forcedCrisp = eInkComicColorMatrix(
            isEInk = true,
            isColorEInk = true,
            filterMode = EInkImageFilterMode.CRISP_INK,
        )
        org.junit.Assert.assertNotNull(forcedCrisp)
        org.junit.Assert.assertNotEquals(colorEInk.values.toList(), forcedCrisp!!.values.toList())
        org.junit.Assert.assertNotEquals(monoEInk.values.toList(), forcedCrisp.values.toList())
    }

    @Test
    fun `H4 inlineImageHeightPx scales book pixels by screen density without upscaling beyond container`() {
        val ornament = ReaderSentenceItem("orn", "one", "", 0, 0, imagePath = "/tmp/orn.png", imageWidth = 40, imageHeight = 40)
        assertEquals(40f, inlineImageHeightPx(ornament, widthPx = 640f, maxPx = 400f, unknownSizePx = 260f, density = 1f), 0.01f)
        assertEquals(120f, inlineImageHeightPx(ornament, widthPx = 1080f, maxPx = 900f, unknownSizePx = 780f, density = 3f), 0.01f)

        val banner = ReaderSentenceItem("ban", "one", "", 0, 0, imagePath = "/tmp/ban.png", imageWidth = 80, imageHeight = 20)
        assertEquals(20f, inlineImageHeightPx(banner, widthPx = 640f, maxPx = 400f, unknownSizePx = 260f, density = 1f), 0.01f)
        assertEquals(60f, inlineImageHeightPx(banner, widthPx = 1080f, maxPx = 900f, unknownSizePx = 780f, density = 3f), 0.01f)

        val figure = ReaderSentenceItem("fig", "one", "", 0, 0, imagePath = "/tmp/fig.png", imageWidth = 300, imageHeight = 200)
        assertEquals(600f, inlineImageHeightPx(figure, widthPx = 1080f, maxPx = 900f, unknownSizePx = 780f, density = 3f), 0.01f)

        val large = ReaderSentenceItem("lg", "one", "", 0, 0, imagePath = "/tmp/lg.png", imageWidth = 1200, imageHeight = 600)
        assertEquals(300f, inlineImageHeightPx(large, widthPx = 600f, maxPx = 400f, unknownSizePx = 260f, density = 3f), 0.01f)

        val unknown = ReaderSentenceItem("unk", "one", "", 0, 0, imagePath = "/tmp/unk.png", imageWidth = null, imageHeight = null)
        assertEquals(260f, inlineImageHeightPx(unknown, widthPx = 600f, maxPx = 400f, unknownSizePx = 260f, density = 1f), 0.01f)
    }

    @Test
    fun `H4 SVG with percent or omitted width and viewBox fills column at aspect ratio while absolute stays dp`() {
        val percentSvg = org.hello.reader.core.engine.smil.EpubImageDimensionParser.parseSvgAttributes(
            """<svg xmlns="http://www.w3.org/2000/svg" width="100%" viewBox="0 0 100 50"><rect width="100" height="50"/></svg>""",
        )!!
        val percentItem = ReaderSentenceItem("svg1", "one", "", 0, 0, imagePath = "/a.svg", imageWidth = percentSvg.width, imageHeight = percentSvg.height)
        assertEquals(450f, inlineImageHeightPx(percentItem, widthPx = 900f, maxPx = null, unknownSizePx = 260f, density = 3f), 1f)

        val viewBoxOnlySvg = org.hello.reader.core.engine.smil.EpubImageDimensionParser.parseSvgAttributes(
            """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 100 50"><rect width="100" height="50"/></svg>""",
        )!!
        val viewBoxOnlyItem = ReaderSentenceItem("svg2", "one", "", 0, 0, imagePath = "/b.svg", imageWidth = viewBoxOnlySvg.width, imageHeight = viewBoxOnlySvg.height)
        assertEquals(450f, inlineImageHeightPx(viewBoxOnlyItem, widthPx = 900f, maxPx = null, unknownSizePx = 260f, density = 3f), 1f)

        val absoluteSvg = org.hello.reader.core.engine.smil.EpubImageDimensionParser.parseSvgAttributes(
            """<svg xmlns="http://www.w3.org/2000/svg" width="40" height="40" viewBox="0 0 100 100"><circle r="50"/></svg>""",
        )!!
        val absoluteItem = ReaderSentenceItem("svg3", "one", "", 0, 0, imagePath = "/c.svg", imageWidth = absoluteSvg.width, imageHeight = absoluteSvg.height)
        assertEquals(120f, inlineImageHeightPx(absoluteItem, widthPx = 900f, maxPx = null, unknownSizePx = 260f, density = 3f), 0.01f)
    }

    @Test
    fun `H1 resolvePageTurnDelta and dualSpreadPageIndices flip tap swipe and spread order for RTL manga`() {
        // LTR: left edge (-1) goes back (-1), right edge (+1) goes forward (+1)
        assertEquals(-1, resolvePageTurnDelta(-1, isRtl = false))
        assertEquals(1, resolvePageTurnDelta(1, isRtl = false))
        assertEquals(0, resolvePageTurnDelta(0, isRtl = false))
        assertEquals(0 to 1, dualSpreadPageIndices(0, isRtl = false))
        assertEquals(2 to 3, dualSpreadPageIndices(1, isRtl = false))

        // RTL manga: right edge (+1) goes back (-1), left edge (-1) goes forward (+1)
        assertEquals(1, resolvePageTurnDelta(-1, isRtl = true))
        assertEquals(-1, resolvePageTurnDelta(1, isRtl = true))
        assertEquals(0, resolvePageTurnDelta(0, isRtl = true))
        assertEquals(1 to 0, dualSpreadPageIndices(0, isRtl = true))
        assertEquals(3 to 2, dualSpreadPageIndices(1, isRtl = true))
    }
}
