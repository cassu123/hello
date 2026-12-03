package org.hello.reader.feature.reader

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AColor
import android.graphics.Paint
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import kotlin.math.abs
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import org.hello.reader.core.model.ComicReadingMode
import org.hello.reader.core.model.PageTurnAnimation
import org.hello.reader.core.model.ReadingLayoutMode
import org.hello.reader.core.model.TwoPageViewMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Guided Panels on the real reader canvas (steps 2 and 6 of the Guided Panels engine plan).
 *
 * Black box: every panel on the generated pages has its own solid colour, so a screenshot tells
 * which panel the camera shows and whether any of it is cut off; the HUD pill tells which panel and
 * step the reader is on. Covers page turns in curl and slide modes, rotation/fold reframing,
 * drag-to-peek snap-back, RTL, stepping through tall panels, grouping tiny panels, and a walk over
 * every panel at phone, Fold and tablet sizes.
 */
@RunWith(AndroidJUnit4::class)
class GuidedPanelsDeviceTest {

    @OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>(StandardTestDispatcher())

    private data class Panel(
        val color: Int,
        val l: Float,
        val t: Float,
        val r: Float,
        val b: Float,
        /** Fill with fine random black-and-white grain (1-px noise) instead of [color]. */
        val grain: Boolean = false,
    )
    private data class Page(val name: String, val w: Int, val h: Int, val panels: List<Panel>)

    // Colours are unique across all pages (and none matches the HUD's grey surfaces).
    private val blue = AColor.rgb(60, 110, 200)
    private val orange = AColor.rgb(200, 150, 60)
    private val green = AColor.rgb(90, 180, 90)
    private val red = AColor.rgb(210, 50, 50)
    private val purple = AColor.rgb(140, 70, 190)
    private val yellow = AColor.rgb(230, 210, 40)
    private val cyan = AColor.rgb(40, 200, 210)
    private val magenta = AColor.rgb(220, 60, 170)
    private val teal = AColor.rgb(0, 140, 140)
    private val lime = AColor.rgb(170, 240, 70)
    private val pink = AColor.rgb(250, 170, 200)
    private val brown = AColor.rgb(150, 95, 40)
    private val navy = AColor.rgb(30, 40, 120)
    private val olive = AColor.rgb(120, 130, 30)
    private val allColors get() = listOf(blue, orange, green, red, purple, yellow, cyan, magenta, teal, lime, pink, brown, navy, olive)

    /** Top banner, then two panels below it. 1200×1800 so the detail cap never binds. */
    private val pageA = Page(
        "a", 1200, 1800,
        listOf(
            Panel(blue, 40f, 40f, 1160f, 860f),
            Panel(orange, 40f, 920f, 580f, 1760f),
            Panel(green, 620f, 920f, 1160f, 1760f),
        ),
    )

    /** A tall left panel (stepped on a phone), then two stacked on the right. */
    private val pageB = Page(
        "b", 1200, 1800,
        listOf(
            Panel(red, 40f, 40f, 580f, 1760f),
            Panel(purple, 620f, 40f, 1160f, 880f),
            Panel(yellow, 620f, 940f, 1160f, 1760f),
        ),
    )

    /** Three stacked rows. */
    private val pageC = Page(
        "c", 1200, 1800,
        listOf(
            Panel(cyan, 40f, 40f, 1160f, 580f),
            Panel(magenta, 40f, 640f, 1160f, 1180f),
            Panel(teal, 40f, 1240f, 1160f, 1760f),
        ),
    )

    /**
     * A low-detail page (600×900) with a row of four small panels over a big one. The detail cap
     * (two screen pixels per page pixel) keeps the small panels from filling the view one by one,
     * so neighbours are shown in pairs.
     */
    private val pageD = Page(
        "d", 600, 900,
        listOf(
            Panel(lime, 20f, 20f, 140f, 200f),
            Panel(pink, 160f, 20f, 280f, 200f),
            Panel(navy, 320f, 20f, 440f, 200f),
            Panel(olive, 460f, 20f, 580f, 200f),
            Panel(brown, 20f, 240f, 580f, 880f),
        ),
    )

    /**
     * A big page (4200×6300): the reader's page bitmap is decoded at about half size (2048 wide), so
     * zoomed in it is enlarged and fine detail goes soft. Panel 2 is 1-px random grain; sharp zoom's
     * full-detail tile must show clearly more of it (at least 20%) than the enlarged bitmap does.
     */
    private val pageE = Page(
        "e", 4200, 6300,
        listOf(
            Panel(blue, 100f, 100f, 4100f, 3000f),
            Panel(AColor.WHITE, 100f, 3200f, 856f, 4334f, grain = true),
            Panel(green, 1000f, 3200f, 4100f, 6200f),
        ),
    )

    @Before
    fun clearDetectorCache() {
        ComicPanelDetector.clearCache()
    }

    private fun pageFile(page: Page): File {
        val file = File(rule.activity.cacheDir, "guided_${page.name}.png")
        val bmp = Bitmap.createBitmap(page.w, page.h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(AColor.BLACK)
        val paint = Paint()
        for (p in page.panels) {
            if (p.grain) {
                val rnd = java.util.Random(42)
                val w = (p.r - p.l).toInt()
                val row = IntArray(w)
                for (y in p.t.toInt() until p.b.toInt()) {
                    for (i in 0 until w) row[i] = if (rnd.nextBoolean()) AColor.rgb(250, 250, 250) else AColor.rgb(30, 30, 30)
                    bmp.setPixels(row, 0, w, p.l.toInt(), y, w, 1)
                }
            } else {
                paint.color = p.color
                c.drawRect(p.l, p.t, p.r, p.b, paint)
            }
        }
        file.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return file
    }

    private fun pageItem(page: Page) = ReaderSentenceItem(
        elementId = page.name,
        textHref = "${page.name}.xhtml",
        text = "",
        clipBeginMs = 0,
        clipEndMs = 0,
        imagePath = pageFile(page).absolutePath,
        imageWidth = page.w,
        imageHeight = page.h,
        isFullPageImage = true,
    )

    private var size by mutableStateOf(DpSize(360.dp, 600.dp))
    private var sharpZoom by mutableStateOf(true)
    private lateinit var pages: List<Page>

    /** Panel colours in reading order per page (1-based), when it isn't the pages' LTR order. */
    private var readingOrder: Map<Int, List<Int>> = emptyMap()

    private fun colorOf(page: Int, panel: Int): Int =
        readingOrder[page]?.get(panel - 1) ?: pages[page - 1].panels[panel - 1].color

    private fun render(
        animation: PageTurnAnimation,
        dir: String = "ltr",
        book: List<Page> = listOf(pageA, pageB, pageC),
        onPage: (Int) -> Unit = {},
    ) {
        pages = book
        val items = book.map(::pageItem)
        rule.setContent {
            Box(Modifier.size(size).testTag("root")) {
                CompositionLocalProvider(LocalSharpZoomEnabled provides sharpZoom) {
                ReaderCanvas(
                    sentences = items,
                    layoutMode = ReadingLayoutMode.PAGED,
                    style = TextStyle(fontSize = 18.sp, lineHeight = 27.sp, color = Color.Black),
                    paragraphSpacingPx = 24f,
                    horizontalMarginPx = 60f,
                    activeElementId = null,
                    activeColor = Color.Yellow,
                    decorations = ParagraphDecorations(emptyMap(), emptySet(), null, Color.Blue),
                    gestures = object : ReaderTextGestures {
                        override fun onTap(positionInWindow: Offset) {}
                        override fun onDoubleTap(sentence: ReaderSentenceItem) {}
                        override fun onSelectionStart(sentence: ReaderSentenceItem, offset: Int) {}
                        override fun onSelectionExtend(sentence: ReaderSentenceItem, offset: Int) {}
                        override fun onSelectionEnd(sentence: ReaderSentenceItem, anchorInWindow: Rect) {}
                    },
                    scrollRequests = MutableSharedFlow(),
                    onVisibleElementChanged = {},
                    onPageChanged = { p, _ -> onPage(p) },
                    pageTurnAnimation = animation,
                    twoPageViewMode = TwoPageViewMode.OFF,
                    backgroundColor = Color.Black,
                    pageProgressionDirection = dir,
                    comicReadingMode = ComicReadingMode.GUIDED_PANELS,
                    isComicBook = true,
                )
                }
            }
        }
        settle()
        // Panel detection runs on a background thread; wait until the first page is framed.
        val first = File(items.first().imagePath!!)
        rule.waitUntil(20_000) { ComicPanelDetector.getCachedPanels(first, dir == "rtl") != null }
        settle()
    }

    /** Lets taps resolve (double-tap timeout), curls finish and camera tweens land. */
    private fun settle(ms: Long = 1_500) {
        rule.mainClock.advanceTimeBy(ms)
        rule.waitForIdle()
    }

    private fun tapRight() {
        rule.onNodeWithTag("root").performTouchInput { click(Offset(right - 8f, centerY)) }
        settle()
    }

    private fun tapLeft() {
        rule.onNodeWithTag("root").performTouchInput { click(Offset(left + 8f, centerY)) }
        settle()
    }

    // ── HUD ─────────────────────────────────────────────────────────────────────────────────────

    /** What the HUD pill says: page, panel (or group first–last), panel count, step and steps. */
    private data class Hud(val page: Int, val pages: Int, val first: Int, val last: Int, val panels: Int, val step: Int, val steps: Int)

    private val hudPattern = Regex("""^(\d+)/(\d+) · (\d+)(?:–(\d+))?/(\d+)(?: \((\d+)/(\d+)\))?$""")

    private fun hud(): Hud? {
        val texts = rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true)
            .fetchSemanticsNodes(false)
            .flatMap { node -> node.config[SemanticsProperties.Text].map { it.text } }
        val m = texts.firstNotNullOfOrNull { hudPattern.find(it) } ?: return null
        val g = m.groupValues
        val first = g[3].toInt()
        return Hud(
            page = g[1].toInt(), pages = g[2].toInt(), first = first,
            last = g[4].takeIf { it.isNotEmpty() }?.toInt() ?: first,
            panels = g[5].toInt(),
            step = g[6].takeIf { it.isNotEmpty() }?.toInt() ?: 1,
            steps = g[7].takeIf { it.isNotEmpty() }?.toInt() ?: 1,
        )
    }

    private fun requireHud(what: String): Hud = requireNotNull(hud()) { "$what: no panel HUD on screen" }

    // ── Screenshot analysis ─────────────────────────────────────────────────────────────────────

    private inner class Shot(val bmp: Bitmap) {
        private val w = bmp.width
        private val px = IntArray(bmp.width * bmp.height).also { bmp.getPixels(it, 0, bmp.width, 0, 0, bmp.width, bmp.height) }

        private fun matches(px: Int, color: Int): Boolean =
            abs(AColor.red(px) - AColor.red(color)) <= 12 &&
                abs(AColor.green(px) - AColor.green(color)) <= 12 &&
                abs(AColor.blue(px) - AColor.blue(color)) <= 12

        fun centerColor(): Int? {
            val c = px[(bmp.height / 2) * w + bmp.width / 2]
            return allColors.firstOrNull { matches(c, it) }
        }

        /** Bounding box of [color] on screen, or null if it isn't visible. */
        fun bounds(color: Int): android.graphics.Rect? {
            var l = Int.MAX_VALUE; var t = Int.MAX_VALUE; var r = -1; var b = -1
            for (y in 0 until bmp.height) for (x in 0 until bmp.width) {
                if (matches(px[y * w + x], color)) {
                    if (x < l) l = x; if (x > r) r = x; if (y < t) t = y; if (y > b) b = y
                }
            }
            return if (r < 0) null else android.graphics.Rect(l, t, r, b)
        }
    }

    /** Like assertTrue, but builds the (expensive, screenshot-describing) message only on failure. */
    private inline fun expect(condition: Boolean, message: () -> String) {
        if (!condition) throw AssertionError(message())
    }

    private fun shot() = Shot(rule.onNodeWithTag("root").captureToImage().asAndroidBitmap())

    private fun name(color: Int?): String = when (color) {
        blue -> "blue"; orange -> "orange"; green -> "green"; red -> "red"; purple -> "purple"
        yellow -> "yellow"; cyan -> "cyan"; magenta -> "magenta"; teal -> "teal"; lime -> "lime"
        pink -> "pink"; brown -> "brown"; navy -> "navy"; olive -> "olive"; null -> "none"
        else -> "#%06x".format(color and 0xFFFFFF)
    }

    private fun describe(s: Shot): String = "view ${s.bmp.width}x${s.bmp.height}, centre=${name(s.centerColor())}, " +
        allColors.mapNotNull { c -> s.bounds(c)?.let { "${name(c)}=$it" } }.joinToString()

    /**
     * The camera shows what the HUD says, the way camera v2 promises:
     * - a single shot shows its whole panel (nothing cut off by the view's edges) and fills at least
     *   75% of the view in its limiting direction, unless the page's detail cap stops the zoom;
     * - a group shows every panel of the group whole;
     * - a step through a tall panel shows the panel's full width; the first step shows its top edge
     *   and the last step its bottom edge (a wide panel: full height, leading/trailing edge).
     */
    private fun assertShotHonoursTheHud(what: String, expectFill: Boolean = true) {
        val h = requireHud(what)
        val s = shot()
        val w = s.bmp.width
        val ht = s.bmp.height
        val page = pages[h.page - 1]
        val colors = (h.first..h.last).map { colorOf(h.page, it) }
        val boxes = colors.map { c -> requireNotNull(s.bounds(c)) { "$what: ${name(c)} not visible [$h] [${describe(s)}]" } }
        fun cut(b: android.graphics.Rect) = listOf(b.left <= 0, b.top <= 0, b.right >= w - 1, b.bottom >= ht - 1)
        if (h.steps == 1) {
            for ((i, b) in boxes.withIndex()) {
                expect(cut(b).none { it }) { "$what: ${name(colors[i])} cut off [$h] [${describe(s)}]" }
            }
            if (expectFill && h.first == h.last) {
                val b = boxes[0]
                val fill = maxOf(b.width() / w.toFloat(), b.height() / ht.toFloat())
                expect(fill >= 0.75f) { "$what: ${name(colors[0])} fills only ${"%.2f".format(fill)} [$h] [${describe(s)}]" }
            }
        } else {
            val b = boxes[0]
            val p = page.panels.first { it.color == colors[0] }
            val tall = (p.b - p.t) / (p.r - p.l) > ht / w.toFloat()
            val (l, t, r, bt) = cut(b)
            if (tall) {
                expect(!l && !r) { "$what: step ${h.step}/${h.steps} must show the full width [${describe(s)}]" }
                if (h.step == 1) expect(!t) { "$what: first step must show the top edge [${describe(s)}]" }
                if (h.step == h.steps) expect(!bt) { "$what: last step must show the bottom edge [${describe(s)}]" }
            } else {
                expect(!t && !bt) { "$what: step ${h.step}/${h.steps} must show the full height [${describe(s)}]" }
            }
        }
    }

    /** Asserts the HUD reads page/panel (and step) and the camera honours it. */
    private fun assertOn(page: Int, panel: Int, what: String, step: Int? = null) {
        val h = requireHud(what)
        assertEquals("$what: page [$h]", page, h.page)
        assertEquals("$what: panel [$h]", panel, h.first)
        if (step != null) assertEquals("$what: step [$h]", step, h.step)
        assertShotHonoursTheHud(what)
    }

    /** Taps forward until the HUD shows the next panel (or page); returns the new HUD. */
    private fun nextPanel(forward: () -> Unit = ::tapRight): Hud {
        val start = requireHud("before stepping")
        repeat(4) {
            forward()
            val now = requireHud("stepping")
            if (now.page != start.page || now.first != start.first) return now
        }
        error("never left panel ${start.first} on page ${start.page}")
    }

    // ── Page turns ──────────────────────────────────────────────────────────────────────────────

    private fun stepsThroughPanelsAndAcrossPages(animation: PageTurnAnimation) {
        var page = -1
        render(animation) { page = it }
        assertOn(1, 1, "$animation page A panel 1")
        nextPanel(); assertOn(1, 2, "$animation page A panel 2")
        nextPanel(); assertOn(1, 3, "$animation page A panel 3")

        // Past the last panel: the page turns and the next page opens on its FIRST panel (step 1).
        nextPanel()
        assertEquals("$animation: turned to page B", 1, page)
        assertOn(2, 1, "$animation page B panel 1 after turning forward", step = 1)
        nextPanel(); assertOn(2, 2, "$animation page B panel 2")

        // Back past panel 1: an explicit back-step opens the previous page on its LAST shot.
        nextPanel(::tapLeft)
        val back = requireHud("back to panel 1")
        assertEquals("$animation: back onto panel 1 at its last step", back.steps, back.step)
        assertOn(2, 1, "$animation page B back to panel 1")
        while (requireHud("rewinding").page == 2) tapLeft()
        assertEquals("$animation: turned back to page A", 0, page)
        assertOn(1, 3, "$animation page A last panel after stepping back")

        // Forward across two more turns, so the curl reuses its page leaves for pages it has shown.
        tapRight()
        assertEquals("$animation: forward to page B again", 1, page)
        assertOn(2, 1, "$animation page B panel 1 on the second visit", step = 1)
        while (requireHud("forward to C").page == 2) tapRight()
        assertEquals("$animation: turned to page C", 2, page)
        assertOn(3, 1, "$animation page C panel 1")
        nextPanel(); assertOn(3, 2, "$animation page C panel 2")
    }

    @Test
    fun curlTurnsFrameEachPagesPanelsInOrder() = stepsThroughPanelsAndAcrossPages(PageTurnAnimation.CURL)

    @Test
    fun slideTurnsFrameEachPagesPanelsInOrder() = stepsThroughPanelsAndAcrossPages(PageTurnAnimation.SLIDE)

    // ── Camera v2: stepping, grouping, every panel on every screen ──────────────────────────────

    @Test
    fun aTallPanelIsSteppedTopToBottomOnAPhone() {
        render(PageTurnAnimation.SLIDE, book = listOf(pageB, pageA))
        val h = requireHud("page B panel 1")
        assertEquals(1, h.first)
        assertTrue("the tall panel must be stepped on a phone-sized view [$h]", h.steps in 2..3)
        val tops = ArrayList<Int>()
        for (k in 1..h.steps) {
            assertOn(1, 1, "tall panel step $k", step = k)
            tops += requireNotNull(shot().bounds(red)).top
            if (k < h.steps) tapRight()
        }
        // Each step moves the camera down the panel, so the panel moves up on screen.
        assertTrue("steps must go top to bottom: red top per step $tops", tops.zipWithNext().all { (a, b) -> b <= a })
        tapRight(); assertOn(1, 2, "after the last step comes panel 2")
    }

    @Test
    fun tinyNeighboursAreShownTogether() {
        render(PageTurnAnimation.SLIDE, book = listOf(pageD, pageA))
        val h = requireHud("page D first shot")
        assertEquals("first shot groups panels 1–2 [$h]", 1 to 2, h.first to h.last)
        assertShotHonoursTheHud("group 1–2")
        tapRight()
        val h2 = requireHud("page D second shot")
        assertEquals("second shot groups panels 3–4 [$h2]", 3 to 4, h2.first to h2.last)
        assertShotHonoursTheHud("group 3–4")
    }

    /** Walks every shot of a four-page book at [dp] and checks each one honours the HUD. */
    private fun everyPanelIsShownWholeOrStepped(label: String, dp: DpSize) {
        size = dp
        render(PageTurnAnimation.SLIDE, book = listOf(pageA, pageB, pageC, pageD))
        val seen = HashSet<Pair<Int, Int>>()
        var guard = 0
        while (guard++ < 40) {
            val h = requireHud("$label walk")
            for (p in h.first..h.last) seen += h.page to p
            // Page D's small panels are held back by the page's own detail, not the camera.
            assertShotHonoursTheHud("$label page ${h.page} panel ${h.first}–${h.last} step ${h.step}/${h.steps}", expectFill = h.page != 4)
            if (h.page == 4 && h.last == h.panels && h.step == h.steps) break
            tapRight()
        }
        val expected = pages.withIndex().flatMap { (pi, pg) -> pg.panels.indices.map { (pi + 1) to (it + 1) } }.toSet()
        assertEquals("$label: every panel must be shown", expected, seen)
    }

    @Test
    fun everyPanelIsShownWholeOrSteppedOnAPhone() = everyPanelIsShownWholeOrStepped("phone", DpSize(360.dp, 640.dp))

    @Test
    fun everyPanelIsShownWholeOrSteppedOnAClosedFold() = everyPanelIsShownWholeOrStepped("fold closed", DpSize(400.dp, 880.dp))

    @Test
    fun everyPanelIsShownWholeOrSteppedOnAnOpenFold() = everyPanelIsShownWholeOrStepped("fold open", DpSize(720.dp, 660.dp))

    @Test
    fun everyPanelIsShownWholeOrSteppedOnATabletInLandscape() = everyPanelIsShownWholeOrStepped("tablet landscape", DpSize(960.dp, 600.dp))

    private fun lumaStats(bmp: Bitmap): String {
        val x0 = (bmp.width * 0.3f).toInt(); val x1 = (bmp.width * 0.7f).toInt()
        val y0 = (bmp.height * 0.3f).toInt(); val y1 = (bmp.height * 0.7f).toInt()
        var mn = 255; var mx = 0; var sum = 0L; var n = 0
        for (y in y0 until y1 step 4) for (x in x0 until x1 step 4) {
            val p = bmp.getPixel(x, y); val l = (AColor.red(p) + AColor.green(p) + AColor.blue(p)) / 3
            if (l < mn) mn = l; if (l > mx) mx = l; sum += l; n++
        }
        return "luma min=$mn max=$mx mean=${sum / n} size=${bmp.width}x${bmp.height} centre=#%06x".format(bmp.getPixel(bmp.width / 2, bmp.height / 2) and 0xFFFFFF)
    }

    /** Mean brightness difference between horizontal neighbours in the view's central area. */
    private fun fineDetail(bmp: Bitmap): Float {
        val x0 = (bmp.width * 0.3f).toInt()
        val x1 = (bmp.width * 0.7f).toInt()
        val y0 = (bmp.height * 0.3f).toInt()
        val y1 = (bmp.height * 0.7f).toInt()
        val row = IntArray(x1 - x0)
        var sum = 0L
        var n = 0
        for (y in y0 until y1 step 2) {
            bmp.getPixels(row, 0, row.size, x0, y, row.size, 1)
            for (i in 1 until row.size) {
                val a = (AColor.red(row[i]) + AColor.green(row[i]) + AColor.blue(row[i])) / 3
                val b = (AColor.red(row[i - 1]) + AColor.green(row[i - 1]) + AColor.blue(row[i - 1])) / 3
                sum += abs(a - b)
                n++
            }
        }
        return sum / n.toFloat()
    }

    @Test
    fun sharpZoomShowsDetailThePageBitmapCannot() {
        // First the page bitmap alone: sharp zoom off, camera on the grain panel.
        sharpZoom = false
        render(PageTurnAnimation.SLIDE, book = listOf(pageE, pageA))
        while (requireHud("to the grain panel").first < 2) tapRight()
        assertEquals("on the grain panel", 2, requireHud("grain panel").first)
        settle()
        val baseShot = rule.onNodeWithTag("root").captureToImage().asAndroidBitmap()
        val base = fineDetail(baseShot)
        // The enlarged bitmap must show the grain panel (soft, but not flat), or the comparison is void.
        assertTrue("the grain panel must be on screen before the tile: ${lumaStats(baseShot)}", base > 2f)

        // Then the same camera position with sharp zoom on: the tile decodes off the main thread.
        // Measured on hello_tablet: bitmap 33.1, tile 43.3 (+31%) at about 1.1 source px per screen
        // px; with sharp zoom disabled the two are identical. 20% sits clear of both.
        rule.runOnIdle { sharpZoom = true }
        var sharp = base
        try {
            rule.waitUntil(10_000) {
                settle(200)
                sharp = fineDetail(rule.onNodeWithTag("root").captureToImage().asAndroidBitmap())
                sharp >= base * 1.2f
            }
        } catch (e: androidx.compose.ui.test.ComposeTimeoutException) {
            // reported below with the measurements
        }
        android.util.Log.i("GuidedPanelsDeviceTest", "sharp zoom fine detail: bitmap $base, tile $sharp")
        assertTrue("sharp zoom must show clearly finer detail: bitmap $base, tile $sharp", sharp >= base * 1.2f)
    }

    // ── Rotation and fold ───────────────────────────────────────────────────────────────────────

    @Test
    fun rotatingOrUnfoldingReframesTheSamePanel() {
        var page = -1
        render(PageTurnAnimation.SLIDE) { page = it }
        nextPanel(); assertOn(1, 2, "portrait panel 2")

        // Rotate to landscape (a fold opening is the same event for the camera: the view changes size).
        rule.runOnIdle { size = DpSize(600.dp, 360.dp) }
        settle()
        assertOn(1, 2, "landscape keeps panel 2", step = 1)

        // Unfolded-tablet size, then back to the phone.
        rule.runOnIdle { size = DpSize(700.dp, 620.dp) }
        settle()
        assertOn(1, 2, "unfolded keeps panel 2", step = 1)
        rule.runOnIdle { size = DpSize(360.dp, 600.dp) }
        settle()
        assertOn(1, 2, "back to portrait keeps panel 2", step = 1)

        // Reading carries on from where it was: panel 3, then the next page.
        nextPanel(); assertOn(1, 3, "after resizing, the next panel is 3")
        nextPanel()
        assertEquals("then the page turns", 1, page)
    }

    // ── Drag to peek ────────────────────────────────────────────────────────────────────────────

    @Test
    fun dragToPeekMovesTheCameraAndEasesBackAfterRelease() {
        render(PageTurnAnimation.SLIDE)
        nextPanel(); assertOn(1, 2, "panel 2 before the drag")
        val framed = requireNotNull(shot().bounds(orange))

        // A slow drag down to read above the panel: the camera follows the finger. A real finger at
        // this speed (~250 px/s) sends many small moves, each well under touch slop on its own.
        // (Panel 2 sits on the bottom edge of the page, so there is nothing to see below it.)
        rule.onNodeWithTag("root").performTouchInput {
            down(center)
            repeat(50) {
                moveBy(Offset(0f, 4f), delayMillis = 16)
            }
            up()
        }
        rule.mainClock.autoAdvance = false
        rule.mainClock.advanceTimeBy(100)
        rule.waitForIdle()
        val peeked = requireNotNull(shot().bounds(orange))
        expect(peeked.top - framed.top >= 60) { "drag must move the panel down on screen: before=$framed after=$peeked [${describe(shot())}]" }

        // Still peeking a while after release, so the reader can finish the text.
        rule.mainClock.advanceTimeBy(1_500)
        rule.waitForIdle()
        val stillPeeked = requireNotNull(shot().bounds(orange))
        assertTrue("camera came back too early: framed=$framed now=$stillPeeked", stillPeeked.top - framed.top >= 60)

        // About 2.5 s after release it eases back (0.9 s glide) to the panel.
        rule.mainClock.advanceTimeBy(2_500)
        rule.waitForIdle()
        rule.mainClock.autoAdvance = true
        val back = requireNotNull(shot().bounds(orange))
        assertTrue("camera must return to the panel: framed=$framed back=$back", abs(back.top - framed.top) <= 3 && abs(back.left - framed.left) <= 3)
        assertOn(1, 2, "panel 2 after the camera returned")

        // A slow sideways drag peeks too. It must not step to another panel.
        rule.onNodeWithTag("root").performTouchInput {
            down(center)
            repeat(30) { moveBy(Offset(-4f, 0f), delayMillis = 16) }
        }
        val sideways = requireNotNull(shot().bounds(orange))
        rule.onNodeWithTag("root").performTouchInput { up() }
        settle()
        // The left edge runs off the screen, so measure the right one.
        assertTrue("slow sideways drag must move the camera: framed=$framed during=$sideways", framed.right - sideways.right >= 60)
        assertEquals("a slow sideways drag must not step panels", 2, requireHud("after sideways drag").first)
    }

    @Test
    fun aQuickFlickStillStepsPanels() {
        render(PageTurnAnimation.SLIDE)
        nextPanel(); assertOn(1, 2, "panel 2 before the flick")
        rule.onNodeWithTag("root").performTouchInput {
            down(Offset(centerX + 120f, centerY))
            moveBy(Offset(-120f, 0f), delayMillis = 16)
            moveBy(Offset(-120f, 0f), delayMillis = 16)
            up()
        }
        settle()
        val h = requireHud("after the flick")
        assertTrue("a left flick moves forward from panel 2 [$h]", h.first == 3 || (h.first == 2 && h.step > 1))
    }

    // ── Right to left ───────────────────────────────────────────────────────────────────────────

    @Test
    fun rtlReadsPanelsRightToLeftAndAdvancesWithLeftTapsAndRightFlicks() {
        var page = -1
        // RTL reading order: on page A the right-hand bottom panel comes before the left one; on
        // page B the right column comes first.
        readingOrder = mapOf(1 to listOf(blue, green, orange), 2 to listOf(purple, yellow, red))
        render(PageTurnAnimation.SLIDE, dir = "rtl") { page = it }
        assertOn(1, 1, "RTL page A panel 1")

        // In RTL the left edge goes forward, and the right-hand bottom panel is read first.
        nextPanel(::tapLeft); assertOn(1, 2, "RTL panel 2")
        assertEquals("RTL panel 2 shows the bottom-right (green) panel", green, pageAPanelShownRtl())
        nextPanel(::tapRight); assertOn(1, 1, "RTL right edge goes back to panel 1")
        nextPanel(::tapLeft); assertOn(1, 2, "RTL panel 2 again")

        // A quick flick to the right moves forward in RTL.
        rule.onNodeWithTag("root").performTouchInput {
            down(Offset(centerX - 120f, centerY))
            moveBy(Offset(120f, 0f), delayMillis = 16)
            moveBy(Offset(120f, 0f), delayMillis = 16)
            up()
        }
        settle()
        val afterFlick = requireHud("after RTL flick")
        assertTrue("RTL right flick moves forward [$afterFlick]", afterFlick.first == 3 || (afterFlick.first == 2 && afterFlick.step > 1))
        while (requireHud("to RTL panel 3").first < 3) tapLeft()
        assertEquals("RTL panel 3 is the bottom-left (orange) panel", orange, pageAPanelShownRtl())

        // Past the last panel, the left edge turns to the next page, on its first RTL panel: on
        // page B that is the right-hand top panel.
        while (requireHud("to page B").page == 1) tapLeft()
        assertEquals("RTL turned to page B", 1, page)
        assertOn(2, 1, "RTL page B panel 1 is the top-right (purple) panel")
    }

    /** Which of page A's lower panels the RTL camera centres on. */
    private fun pageAPanelShownRtl(): Int? {
        val s = shot()
        val g = s.bounds(green)
        val o = s.bounds(orange)
        fun area(b: android.graphics.Rect?) = b?.let { it.width() * it.height() } ?: 0
        return if (area(g) >= area(o)) green else orange
    }
}
