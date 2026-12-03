package org.hello.reader.feature.reader.panelbench

import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import org.hello.reader.feature.reader.NormalizedPanelRect

/**
 * Deterministic JVM synthetic comic-page generator for the Part E benchmark.
 *
 * Covers all 13 [ComicLayoutClass] categories:
 * - Clean grids on light/off-white paper and dark/black gutters (thin 1–2 px and thick 4–6 px borders)
 * - Banner & asymmetric L-shaped layouts
 * - Dark art / solid black objects touching dark gutters
 * - Speech balloons straddling gutters at 5–15% of gutter span
 * - Framed white skies & bright vertical gaps inside panels
 * - Staggered rows & insets (both bottom-right inset after host and top-left inset before host)
 * - Borderless panels with paper-colored edges, parallel slanted diagonal gutters, circular insets, and broken borders
 * - Off-white paper, JPEG-like 8×8 block noise, vignette, and 0.55°–1.45° scan skew with rotated GT boxes
 * - Full-bleed splashes & wide two-page spreads (LTR and RTL)
 * - Right-to-left manga layouts
 * - Multi-panel full-bleed pages touching the page edge
 * - Text-only / credits / chapter-title pages
 */
object SyntheticPageGenerator {

    private const val DEFAULT_W = 480
    private const val DEFAULT_H = 720
    private const val SPREAD_W = 840
    private const val SPREAD_H = 560

    /**
     * Separate seed bases so weight tuning never overlaps gate evaluation:
     * - [TRAIN_SEED_BASE]: tuning, diagnostics, and candidate ablation tests.
     * - [EVAL_SEED_BASE]: primary synthetic benchmark gate (`baseline.json`).
     * - [HOLDOUT_SEED_BASE]: second synthetic gate (`baseline-holdout.json`). Do NOT tune on this split.
     */
    const val EVAL_SEED_BASE = 10_000L
    const val TRAIN_SEED_BASE = 1_000L
    const val HOLDOUT_SEED_BASE = 77_000L

    /**
     * Coupled inverse/forward rotation used by [buildNoisyAndSkewed].
     *
     * Pixel rendering samples source coordinates via [toSource] = `R(angleRad) * (dest - c) + c`,
     * which rotates the rendered image by `-angleRad`. Ground-truth panel corners map forward via
     * [toDest] = `R(-angleRad) * (src - c) + c`, the exact inverse of [toSource].
     */
    internal class SkewTransform(
        angleRad: Double,
        private val cx: Double,
        private val cy: Double,
    ) {
        private val cosA = cos(angleRad)
        private val sinA = sin(angleRad)

        fun toSource(destX: Double, destY: Double): Pair<Double, Double> {
            val dx = destX - cx
            val dy = destY - cy
            return (dx * cosA + dy * sinA + cx) to (-dx * sinA + dy * cosA + cy)
        }

        fun toDest(srcX: Double, srcY: Double): Pair<Double, Double> {
            val dx = srcX - cx
            val dy = srcY - cy
            return (dx * cosA - dy * sinA + cx) to (dx * sinA + dy * cosA + cy)
        }
    }

    private data class PixelRect(
        val x0: Int,
        val y0: Int,
        val x1: Int,
        val y1: Int,
        val borderThickness: Int = 2,
        val borderColor: Int = 0xFF101010.toInt(),
        val isDarkScene: Boolean = false,
        val hasWhiteSky: Boolean = false,
        val slantPx: Int = 0,
        val paperEdgeMatchColor: Int? = null,
        val brokenBorder: Boolean = false,
    ) {
        fun toNormalized(pageW: Int, pageH: Int): NormalizedPanelRect {
            val left = (min(x0, x0 + slantPx).toFloat() / pageW).coerceIn(0f, 1f)
            val right = (max(x1, x1 + slantPx).toFloat() / pageW).coerceIn(0f, 1f)
            val top = (y0.toFloat() / pageH).coerceIn(0f, 1f)
            val bottom = (y1.toFloat() / pageH).coerceIn(0f, 1f)
            return NormalizedPanelRect(left = left, top = top, right = right, bottom = bottom)
        }
    }

    /** Streams [pagesPerClass] deterministic pages for every [ComicLayoutClass] without holding all bitmaps in heap. */
    fun generateSuiteSequence(
        pagesPerClass: Int = 24,
        seedBase: Long = EVAL_SEED_BASE,
    ): Sequence<BenchmarkPage> = sequence {
        for ((classIdx, layoutClass) in ComicLayoutClass.entries.withIndex()) {
            for (i in 0 until pagesPerClass) {
                val seed = seedBase + classIdx * 1_000L + i
                yield(generatePage(layoutClass = layoutClass, seed = seed, index = i))
            }
        }
    }

    /** Generates [pagesPerClass] deterministic pages for every [ComicLayoutClass]. */
    fun generateSuite(
        pagesPerClass: Int = 24,
        seedBase: Long = EVAL_SEED_BASE,
    ): List<BenchmarkPage> = generateSuiteSequence(pagesPerClass, seedBase).toList()

    fun generatePage(
        layoutClass: ComicLayoutClass,
        seed: Long,
        index: Int = 0,
    ): BenchmarkPage {
        val rng = Random(seed)
        return when (layoutClass) {
            ComicLayoutClass.CLEAN_GRID_LIGHT -> buildCleanGrid(layoutClass, index, rng, darkGutter = false, isRtl = false)
            ComicLayoutClass.CLEAN_GRID_DARK -> buildCleanGrid(layoutClass, index, rng, darkGutter = true, isRtl = false)
            ComicLayoutClass.BANNER_AND_ASYMMETRIC -> buildBannerOrLShape(layoutClass, index, rng, isRtl = false)
            ComicLayoutClass.DARK_ART_ON_DARK_GUTTER -> buildDarkArtOnDarkGutter(layoutClass, index, rng)
            ComicLayoutClass.BALLOON_CROSSING_GUTTER -> buildBalloonCrossingGutter(layoutClass, index, rng)
            ComicLayoutClass.FRAMED_WHITE_SKY -> buildFramedWhiteSky(layoutClass, index, rng)
            ComicLayoutClass.STAGGERED_AND_INSET -> buildStaggeredOrInset(layoutClass, index, rng)
            ComicLayoutClass.BORDERLESS_AND_SLANTED -> buildBorderlessOrSlanted(layoutClass, index, rng)
            ComicLayoutClass.NOISY_AND_SKEWED -> buildNoisyAndSkewed(layoutClass, index, rng)
            ComicLayoutClass.SPLASH_AND_SPREAD -> buildSplashOrSpread(layoutClass, index, rng)
            ComicLayoutClass.MANGA_RTL -> buildMangaRtl(layoutClass, index, rng)
            ComicLayoutClass.FULL_BLEED_MULTI_PANEL -> buildFullBleedMultiPanel(layoutClass, index, rng)
            ComicLayoutClass.TEXT_ONLY_PAGE -> buildTextOnlyPage(layoutClass, index, rng)
        }
    }

    // ── Layout Builders ───────────────────────────────────────────────────────

    private fun buildCleanGrid(
        layoutClass: ComicLayoutClass,
        index: Int,
        rng: Random,
        darkGutter: Boolean,
        isRtl: Boolean,
    ): BenchmarkPage {
        val w = DEFAULT_W
        val h = DEFAULT_H
        val gutterColor = if (darkGutter) rgb(12 + rng.nextInt(14), 12 + rng.nextInt(14), 16 + rng.nextInt(14))
        else pickLightPaper(rng)
        val pixels = IntArray(w * h) { gutterColor }

        val rows = 2 + (index % 3) // 2, 3, or 4 rows
        val margin = 16 + rng.nextInt(12)
        val gutter = 10 + rng.nextInt(10)
        // Alternate thin (1-2 px) and thick (4-5 px) borders across pages
        val borderThickness = if (index % 2 == 0) 1 + rng.nextInt(2) else 4 + rng.nextInt(2)
        val borderColor = if (darkGutter) rgb(225, 225, 232) else rgb(18, 18, 22)

        val rowHeights = splitRange(h - 2 * margin - (rows - 1) * gutter, rows, rng)
        val rects = ArrayList<PixelRect>()
        var y = margin
        for (r in 0 until rows) {
            val cols = 1 + rng.nextInt(3) // 1..3 columns
            val colWidths = splitRange(w - 2 * margin - (cols - 1) * gutter, cols, rng)
            val rowRects = ArrayList<PixelRect>(cols)
            var x = margin
            for (c in 0 until cols) {
                rowRects += PixelRect(
                    x0 = x,
                    y0 = y,
                    x1 = x + colWidths[c],
                    y1 = y + rowHeights[r],
                    borderThickness = borderThickness,
                    borderColor = borderColor,
                )
                x += colWidths[c] + gutter
            }
            if (isRtl) rowRects.reverse()
            rects += rowRects
            y += rowHeights[r] + gutter
        }

        for (rect in rects) {
            renderPanelArt(pixels, w, h, rect, rng)
        }

        return BenchmarkPage(
            id = "${layoutClass.name.lowercase()}_$index",
            layoutClass = layoutClass,
            width = w,
            height = h,
            isRtl = isRtl,
            groundTruthPanels = rects.map { it.toNormalized(w, h) },
            pixels = pixels,
        )
    }

    private fun buildBannerOrLShape(
        layoutClass: ComicLayoutClass,
        index: Int,
        rng: Random,
        isRtl: Boolean,
    ): BenchmarkPage {
        val w = DEFAULT_W
        val h = DEFAULT_H
        val darkGutter = index % 2 == 1
        val gutterColor = if (darkGutter) rgb(14, 14, 18) else pickLightPaper(rng)
        val borderColor = if (darkGutter) rgb(220, 220, 225) else rgb(20, 20, 24)
        val borderThickness = if (index % 3 == 0) 2 else 3
        val pixels = IntArray(w * h) { gutterColor }

        val margin = 18
        val gutter = 12
        val rects = ArrayList<PixelRect>()

        if (index % 2 == 0) {
            val topH = (h * (0.20f + rng.nextFloat() * 0.06f)).roundToInt()
            val botH = (h * (0.18f + rng.nextFloat() * 0.05f)).roundToInt()
            val midY0 = margin + topH + gutter
            val midY1 = h - margin - botH - gutter
            val splitX = (w * (0.42f + rng.nextFloat() * 0.14f)).roundToInt()
            val rightMidY = (midY0 + midY1) / 2

            rects += PixelRect(margin, margin, w - margin, margin + topH, borderThickness, borderColor)
            val leftTall = PixelRect(margin, midY0, splitX - gutter / 2, midY1, borderThickness, borderColor)
            val rightTop = PixelRect(splitX + gutter / 2, midY0, w - margin, rightMidY - gutter / 2, borderThickness, borderColor)
            val rightBot = PixelRect(splitX + gutter / 2, rightMidY + gutter / 2, w - margin, midY1, borderThickness, borderColor)
            if (isRtl) {
                rects += rightTop
                rects += rightBot
                rects += leftTall
            } else {
                rects += leftTall
                rects += rightTop
                rects += rightBot
            }
            rects += PixelRect(margin, h - margin - botH, w - margin, h - margin, borderThickness, borderColor)
        } else {
            val r1H = (h * 0.30f).roundToInt()
            val r2H = (h * 0.30f).roundToInt()
            val y1 = margin + r1H + gutter
            val y2 = y1 + r2H + gutter
            val splitTop = (w * 0.62f).roundToInt()
            val row1 = mutableListOf(
                PixelRect(margin, margin, splitTop - gutter / 2, margin + r1H, borderThickness, borderColor),
                PixelRect(splitTop + gutter / 2, margin, w - margin, margin + r1H, borderThickness, borderColor),
            )
            if (isRtl) row1.reverse()
            rects += row1

            val colW = (w - 2 * margin - 2 * gutter) / 3
            val row2 = mutableListOf(
                PixelRect(margin, y1, margin + colW, y1 + r2H, borderThickness, borderColor),
                PixelRect(margin + colW + gutter, y1, margin + 2 * colW + gutter, y1 + r2H, borderThickness, borderColor),
                PixelRect(margin + 2 * (colW + gutter), y1, w - margin, y1 + r2H, borderThickness, borderColor),
            )
            if (isRtl) row2.reverse()
            rects += row2
            rects += PixelRect(margin, y2, w - margin, h - margin, borderThickness, borderColor)
        }

        for (rect in rects) {
            renderPanelArt(pixels, w, h, rect, rng)
        }

        return BenchmarkPage(
            id = "${layoutClass.name.lowercase()}_$index",
            layoutClass = layoutClass,
            width = w,
            height = h,
            isRtl = isRtl,
            groundTruthPanels = rects.map { it.toNormalized(w, h) },
            pixels = pixels,
        )
    }

    private fun buildDarkArtOnDarkGutter(
        layoutClass: ComicLayoutClass,
        index: Int,
        rng: Random,
    ): BenchmarkPage {
        val w = DEFAULT_W
        val h = DEFAULT_H
        val gutterColor = rgb(8, 8, 12)
        val pixels = IntArray(w * h) { gutterColor }

        val margin = 16
        val gutter = 12
        val rows = 3
        val rowHeights = splitRange(h - 2 * margin - (rows - 1) * gutter, rows, rng)
        val rects = ArrayList<PixelRect>()
        var y = margin
        for (r in 0 until rows) {
            val cols = if (r == 0 || (r == 2 && index % 2 == 0)) 1 else 2
            val colWidths = splitRange(w - 2 * margin - (cols - 1) * gutter, cols, rng)
            var x = margin
            for (c in 0 until cols) {
                rects += PixelRect(
                    x0 = x,
                    y0 = y,
                    x1 = x + colWidths[c],
                    y1 = y + rowHeights[r],
                    borderThickness = if (index % 3 == 0) 0 else 2,
                    borderColor = rgb(36, 36, 44),
                    isDarkScene = true,
                )
                x += colWidths[c] + gutter
            }
            y += rowHeights[r] + gutter
        }

        for ((idx, rect) in rects.withIndex()) {
            renderPanelArt(pixels, w, h, rect, rng)
            val darkColor = rgb(10, 10, 14)
            if (idx % 2 == 0) {
                val poleW = max(14, (rect.x1 - rect.x0) / 7)
                val poleX = rect.x0 + ((rect.x1 - rect.x0) * (0.35f + rng.nextFloat() * 0.3f)).roundToInt()
                fillRect(pixels, w, h, poleX, rect.y0, poleX + poleW, rect.y1, darkColor)
            } else {
                val bandH = max(16, (rect.y1 - rect.y0) / 5)
                fillRect(pixels, w, h, rect.x0, rect.y0, rect.x1, rect.y0 + bandH, darkColor)
                fillRect(pixels, w, h, rect.x0, rect.y1 - bandH, rect.x1, rect.y1, darkColor)
            }
        }

        return BenchmarkPage(
            id = "${layoutClass.name.lowercase()}_$index",
            layoutClass = layoutClass,
            width = w,
            height = h,
            isRtl = false,
            groundTruthPanels = rects.map { it.toNormalized(w, h) },
            pixels = pixels,
        )
    }

    private fun buildBalloonCrossingGutter(
        layoutClass: ComicLayoutClass,
        index: Int,
        rng: Random,
    ): BenchmarkPage {
        val w = DEFAULT_W
        val h = DEFAULT_H
        val darkGutter = index % 2 == 1
        val gutterColor = if (darkGutter) rgb(14, 14, 18) else pickLightPaper(rng)
        val borderColor = if (darkGutter) rgb(225, 225, 230) else rgb(20, 20, 24)
        val pixels = IntArray(w * h) { gutterColor }

        val margin = 18
        val gutter = 12
        val rows = 3
        val rowHeights = splitRange(h - 2 * margin - (rows - 1) * gutter, rows, rng)
        val rects = ArrayList<PixelRect>()
        val rowYs = IntArray(rows)
        var y = margin
        for (r in 0 until rows) {
            rowYs[r] = y
            val cols = 2
            val colWidths = splitRange(w - 2 * margin - gutter, cols, rng)
            var x = margin
            for (c in 0 until cols) {
                rects += PixelRect(x, y, x + colWidths[c], y + rowHeights[r], 2, borderColor)
                x += colWidths[c] + gutter
            }
            y += rowHeights[r] + gutter
        }

        for (rect in rects) {
            renderPanelArt(pixels, w, h, rect, rng)
        }

        for (r in 0 until rows - 1) {
            val gutterY = rowYs[r] + rowHeights[r] + gutter / 2
            val bx = margin + 60 + rng.nextInt(w - 2 * margin - 120)
            val rx = 16 + rng.nextInt(20)
            val ry = 14 + rng.nextInt(12)
            drawSpeechBalloon(pixels, w, h, bx, gutterY, rx, ry)
        }
        val midX = rects[0].x1 + gutter / 2
        val by = rowYs[1] + rowHeights[1] / 2
        drawSpeechBalloon(pixels, w, h, midX, by, 24 + rng.nextInt(12), 14 + rng.nextInt(12))

        return BenchmarkPage(
            id = "${layoutClass.name.lowercase()}_$index",
            layoutClass = layoutClass,
            width = w,
            height = h,
            isRtl = false,
            groundTruthPanels = rects.map { it.toNormalized(w, h) },
            pixels = pixels,
        )
    }

    private fun buildFramedWhiteSky(
        layoutClass: ComicLayoutClass,
        index: Int,
        rng: Random,
    ): BenchmarkPage {
        val w = DEFAULT_W
        val h = DEFAULT_H
        val gutterColor = pickLightPaper(rng)
        val borderColor = rgb(16, 16, 20)
        val pixels = IntArray(w * h) { gutterColor }

        val margin = 18
        val gutter = 12
        val rows = 3
        val rowHeights = splitRange(h - 2 * margin - (rows - 1) * gutter, rows, rng)
        val rects = ArrayList<PixelRect>()
        var y = margin
        for (r in 0 until rows) {
            val cols = if (r == 1) 2 else 1
            val colWidths = splitRange(w - 2 * margin - (cols - 1) * gutter, cols, rng)
            var x = margin
            for (c in 0 until cols) {
                rects += PixelRect(
                    x0 = x,
                    y0 = y,
                    x1 = x + colWidths[c],
                    y1 = y + rowHeights[r],
                    borderThickness = 2 + (index % 2),
                    borderColor = borderColor,
                    hasWhiteSky = true,
                )
                x += colWidths[c] + gutter
            }
            y += rowHeights[r] + gutter
        }

        for (rect in rects) {
            renderPanelArt(pixels, w, h, rect, rng)
            if (rect.x1 - rect.x0 > w / 2) {
                val gapX = (rect.x0 + rect.x1) / 2
                fillRect(pixels, w, h, gapX - 8, rect.y0 + 3, gapX + 8, rect.y1 - 3, rgb(252, 252, 252))
                drawBorder(pixels, w, h, rect)
            }
        }

        return BenchmarkPage(
            id = "${layoutClass.name.lowercase()}_$index",
            layoutClass = layoutClass,
            width = w,
            height = h,
            isRtl = false,
            groundTruthPanels = rects.map { it.toNormalized(w, h) },
            pixels = pixels,
        )
    }

    private fun buildStaggeredOrInset(
        layoutClass: ComicLayoutClass,
        index: Int,
        rng: Random,
    ): BenchmarkPage {
        val w = DEFAULT_W
        val h = DEFAULT_H
        val gutterColor = if (index % 2 == 0) pickLightPaper(rng) else rgb(16, 16, 20)
        val borderColor = if (index % 2 == 0) rgb(18, 18, 22) else rgb(230, 230, 235)
        val pixels = IntArray(w * h) { gutterColor }

        val margin = 16
        val gutter = 12
        val rects = ArrayList<PixelRect>()

        when (index % 3) {
            0 -> {
                // Bottom-right inset: host is read first, then the bottom-right inset
                val topH = (h * 0.56f).roundToInt()
                val bgPanel = PixelRect(margin, margin, w - margin, margin + topH, 3, borderColor)
                val insetW = (w * 0.36f).roundToInt()
                val insetH = (topH * 0.44f).roundToInt()
                val insetX = w - margin - insetW - 18
                val insetY = margin + topH - insetH - 18
                val insetPanel = PixelRect(insetX, insetY, insetX + insetW, insetY + insetH, 4, borderColor)

                val botY = margin + topH + gutter
                val midX = w / 2
                val botLeft = PixelRect(margin, botY, midX - gutter / 2, h - margin, 3, borderColor)
                val botRight = PixelRect(midX + gutter / 2, botY, w - margin, h - margin, 3, borderColor)

                rects += listOf(bgPanel, insetPanel, botLeft, botRight)

                renderPanelArt(pixels, w, h, bgPanel, rng)
                fillRect(pixels, w, h, insetX - 6, insetY - 6, insetX + insetW + 6, insetY + insetH + 6, gutterColor)
                renderPanelArt(pixels, w, h, insetPanel, rng)
                renderPanelArt(pixels, w, h, botLeft, rng)
                renderPanelArt(pixels, w, h, botRight, rng)
            }
            1 -> {
                // Staggered two-column layout with offset horizontal breaks
                val midX = w / 2
                val leftBreak = (h * (0.36f + rng.nextFloat() * 0.08f)).roundToInt()
                val rightBreak = (h * (0.58f + rng.nextFloat() * 0.08f)).roundToInt()
                val p1 = PixelRect(margin, margin, midX - gutter / 2, leftBreak - gutter / 2, 3, borderColor)
                val p2 = PixelRect(midX + gutter / 2, margin, w - margin, rightBreak - gutter / 2, 3, borderColor)
                val p3 = PixelRect(margin, leftBreak + gutter / 2, midX - gutter / 2, h - margin, 3, borderColor)
                val p4 = PixelRect(midX + gutter / 2, rightBreak + gutter / 2, w - margin, h - margin, 3, borderColor)
                rects += listOf(p1, p2, p3, p4)
                for (r in rects) renderPanelArt(pixels, w, h, r, rng)
            }
            else -> {
                // Top-left inset: inset sits in the top-left corner so it is read FIRST, then the host
                val topH = (h * 0.56f).roundToInt()
                val bgPanel = PixelRect(margin, margin, w - margin, margin + topH, 3, borderColor)
                val insetW = (w * 0.36f).roundToInt()
                val insetH = (topH * 0.44f).roundToInt()
                val insetX = margin + 16
                val insetY = margin + 16
                val insetPanel = PixelRect(insetX, insetY, insetX + insetW, insetY + insetH, 4, borderColor)

                val botY = margin + topH + gutter
                val midX = w / 2
                val botLeft = PixelRect(margin, botY, midX - gutter / 2, h - margin, 3, borderColor)
                val botRight = PixelRect(midX + gutter / 2, botY, w - margin, h - margin, 3, borderColor)

                // Reading order: inset first, then host, then bottom row
                rects += listOf(insetPanel, bgPanel, botLeft, botRight)

                renderPanelArt(pixels, w, h, bgPanel, rng)
                fillRect(pixels, w, h, insetX - 6, insetY - 6, insetX + insetW + 6, insetY + insetH + 6, gutterColor)
                renderPanelArt(pixels, w, h, insetPanel, rng)
                renderPanelArt(pixels, w, h, botLeft, rng)
                renderPanelArt(pixels, w, h, botRight, rng)
            }
        }

        return BenchmarkPage(
            id = "${layoutClass.name.lowercase()}_$index",
            layoutClass = layoutClass,
            width = w,
            height = h,
            isRtl = false,
            groundTruthPanels = rects.map { it.toNormalized(w, h) },
            pixels = pixels,
        )
    }

    private fun buildBorderlessOrSlanted(
        layoutClass: ComicLayoutClass,
        index: Int,
        rng: Random,
    ): BenchmarkPage {
        val w = DEFAULT_W
        val h = DEFAULT_H
        val gutterColor = pickLightPaper(rng)
        val borderColor = rgb(20, 20, 24)
        val pixels = IntArray(w * h) { gutterColor }

        val margin = 18
        val gutter = 12
        val rects = ArrayList<PixelRect>()

        when (index % 4) {
            0 -> {
                // (a) Borderless panels whose art has paper-colored areas touching the panel edges
                val rows = 3
                val rowHeights = splitRange(h - 2 * margin - (rows - 1) * gutter, rows, rng)
                var y = margin
                for (r in 0 until rows) {
                    val cols = if (r == 1) 2 else 1
                    val colWidths = splitRange(w - 2 * margin - (cols - 1) * gutter, cols, rng)
                    var x = margin
                    for (c in 0 until cols) {
                        rects += PixelRect(
                            x0 = x,
                            y0 = y,
                            x1 = x + colWidths[c],
                            y1 = y + rowHeights[r],
                            borderThickness = 0,
                            paperEdgeMatchColor = gutterColor,
                        )
                        x += colWidths[c] + gutter
                    }
                    y += rowHeights[r] + gutter
                }
                for (rect in rects) {
                    renderPanelArt(pixels, w, h, rect, rng)
                }
            }
            1 -> {
                // (b) Parallel slanted gutters: both neighbors share the SAME diagonal slant so
                // NO straight vertical cut exists anywhere between them!
                val topH = (h * 0.24f).roundToInt()
                val midH = (h * 0.44f).roundToInt()
                val y1 = margin + topH + gutter
                val y2 = y1 + midH + gutter
                val slant = if (index % 8 < 4) 38 else -38
                val diagGutter = 12
                val leftRightEdge = w / 2 - diagGutter / 2
                val rightLeftEdge = w / 2 + diagGutter / 2

                val topBanner = PixelRect(margin, margin, w - margin, margin + topH, 2, borderColor)
                // Left panel: left edge straight at margin, right edge slanted by `slant`
                val leftSlantX0 = margin
                val leftSlantX1Top = leftRightEdge
                val leftSlantX1Bot = leftRightEdge + slant
                // Right panel: left edge slanted by `slant`, right edge straight at w - margin
                val rightSlantX0Top = rightLeftEdge
                val rightSlantX0Bot = rightLeftEdge + slant
                val rightSlantX1 = w - margin
                val botBanner = PixelRect(margin, y2, w - margin, h - margin, 2, borderColor)

                renderPanelArt(pixels, w, h, topBanner, rng)
                renderTrapezoidPanel(
                    pixels, w, h,
                    topLeftX = leftSlantX0, topRightX = leftSlantX1Top,
                    botLeftX = leftSlantX0, botRightX = leftSlantX1Bot,
                    y0 = y1, y1 = y1 + midH,
                    borderColor = borderColor, rng = rng,
                )
                renderTrapezoidPanel(
                    pixels, w, h,
                    topLeftX = rightSlantX0Top, topRightX = rightSlantX1,
                    botLeftX = rightSlantX0Bot, botRightX = rightSlantX1,
                    y0 = y1, y1 = y1 + midH,
                    borderColor = borderColor, rng = rng,
                )
                renderPanelArt(pixels, w, h, botBanner, rng)

                val leftGt = NormalizedPanelRect(
                    left = leftSlantX0.toFloat() / w,
                    top = y1.toFloat() / h,
                    right = max(leftSlantX1Top, leftSlantX1Bot).toFloat() / w,
                    bottom = (y1 + midH).toFloat() / h,
                )
                val rightGt = NormalizedPanelRect(
                    left = min(rightSlantX0Top, rightSlantX0Bot).toFloat() / w,
                    top = y1.toFloat() / h,
                    right = rightSlantX1.toFloat() / w,
                    bottom = (y1 + midH).toFloat() / h,
                )
                return BenchmarkPage(
                    id = "${layoutClass.name.lowercase()}_parallel_slant_$index",
                    layoutClass = layoutClass,
                    width = w,
                    height = h,
                    isRtl = false,
                    groundTruthPanels = listOf(
                        topBanner.toNormalized(w, h),
                        leftGt,
                        rightGt,
                        botBanner.toNormalized(w, h),
                    ),
                    pixels = pixels,
                )
            }
            2 -> {
                // (c) Circular / oval inset overlapping a host panel + bottom row
                val topH = (h * 0.58f).roundToInt()
                val host = PixelRect(margin, margin, w - margin, margin + topH, 2, borderColor)
                val cx = w - margin - 96
                val cy = margin + topH - 92
                val rx = 68
                val ry = 68
                val botY = margin + topH + gutter
                val midX = w / 2
                val botL = PixelRect(margin, botY, midX - gutter / 2, h - margin, 2, borderColor)
                val botR = PixelRect(midX + gutter / 2, botY, w - margin, h - margin, 2, borderColor)

                renderPanelArt(pixels, w, h, host, rng)
                renderCircularInset(pixels, w, h, cx, cy, rx, ry, gutterColor, borderColor, rng)
                renderPanelArt(pixels, w, h, botL, rng)
                renderPanelArt(pixels, w, h, botR, rng)

                val circleGt = NormalizedPanelRect(
                    left = ((cx - rx).toFloat() / w).coerceIn(0f, 1f),
                    top = ((cy - ry).toFloat() / h).coerceIn(0f, 1f),
                    right = ((cx + rx).toFloat() / w).coerceIn(0f, 1f),
                    bottom = ((cy + ry).toFloat() / h).coerceIn(0f, 1f),
                )
                return BenchmarkPage(
                    id = "${layoutClass.name.lowercase()}_circular_inset_$index",
                    layoutClass = layoutClass,
                    width = w,
                    height = h,
                    isRtl = false,
                    groundTruthPanels = listOf(
                        host.toNormalized(w, h),
                        circleGt,
                        botL.toNormalized(w, h),
                        botR.toNormalized(w, h),
                    ),
                    pixels = pixels,
                )
            }
            else -> {
                // (d) Broken borders: panel frames have 40–55% gaps and art bleeds across gaps
                val rows = 3
                val rowHeights = splitRange(h - 2 * margin - (rows - 1) * gutter, rows, rng)
                var y = margin
                for (r in 0 until rows) {
                    val cols = if (r == 1) 2 else 1
                    val colWidths = splitRange(w - 2 * margin - (cols - 1) * gutter, cols, rng)
                    var x = margin
                    for (c in 0 until cols) {
                        rects += PixelRect(
                            x0 = x,
                            y0 = y,
                            x1 = x + colWidths[c],
                            y1 = y + rowHeights[r],
                            borderThickness = 2,
                            borderColor = borderColor,
                            brokenBorder = true,
                        )
                        x += colWidths[c] + gutter
                    }
                    y += rowHeights[r] + gutter
                }
                for (rect in rects) {
                    renderPanelArt(pixels, w, h, rect, rng)
                }
                // Bleed an art burst across the broken horizontal gutter between row 0 and row 1
                val bleedY = rects[0].y1
                val bleedX = w / 3 + rng.nextInt(w / 3)
                fillRect(pixels, w, h, bleedX - 18, bleedY - 10, bleedX + 18, bleedY + gutter + 10, rgb(180, 60, 45))
            }
        }

        return BenchmarkPage(
            id = "${layoutClass.name.lowercase()}_$index",
            layoutClass = layoutClass,
            width = w,
            height = h,
            isRtl = false,
            groundTruthPanels = rects.map { it.toNormalized(w, h) },
            pixels = pixels,
        )
    }

    private fun buildNoisyAndSkewed(
        layoutClass: ComicLayoutClass,
        index: Int,
        rng: Random,
    ): BenchmarkPage {
        // Aged/off-white paper + 0.55–1.45° skew + JPEG-like 8x8 block & pixel noise + vignette
        val base = buildCleanGrid(layoutClass, index, rng, darkGutter = index % 3 == 2, isRtl = false)
        val w = base.width
        val h = base.height
        val angleDeg = (0.55 + rng.nextDouble() * 0.90) * if (index % 2 == 0) 1.0 else -1.0
        val transform = SkewTransform(
            angleRad = angleDeg * PI / 180.0,
            cx = w * 0.5,
            cy = h * 0.5,
        )
        val out = IntArray(w * h)
        val bgColor = base.pixels[0]

        val bxCount = (w + 7) / 8
        val byCount = (h + 7) / 8
        val blockDelta = IntArray(bxCount * byCount) { rng.nextInt(13) - 6 }

        for (y in 0 until h) {
            for (x in 0 until w) {
                val (sxD, syD) = transform.toSource(x.toDouble(), y.toDouble())
                val sx = sxD.roundToInt()
                val sy = syD.roundToInt()
                val src = if (sx in 0 until w && sy in 0 until h) base.pixels[sy * w + sx] else bgColor

                val edgeDist = min(min(x, w - 1 - x), min(y, h - 1 - y)).toFloat() / (min(w, h) * 0.5f)
                val vignette = (1f - (1f - edgeDist.coerceIn(0f, 1f)) * 0.14f)
                val bDelta = blockDelta[(y / 8) * bxCount + (x / 8)]
                val nR = rng.nextInt(15) - 7 + bDelta
                val nG = rng.nextInt(15) - 7 + bDelta
                val nB = rng.nextInt(15) - 7 + bDelta
                val r = (((src ushr 16) and 0xFF) * vignette + nR).roundToInt().coerceIn(0, 255)
                val g = (((src ushr 8) and 0xFF) * vignette + nG).roundToInt().coerceIn(0, 255)
                val b = ((src and 0xFF) * vignette + nB).roundToInt().coerceIn(0, 255)
                out[y * w + x] = rgb(r, g, b)
            }
        }

        val rotatedGt = base.groundTruthPanels.map { rect ->
            val corners = arrayOf(
                rect.left.toDouble() * w to rect.top.toDouble() * h,
                rect.right.toDouble() * w to rect.top.toDouble() * h,
                rect.left.toDouble() * w to rect.bottom.toDouble() * h,
                rect.right.toDouble() * w to rect.bottom.toDouble() * h,
            )
            var minX = Double.POSITIVE_INFINITY
            var minY = Double.POSITIVE_INFINITY
            var maxX = Double.NEGATIVE_INFINITY
            var maxY = Double.NEGATIVE_INFINITY
            for ((sx, sy) in corners) {
                val (rx, ry) = transform.toDest(sx, sy)
                if (rx < minX) minX = rx
                if (ry < minY) minY = ry
                if (rx > maxX) maxX = rx
                if (ry > maxY) maxY = ry
            }
            NormalizedPanelRect(
                left = (minX / w).toFloat().coerceIn(0f, 1f),
                top = (minY / h).toFloat().coerceIn(0f, 1f),
                right = (maxX / w).toFloat().coerceIn(0f, 1f),
                bottom = (maxY / h).toFloat().coerceIn(0f, 1f),
            )
        }

        return base.copy(
            id = "${layoutClass.name.lowercase()}_$index",
            layoutClass = layoutClass,
            groundTruthPanels = rotatedGt,
            pixels = out,
        )
    }

    private fun buildSplashOrSpread(
        layoutClass: ComicLayoutClass,
        index: Int,
        rng: Random,
    ): BenchmarkPage {
        val isSpread = index % 2 == 1
        val w = if (isSpread) SPREAD_W else DEFAULT_W
        val h = if (isSpread) SPREAD_H else DEFAULT_H
        val pixels = IntArray(w * h) { rgb(14, 14, 18) }

        return if (!isSpread) {
            val splash = PixelRect(0, 0, w, h, borderThickness = 0)
            renderPanelArt(pixels, w, h, splash, rng, dense = true)
            BenchmarkPage(
                id = "${layoutClass.name.lowercase()}_splash_$index",
                layoutClass = layoutClass,
                width = w,
                height = h,
                isRtl = false,
                groundTruthPanels = listOf(NormalizedPanelRect(0f, 0f, 1f, 1f)),
                pixels = pixels,
            )
        } else {
            val isRtl = index % 4 == 3
            val margin = 16
            val gutter = 12
            val spineW = 18
            val halfW = (w - 2 * margin - spineW) / 2
            val leftStart = margin
            val rightStart = margin + halfW + spineW
            val midY = h / 2

            val leftHalf = listOf(
                PixelRect(leftStart, margin, leftStart + halfW, midY - gutter / 2, 2, rgb(225, 225, 230)),
                PixelRect(leftStart, midY + gutter / 2, leftStart + halfW, h - margin, 2, rgb(225, 225, 230)),
            )
            val rightHalf = listOf(
                PixelRect(rightStart, margin, rightStart + halfW, midY - gutter / 2, 2, rgb(225, 225, 230)),
                PixelRect(rightStart, midY + gutter / 2, rightStart + halfW, h - margin, 2, rgb(225, 225, 230)),
            )
            val ordered = if (isRtl) rightHalf + leftHalf else leftHalf + rightHalf
            for (r in ordered) renderPanelArt(pixels, w, h, r, rng)
            BenchmarkPage(
                id = "${layoutClass.name.lowercase()}_spread_$index",
                layoutClass = layoutClass,
                width = w,
                height = h,
                isRtl = isRtl,
                groundTruthPanels = ordered.map { it.toNormalized(w, h) },
                pixels = pixels,
            )
        }
    }

    private fun buildMangaRtl(
        layoutClass: ComicLayoutClass,
        index: Int,
        rng: Random,
    ): BenchmarkPage {
        return if (index % 2 == 0) {
            buildCleanGrid(layoutClass, index, rng, darkGutter = false, isRtl = true)
        } else {
            buildBannerOrLShape(layoutClass, index, rng, isRtl = true)
        }
    }

    private fun buildFullBleedMultiPanel(
        layoutClass: ComicLayoutClass,
        index: Int,
        rng: Random,
    ): BenchmarkPage {
        // Multi-panel pages whose panels extend all the way to the outer page edges (0 outer margin)
        val w = DEFAULT_W
        val h = DEFAULT_H
        val darkGutter = index % 2 == 1
        val gutterColor = if (darkGutter) rgb(12, 12, 16) else pickLightPaper(rng)
        val pixels = IntArray(w * h) { gutterColor }

        val gutter = 10 + rng.nextInt(8)
        val rows = 2 + (index % 2) // 2 or 3 rows
        val rowHeights = splitRange(h - (rows - 1) * gutter, rows, rng)
        val rects = ArrayList<PixelRect>()
        var y = 0
        for (r in 0 until rows) {
            val cols = if (r == 1) 2 else 1
            val colWidths = splitRange(w - (cols - 1) * gutter, cols, rng)
            var x = 0
            for (c in 0 until cols) {
                val xEnd = if (c == cols - 1) w else x + colWidths[c]
                val yEnd = if (r == rows - 1) h else y + rowHeights[r]
                rects += PixelRect(
                    x0 = x,
                    y0 = y,
                    x1 = xEnd,
                    y1 = yEnd,
                    borderThickness = 0, // full bleed touching outer edges
                )
                x += colWidths[c] + gutter
            }
            y += rowHeights[r] + gutter
        }

        for (rect in rects) {
            renderPanelArt(pixels, w, h, rect, rng)
        }

        return BenchmarkPage(
            id = "${layoutClass.name.lowercase()}_$index",
            layoutClass = layoutClass,
            width = w,
            height = h,
            isRtl = false,
            groundTruthPanels = rects.map { it.toNormalized(w, h) },
            pixels = pixels,
        )
    }

    private fun buildTextOnlyPage(
        layoutClass: ComicLayoutClass,
        index: Int,
        rng: Random,
    ): BenchmarkPage {
        // Credits / chapter-title / prose page: should be treated as a single full-page view
        val w = DEFAULT_W
        val h = DEFAULT_H
        val darkTheme = index % 3 == 2
        val bg = if (darkTheme) rgb(18, 18, 22) else pickLightPaper(rng)
        val ink = if (darkTheme) rgb(225, 225, 232) else rgb(26, 26, 30)
        val pixels = IntArray(w * h) { bg }

        // Title block near top
        val titleY = 72 + rng.nextInt(32)
        val titleW = 180 + rng.nextInt(120)
        val titleX = (w - titleW) / 2
        fillRect(pixels, w, h, titleX, titleY, titleX + titleW, titleY + 18, ink)

        // 2-3 paragraphs of simulated text lines separated by blank space
        var y = titleY + 54
        val paragraphs = 2 + (index % 2)
        for (p in 0 until paragraphs) {
            val lines = 5 + rng.nextInt(5)
            for (line in 0 until lines) {
                if (y + 12 >= h - 48) break
                val lineLeft = 56
                val lineRight = if (line == lines - 1) w - 120 - rng.nextInt(90) else w - 56
                var x = lineLeft
                while (x < lineRight) {
                    val wordW = 14 + rng.nextInt(36)
                    fillRect(pixels, w, h, x, y, min(lineRight, x + wordW), y + 6, ink)
                    x += wordW + 7
                }
                y += 16
            }
            y += 28 // paragraph break
        }

        return BenchmarkPage(
            id = "${layoutClass.name.lowercase()}_$index",
            layoutClass = layoutClass,
            width = w,
            height = h,
            isRtl = false,
            groundTruthPanels = listOf(NormalizedPanelRect(0f, 0f, 1f, 1f)),
            pixels = pixels,
        )
    }

    // ── Art & Primitives ──────────────────────────────────────────────────────

    private fun pickLightPaper(rng: Random): Int {
        return if (rng.nextBoolean()) {
            rgb(248 + rng.nextInt(7), 248 + rng.nextInt(7), 248 + rng.nextInt(7))
        } else {
            rgb(238 + rng.nextInt(12), 232 + rng.nextInt(12), 216 + rng.nextInt(14))
        }
    }

    private fun renderPanelArt(
        pixels: IntArray,
        pageW: Int,
        pageH: Int,
        rect: PixelRect,
        rng: Random,
        dense: Boolean = false,
    ) {
        val baseR = if (rect.isDarkScene) 26 + rng.nextInt(40) else 70 + rng.nextInt(130)
        val baseG = if (rect.isDarkScene) 24 + rng.nextInt(38) else 65 + rng.nextInt(130)
        val baseB = if (rect.isDarkScene) 36 + rng.nextInt(52) else 75 + rng.nextInt(130)
        val gradR = rng.nextInt(60) - 30
        val gradG = rng.nextInt(60) - 30
        val gradB = rng.nextInt(60) - 30

        val pw = max(1, rect.x1 - rect.x0)
        val ph = max(1, rect.y1 - rect.y0)
        val skyCutY = rect.y0 + (ph * 0.42f).roundToInt()

        for (y in rect.y0.coerceIn(0, pageH - 1) until rect.y1.coerceIn(0, pageH)) {
            val ty = (y - rect.y0).toFloat() / ph
            val shift = (rect.slantPx * ty).roundToInt()
            val rowX0 = (rect.x0 + shift).coerceIn(0, pageW)
            val rowX1 = (rect.x1 + shift).coerceIn(0, pageW)
            for (x in rowX0 until rowX1) {
                val tx = (x - rowX0).toFloat() / pw
                val paperColor = rect.paperEdgeMatchColor
                if (paperColor != null && (ty < 0.35f || tx < 0.14f || tx > 0.86f)) {
                    // Paper-colored background/sky touching the panel edges (borderless challenge)
                    pixels[y * pageW + x] = paperColor
                } else if (rect.hasWhiteSky && y < skyCutY) {
                    val v = (244 + ((tx * 10f).toInt())).coerceIn(240, 255)
                    pixels[y * pageW + x] = rgb(v, v, v)
                } else {
                    val wave = (((x * 7 + y * 5) % 19) - 9)
                    val r = (baseR + gradR * ty + wave).roundToInt().coerceIn(0, 255)
                    val g = (baseG + gradG * tx + wave).roundToInt().coerceIn(0, 255)
                    val b = (baseB + gradB * (1f - ty) + wave).roundToInt().coerceIn(0, 255)
                    pixels[y * pageW + x] = rgb(r, g, b)
                }
            }
        }

        val shapeCount = if (dense) 8 else 3
        for (s in 0 until shapeCount) {
            val sx0 = rect.x0 + 8 + rng.nextInt(max(1, pw - 24))
            val sy0 = rect.y0 + 8 + rng.nextInt(max(1, ph - 24))
            val sw = 16 + rng.nextInt(max(1, pw / 3))
            val sh = 16 + rng.nextInt(max(1, ph / 3))
            val color = if (rect.isDarkScene) {
                rgb(90 + rng.nextInt(120), 60 + rng.nextInt(120), 110 + rng.nextInt(120))
            } else {
                rgb(30 + rng.nextInt(180), 30 + rng.nextInt(180), 30 + rng.nextInt(180))
            }
            fillRect(
                pixels, pageW, pageH,
                sx0, sy0,
                min(rect.x1 - 4, sx0 + sw),
                min(rect.y1 - 4, sy0 + sh),
                color,
            )
        }

        if (rng.nextBoolean() && pw >= 80 && ph >= 70) {
            val bx = rect.x0 + pw / 3 + rng.nextInt(max(1, pw / 3))
            val by = rect.y0 + ph / 4 + rng.nextInt(max(1, ph / 4))
            drawSpeechBalloon(pixels, pageW, pageH, bx, by, min(26, pw / 5), min(14, ph / 6))
        }

        drawBorder(pixels, pageW, pageH, rect)
    }

    private fun renderTrapezoidPanel(
        pixels: IntArray,
        pageW: Int,
        pageH: Int,
        topLeftX: Int,
        topRightX: Int,
        botLeftX: Int,
        botRightX: Int,
        y0: Int,
        y1: Int,
        borderColor: Int,
        rng: Random,
    ) {
        val baseR = 70 + rng.nextInt(120)
        val baseG = 65 + rng.nextInt(120)
        val baseB = 75 + rng.nextInt(120)
        val ph = max(1, y1 - y0)
        val t = 2
        for (y in y0.coerceIn(0, pageH - 1) until y1.coerceIn(0, pageH)) {
            val ty = (y - y0).toFloat() / ph
            val rx0 = (topLeftX + (botLeftX - topLeftX) * ty).roundToInt().coerceIn(0, pageW - 1)
            val rx1 = (topRightX + (botRightX - topRightX) * ty).roundToInt().coerceIn(rx0 + 1, pageW)
            val isHorizBorder = (y - y0) < t || (y1 - 1 - y) < t
            for (x in rx0 until rx1) {
                val isBorder = isHorizBorder || (x - rx0) < t || (rx1 - 1 - x) < t
                pixels[y * pageW + x] = if (isBorder) {
                    borderColor
                } else {
                    val wave = (((x * 7 + y * 5) % 19) - 9)
                    rgb(
                        (baseR + wave).coerceIn(0, 255),
                        (baseG + wave).coerceIn(0, 255),
                        (baseB + wave).coerceIn(0, 255),
                    )
                }
            }
        }
    }

    private fun renderCircularInset(
        pixels: IntArray,
        pageW: Int,
        pageH: Int,
        cx: Int,
        cy: Int,
        rx: Int,
        ry: Int,
        haloColor: Int,
        borderColor: Int,
        rng: Random,
    ) {
        val fillR = 80 + rng.nextInt(130)
        val fillG = 70 + rng.nextInt(130)
        val fillB = 90 + rng.nextInt(130)
        val y0 = (cy - ry - 8).coerceIn(0, pageH - 1)
        val y1 = (cy + ry + 8).coerceIn(0, pageH - 1)
        val x0 = (cx - rx - 8).coerceIn(0, pageW - 1)
        val x1 = (cx + rx + 8).coerceIn(0, pageW - 1)
        for (y in y0..y1) {
            val ny = (y - cy).toFloat() / max(1, ry)
            for (x in x0..x1) {
                val nx = (x - cx).toFloat() / max(1, rx)
                val d = nx * nx + ny * ny
                if (d <= 0.90f) {
                    val wave = (((x * 5 + y * 7) % 17) - 8)
                    pixels[y * pageW + x] = rgb(
                        (fillR + wave).coerceIn(0, 255),
                        (fillG + wave).coerceIn(0, 255),
                        (fillB + wave).coerceIn(0, 255),
                    )
                } else if (d <= 1.04f) {
                    pixels[y * pageW + x] = borderColor
                } else if (d <= 1.24f) {
                    pixels[y * pageW + x] = haloColor
                }
            }
        }
    }

    private fun drawBorder(pixels: IntArray, pageW: Int, pageH: Int, rect: PixelRect) {
        val t = rect.borderThickness
        if (t <= 0) return
        val ph = max(1, rect.y1 - rect.y0)
        val pw = max(1, rect.x1 - rect.x0)
        for (y in rect.y0.coerceIn(0, pageH - 1) until rect.y1.coerceIn(0, pageH)) {
            val ty = (y - rect.y0).toFloat() / ph
            val shift = (rect.slantPx * ty).roundToInt()
            val rowX0 = (rect.x0 + shift).coerceIn(0, pageW - 1)
            val rowX1 = (rect.x1 + shift).coerceIn(0, pageW)
            val isHorizBorder = (y - rect.y0) < t || (rect.y1 - 1 - y) < t
            if (isHorizBorder) {
                for (x in rowX0 until rowX1) {
                    val tx = (x - rowX0).toFloat() / pw
                    if (rect.brokenBorder && tx in 0.28f..0.72f) continue
                    pixels[y * pageW + x] = rect.borderColor
                }
            } else {
                if (rect.brokenBorder && ty in 0.30f..0.70f) continue
                for (dx in 0 until t) {
                    if (rowX0 + dx < pageW) pixels[y * pageW + rowX0 + dx] = rect.borderColor
                    if (rowX1 - 1 - dx >= 0 && rowX1 - 1 - dx < pageW) {
                        pixels[y * pageW + rowX1 - 1 - dx] = rect.borderColor
                    }
                }
            }
        }
    }

    private fun drawSpeechBalloon(
        pixels: IntArray,
        pageW: Int,
        pageH: Int,
        cx: Int,
        cy: Int,
        rx: Int,
        ry: Int,
    ) {
        val white = rgb(252, 252, 252)
        val ink = rgb(24, 24, 28)
        val y0 = (cy - ry - 2).coerceIn(0, pageH - 1)
        val y1 = (cy + ry + 2).coerceIn(0, pageH - 1)
        val x0 = (cx - rx - 2).coerceIn(0, pageW - 1)
        val x1 = (cx + rx + 2).coerceIn(0, pageW - 1)
        for (y in y0..y1) {
            val ny = (y - cy).toFloat() / max(1, ry)
            for (x in x0..x1) {
                val nx = (x - cx).toFloat() / max(1, rx)
                val d = nx * nx + ny * ny
                if (d <= 1.0f) {
                    val isText = abs(ny) < 0.45f && abs(nx) < 0.65f && ((y - cy) % 4 == 0) && ((x - cx) % 3 != 0)
                    pixels[y * pageW + x] = if (isText) ink else white
                } else if (d <= 1.20f) {
                    pixels[y * pageW + x] = ink
                }
            }
        }
    }

    private fun fillRect(
        pixels: IntArray,
        pageW: Int,
        pageH: Int,
        x0: Int,
        y0: Int,
        x1: Int,
        y1: Int,
        color: Int,
    ) {
        val cx0 = x0.coerceIn(0, pageW)
        val cy0 = y0.coerceIn(0, pageH)
        val cx1 = x1.coerceIn(0, pageW)
        val cy1 = y1.coerceIn(0, pageH)
        for (y in cy0 until cy1) {
            val row = y * pageW
            for (x in cx0 until cx1) {
                pixels[row + x] = color
            }
        }
    }

    private fun splitRange(total: Int, count: Int, rng: Random): IntArray {
        val weights = DoubleArray(count) { 0.65 + rng.nextDouble() * 0.70 }
        val sum = weights.sum()
        val out = IntArray(count)
        var used = 0
        for (i in 0 until count - 1) {
            val v = max(48, ((weights[i] / sum) * total).roundToInt())
            out[i] = v
            used += v
        }
        out[count - 1] = max(48, total - used)
        return out
    }

    private fun rgb(r: Int, g: Int, b: Int): Int =
        (0xFF shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)
}
