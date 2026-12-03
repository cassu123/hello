package org.hello.reader.feature.reader.panels

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import org.hello.reader.feature.reader.ComicPanelDetector

/** Axis-aligned rectangle in the downsampled analysis grid (`[0..gw] x [0..gh]`). */
internal data class GridRegion(
    val x0: Int,
    val y0: Int,
    val x1: Int,
    val y1: Int,
) {
    val width: Int get() = x1 - x0
    val height: Int get() = y1 - y0
    val area: Int get() = width * height
}

/** Dominant gutter/background color estimated from outer margins or interior low-variance strips. */
internal data class GutterColor(
    val r: Int,
    val g: Int,
    val b: Int,
    val borderCoverage: Float,
    val isDark: Boolean,
)

/**
 * Shared Part B1 feature representation for one comic page, computed once on a compact
 * `<= 240 x 360` analysis grid and consumed by all Part B2 candidate generators.
 */
internal class PanelPageFeatures(
    val srcWidth: Int,
    val srcHeight: Int,
    val gw: Int,
    val gh: Int,
    val rgbGrid: IntArray,
    val lumaGrid: IntArray,
    val cellContrast: IntArray,
    val gutterColor: GutterColor?,
    val gutterTolerance: Int,
    val isGutter: BooleanArray,
    val horizEdge: IntArray,
    val vertEdge: IntArray,
    val edgeMag: IntArray,
    val fgMask: BooleanArray,
    val activeRegion: GridRegion?,
)

/**
 * Part B1 feature extractor: area-average + max-pool contrast downsampling, interior-aware
 * adaptive gutter mask, 3x3 Sobel edge maps, and prose/splash pre-guards.
 */
internal object PanelFeatureExtractor {

    const val MAX_GRID_WIDTH = 240
    const val MAX_GRID_HEIGHT = 360
    private const val BASE_GUTTER_TOLERANCE = 30
    private const val MAX_GUTTER_TOLERANCE = 54
    private const val THIN_BORDER_CONTRAST_THRESHOLD = 110
    private const val STRONG_EDGE_THRESHOLD = 95

    fun extract(
        width: Int,
        height: Int,
        pixelRgbAt: (x: Int, y: Int) -> Int,
    ): PanelPageFeatures {
        val scale = min(
            1f,
            min(MAX_GRID_WIDTH.toFloat() / width.toFloat(), MAX_GRID_HEIGHT.toFloat() / height.toFloat()),
        )
        val gw = (width * scale).roundToInt().coerceIn(16, MAX_GRID_WIDTH)
        val gh = (height * scale).roundToInt().coerceIn(16, MAX_GRID_HEIGHT)

        val size = gw * gh
        val rgbGrid = IntArray(size)
        val lumaGrid = IntArray(size)
        val cellContrast = IntArray(size)

        // Probe alpha channel across a 5x5 grid so transparent gutters with opaque interior art are always detected.
        val hasAlpha = hasNonZeroAlpha(width, height, pixelRgbAt)

        // Single-pass box-filter area average (suppresses JPEG/halftone noise) + max-pool
        // luma range (preserves 1–2 px panel borders that point sampling drops).
        for (gy in 0 until gh) {
            val sy0 = (gy * height) / gh
            val sy1 = (((gy + 1) * height) / gh).coerceAtLeast(sy0 + 1).coerceAtMost(height)
            val rowOff = gy * gw
            for (gx in 0 until gw) {
                val sx0 = (gx * width) / gw
                val sx1 = (((gx + 1) * width) / gw).coerceAtLeast(sx0 + 1).coerceAtMost(width)

                var sumR = 0
                var sumG = 0
                var sumB = 0
                var minL = 255
                var maxL = 0
                var count = 0
                for (sy in sy0 until sy1) {
                    for (sx in sx0 until sx1) {
                        var px = pixelRgbAt(sx, sy)
                        if (hasAlpha) px = ComicPanelDetector.compositeOverWhite(px)
                        val r = (px ushr 16) and 0xFF
                        val g = (px ushr 8) and 0xFF
                        val b = px and 0xFF
                        sumR += r
                        sumG += g
                        sumB += b
                        val luma = (r * 77 + g * 150 + b * 29) ushr 8
                        if (luma < minL) minL = luma
                        if (luma > maxL) maxL = luma
                        count++
                    }
                }
                val rAvg = sumR / count
                val gAvg = sumG / count
                val bAvg = sumB / count
                val idx = rowOff + gx
                rgbGrid[idx] = (0xFF shl 24) or (rAvg shl 16) or (gAvg shl 8) or bAvg
                lumaGrid[idx] = (rAvg * 77 + gAvg * 150 + bAvg * 29) ushr 8
                cellContrast[idx] = maxL - minL
            }
        }

        // 3x3 Sobel edge gradients on lumaGrid, fused with max-pooled cellContrast.
        val horizEdge = IntArray(size)
        val vertEdge = IntArray(size)
        val edgeMag = IntArray(size)
        for (y in 1 until gh - 1) {
            val prev = (y - 1) * gw
            val cur = y * gw
            val next = (y + 1) * gw
            for (x in 1 until gw - 1) {
                val tl = lumaGrid[prev + x - 1]
                val tc = lumaGrid[prev + x]
                val tr = lumaGrid[prev + x + 1]
                val ml = lumaGrid[cur + x - 1]
                val mr = lumaGrid[cur + x + 1]
                val bl = lumaGrid[next + x - 1]
                val bc = lumaGrid[next + x]
                val br = lumaGrid[next + x + 1]

                val gxVal = abs(-tl + tr - 2 * ml + 2 * mr - bl + br) / 2
                val gyVal = abs(-tl - 2 * tc - tr + bl + 2 * bc + br) / 2
                val idx = cur + x
                val contrastBoost = cellContrast[idx]
                vertEdge[idx] = max(gxVal, if (gxVal >= gyVal) contrastBoost else 0)
                horizEdge[idx] = max(gyVal, if (gyVal >= gxVal) contrastBoost else 0)
                edgeMag[idx] = max(gxVal + gyVal, contrastBoost * 2)
            }
        }

        val gutterColor = estimateGutterColor(rgbGrid, lumaGrid, gw, gh)
        val gutterTol = if (gutterColor != null) {
            estimateAdaptiveTolerance(rgbGrid, gw, gh, gutterColor)
        } else {
            BASE_GUTTER_TOLERANCE
        }

        val isGutter = BooleanArray(size)
        val fgMask = BooleanArray(size)
        if (gutterColor != null) {
            for (i in 0 until size) {
                val colorMatch = matchesGutter(rgbGrid[i], gutterColor, gutterTol)
                // Preserve 1-2 px high-contrast panel borders that were averaged into a gutter-ish cell.
                val thinBorderHit = cellContrast[i] >= THIN_BORDER_CONTRAST_THRESHOLD
                val g = colorMatch && !thinBorderHit
                isGutter[i] = g
                fgMask[i] = !g || edgeMag[i] >= STRONG_EDGE_THRESHOLD
            }
        } else {
            fgMask.fill(true)
        }

        val activeRegion = if (gutterColor != null) {
            trimOuterMargins(isGutter, gw, gh)
        } else {
            GridRegion(0, 0, gw, gh)
        }

        return PanelPageFeatures(
            srcWidth = width,
            srcHeight = height,
            gw = gw,
            gh = gh,
            rgbGrid = rgbGrid,
            lumaGrid = lumaGrid,
            cellContrast = cellContrast,
            gutterColor = gutterColor,
            gutterTolerance = gutterTol,
            isGutter = isGutter,
            horizEdge = horizEdge,
            vertEdge = vertEdge,
            edgeMag = edgeMag,
            fgMask = fgMask,
            activeRegion = activeRegion,
        )
    }

    /**
     * Detects prose / credits / chapter-title pages (`TEXT_ONLY_PAGE`):
     * thin uniform horizontal ink bands separated by blank paper gaps, with low total foreground
     * fill and no tall solid graphic panel blocks.
     */
    fun isProseTextPage(features: PanelPageFeatures): Boolean {
        val active = features.activeRegion ?: return false
        val gw = features.gw
        val gh = features.gh
        val isGutter = features.isGutter

        // Count total non-gutter fraction in active region. Prose pages are mostly paper (< 28% ink).
        var fgCount = 0
        val activeCells = active.area.coerceAtLeast(1)
        for (y in active.y0 until active.y1) {
            val off = y * gw
            for (x in active.x0 until active.x1) {
                if (!isGutter[off + x]) fgCount++
            }
        }
        val fgFraction = fgCount.toFloat() / activeCells.toFloat()
        if (fgFraction > 0.35f || fgFraction < 0.008f) return false

        // Measure contiguous non-empty horizontal bands (text lines vs tall comic panels).
        val minRowFg = (active.width * 0.03f).roundToInt().coerceAtLeast(2)
        var thinLineBands = 0
        var mediumHeaderBands = 0
        var tallBands = 0
        val maxThinLineH = (gh * 0.055f).roundToInt().coerceAtLeast(5)
        val maxHeaderH = (gh * 0.14f).roundToInt().coerceAtLeast(12)
        var y = active.y0
        while (y < active.y1) {
            val off = y * gw
            var rowFg = 0
            for (x in active.x0 until active.x1) if (!isGutter[off + x]) rowFg++
            if (rowFg < minRowFg) {
                y++
                continue
            }
            val start = y
            var bandFg = 0
            while (y < active.y1) {
                val o2 = y * gw
                var c2 = 0
                for (x in active.x0 until active.x1) if (!isGutter[o2 + x]) c2++
                if (c2 < minRowFg) break
                bandFg += c2
                y++
            }
            val bandH = y - start
            val bandDensity = bandFg.toFloat() / (bandH * active.width).coerceAtLeast(1).toFloat()
            when {
                bandH <= maxThinLineH -> thinLineBands++
                bandH <= maxHeaderH && bandDensity < 0.58f -> mediumHeaderBands++
                bandDensity < 0.38f -> mediumHeaderBands++ // merged low-density paragraph lines
                else -> tallBands++
            }
        }

        // Prose / credits page: multiple thin text lines (or low-density paragraphs) and zero tall graphic panels.
        return (thinLineBands >= 5 || (thinLineBands >= 3 && mediumHeaderBands >= 2)) && tallBands == 0
    }

    /**
     * Detects single full-bleed splash pages where non-gutter foreground covers > 82% of the page
     * (with no outer margin) and there are no strong interior gutter valleys.
     */
    fun isSingleFullBleedSplash(features: PanelPageFeatures): Boolean {
        val gw = features.gw
        val gh = features.gh
        // Wide stitched spreads should never be collapsed as a single portrait splash.
        if (features.srcWidth > features.srcHeight * 1.25f) return false
        val gutter = features.gutterColor ?: return true
        if (gutter.borderCoverage >= 0.25f) return false
        val isGutter = features.isGutter

        var nonGutter = 0
        for (g in isGutter) if (!g) nonGutter++
        val fgFrac = nonGutter.toFloat() / isGutter.size.toFloat()
        if (fgFrac < 0.72f) return false

        // Check if any interior row or column has a clean gutter valley (<= 10% non-gutter).
        val yMargin = (gh * 0.12f).roundToInt()
        for (y in yMargin until gh - yMargin) {
            val off = y * gw
            var fg = 0
            for (x in 0 until gw) if (!isGutter[off + x]) fg++
            if (fg <= gw * 0.10f) return false
        }
        val xMargin = (gw * 0.12f).roundToInt()
        for (x in xMargin until gw - xMargin) {
            var fg = 0
            for (y in 0 until gh) if (!isGutter[y * gw + x]) fg++
            if (fg <= gh * 0.10f) return false
        }
        return true
    }

    private fun hasNonZeroAlpha(width: Int, height: Int, pixelRgbAt: (Int, Int) -> Int): Boolean {
        for (iy in 0 until 5) {
            val y = ((iy * (height - 1)) / 4).coerceIn(0, height - 1)
            for (ix in 0 until 5) {
                val x = ((ix * (width - 1)) / 4).coerceIn(0, width - 1)
                if ((pixelRgbAt(x, y) ushr 24) != 0) return true
            }
        }
        return false
    }

    private fun estimateGutterColor(
        grid: IntArray,
        lumaGrid: IntArray,
        gw: Int,
        gh: Int,
    ): GutterColor? {
        // 1) Outer perimeter ring (same core idea as v1).
        val bucketCounts = IntArray(4096)
        val borderSamples = IntArray((gw * 4 + gh * 4).coerceAtLeast(16))
        var sampleCount = 0

        fun addSample(x: Int, y: Int) {
            if (sampleCount >= borderSamples.size) return
            val rgb = grid[y * gw + x]
            borderSamples[sampleCount++] = rgb
            bucketCounts[quantize12Bit(rgb)]++
        }

        val yRows = intArrayOf(0, 1.coerceAtMost(gh - 1), (gh - 2).coerceAtLeast(0), gh - 1)
        for (y in yRows) for (x in 0 until gw) addSample(x, y)
        val xCols = intArrayOf(0, 1.coerceAtMost(gw - 1), (gw - 2).coerceAtLeast(0), gw - 1)
        for (x in xCols) for (y in 2 until (gh - 2)) addSample(x, y)

        if (sampleCount > 0) {
            var bestKey = 0
            var bestCount = -1
            for (k in bucketCounts.indices) {
                if (bucketCounts[k] > bestCount) {
                    bestCount = bucketCounts[k]
                    bestKey = k
                }
            }
            val targetBr = (bestKey ushr 8) and 0xF
            val targetBg = (bestKey ushr 4) and 0xF
            val targetBb = bestKey and 0xF
            var sumR = 0L
            var sumG = 0L
            var sumB = 0L
            var matched = 0
            for (i in 0 until sampleCount) {
                val rgb = borderSamples[i]
                val r = (rgb ushr 16) and 0xFF
                val g = (rgb ushr 8) and 0xFF
                val b = rgb and 0xFF
                if (abs((r ushr 4) - targetBr) <= 1 &&
                    abs((g ushr 4) - targetBg) <= 1 &&
                    abs((b ushr 4) - targetBb) <= 1
                ) {
                    sumR += r
                    sumG += g
                    sumB += b
                    matched++
                }
            }
            val coverage = matched.toFloat() / sampleCount.toFloat()
            val r = if (matched > 0) (sumR / matched).toInt() else 0
            val g = if (matched > 0) (sumG / matched).toInt() else 0
            val b = if (matched > 0) (sumB / matched).toInt() else 0
            val chroma = max(r, max(g, b)) - min(r, min(g, b))
            val luma = (r * 77 + g * 150 + b * 29) ushr 8
            val isNeutralPaperOrBlack = chroma <= 36 && (luma >= 195 || luma <= 48)
            // Neutral white/cream/black margins are accepted at >= 25% perimeter coverage (matches v1
            // on pages with partial bleed), while colored perimeter art requires >= 88% so colorful
            // full-bleed splashes and banner art are never mistaken for page gutters.
            val requiredCoverage = if (isNeutralPaperOrBlack) 0.25f else 0.88f
            if (matched > 0 && coverage >= requiredCoverage) {
                return GutterColor(r = r, g = g, b = b, borderCoverage = coverage, isDark = luma < 80)
            }
        }

        // 2) Full-bleed fallback: histogram of interior low-variance horizontal/vertical strips.
        // Finds true white, cream, or black interior gutters even when outer border coverage is 0.
        val interiorBuckets = IntArray(4096)
        var interiorTotal = 0
        for (y in 2 until gh - 2) {
            val off = y * gw
            var uniformRun = 0
            for (x in 1 until gw - 1) {
                val diff = abs(lumaGrid[off + x] - lumaGrid[off + x - 1])
                if (diff <= 6) {
                    uniformRun++
                } else {
                    uniformRun = 0
                }
                if (uniformRun >= 12) {
                    val rgb = grid[off + x]
                    val r = (rgb ushr 16) and 0xFF
                    val g = (rgb ushr 8) and 0xFF
                    val b = rgb and 0xFF
                    // Prefer near-neutral gutter tones (low saturation, very light or very dark).
                    val chroma = max(r, max(g, b)) - min(r, min(g, b))
                    val luma = lumaGrid[off + x]
                    if (chroma <= 36 && (luma >= 200 || luma <= 42)) {
                        interiorBuckets[quantize12Bit(rgb)]++
                        interiorTotal++
                    }
                }
            }
        }

        if (interiorTotal >= gw) {
            var bestKey = 0
            var bestCount = 0
            for (k in interiorBuckets.indices) {
                if (interiorBuckets[k] > bestCount) {
                    bestCount = interiorBuckets[k]
                    bestKey = k
                }
            }
            if (bestCount >= gw / 2) {
                val r = (((bestKey ushr 8) and 0xF) shl 4) + 8
                val g = (((bestKey ushr 4) and 0xF) shl 4) + 8
                val b = ((bestKey and 0xF) shl 4) + 8
                val luma = (r * 77 + g * 150 + b * 29) ushr 8
                return GutterColor(
                    r = r.coerceIn(0, 255),
                    g = g.coerceIn(0, 255),
                    b = b.coerceIn(0, 255),
                    borderCoverage = 0f,
                    isDark = luma < 80,
                )
            }
        }

        // 3) Final fallback: dominant near-white or near-black pixels.
        var nearWhite = 0
        var nearBlack = 0
        for (rgb in grid) {
            val r = (rgb ushr 16) and 0xFF
            val g = (rgb ushr 8) and 0xFF
            val b = rgb and 0xFF
            if (r >= 225 && g >= 225 && b >= 225) nearWhite++
            else if (r <= 30 && g <= 30 && b <= 30) nearBlack++
        }
        val total = grid.size.toFloat()
        return when {
            nearWhite / total >= 0.03f && nearWhite >= nearBlack ->
                GutterColor(250, 250, 250, 0f, isDark = false)
            nearBlack / total >= 0.03f ->
                GutterColor(8, 8, 8, 0f, isDark = true)
            else -> null
        }
    }

    private fun estimateAdaptiveTolerance(
        grid: IntArray,
        gw: Int,
        gh: Int,
        gutter: GutterColor,
    ): Int {
        // Only estimate scan noise on the outer perimeter when the perimeter actually IS a gutter.
        if (gutter.borderCoverage < 0.25f) return BASE_GUTTER_TOLERANCE
        // Sample gutter-like pixels on outer 4 rows/cols to measure scan noise / vignette spread.
        var diffSum = 0L
        var count = 0
        val step = max(1, gw / 48)
        for (y in intArrayOf(1, 2, (gh - 3).coerceAtLeast(0), (gh - 2).coerceAtLeast(0))) {
            val off = y * gw
            var x = 0
            while (x < gw) {
                val rgb = grid[off + x]
                val dr = abs(((rgb ushr 16) and 0xFF) - gutter.r)
                val dg = abs(((rgb ushr 8) and 0xFF) - gutter.g)
                val db = abs((rgb and 0xFF) - gutter.b)
                val d = max(dr, max(dg, db))
                if (d <= MAX_GUTTER_TOLERANCE) {
                    diffSum += d
                    count++
                }
                x += step
            }
        }
        if (count < 8) return BASE_GUTTER_TOLERANCE
        val meanNoise = (diffSum / count).toInt()
        // Also detect vignette darkening on noisy/scanned light pages: outer perimeter is darker than
        // bright interior paper. Require meanNoise >= 2 so clean digital cream-paper pages with bright
        // white skies inside panels are never misclassified as vignetted scans.
        var vignetteBoost = 0
        if (meanNoise >= 2 && !gutter.isDark && gutter.r in 175..248) {
            val midY = gh / 2
            val off = midY * gw
            var maxCenterLuma = 0
            var x = gw / 4
            while (x < (gw * 3) / 4) {
                val rgb = grid[off + x]
                val r = (rgb ushr 16) and 0xFF
                val g = (rgb ushr 8) and 0xFF
                val b = rgb and 0xFF
                val chroma = max(r, max(g, b)) - min(r, min(g, b))
                if (chroma <= 24) {
                    val l = (r * 77 + g * 150 + b * 29) ushr 8
                    if (l > maxCenterLuma) maxCenterLuma = l
                }
                x += 4
            }
            val gutterLuma = (gutter.r * 77 + gutter.g * 150 + gutter.b * 29) ushr 8
            if (maxCenterLuma > gutterLuma + 14) {
                vignetteBoost = (maxCenterLuma - gutterLuma).coerceAtMost(24)
            }
        }
        // Clean digital pages have meanNoise 0..1 after 2x2 area averaging; noisy/vignetted scans
        // have meanNoise >= 3 (after averaging reduces raw pixel noise by ~2x).
        val noiseBoost = max(0, meanNoise - 2) * 3
        return (BASE_GUTTER_TOLERANCE + noiseBoost + vignetteBoost)
            .coerceIn(BASE_GUTTER_TOLERANCE, MAX_GUTTER_TOLERANCE)
    }

    private fun quantize12Bit(rgb: Int): Int {
        val r = (rgb ushr 20) and 0xF
        val g = (rgb ushr 12) and 0xF
        val b = (rgb ushr 4) and 0xF
        return (r shl 8) or (g shl 4) or b
    }

    private fun matchesGutter(rgb: Int, gutter: GutterColor, tol: Int): Boolean {
        val r = (rgb ushr 16) and 0xFF
        val g = (rgb ushr 8) and 0xFF
        val b = rgb and 0xFF
        return abs(r - gutter.r) <= tol &&
            abs(g - gutter.g) <= tol &&
            abs(b - gutter.b) <= tol
    }

    private fun trimOuterMargins(isGutter: BooleanArray, gw: Int, gh: Int): GridRegion? {
        val rowThreshold = (gw * 0.015f).roundToInt().coerceAtLeast(2)
        val colThreshold = (gh * 0.015f).roundToInt().coerceAtLeast(2)

        var top = 0
        while (top < gh) {
            var count = 0
            val off = top * gw
            for (x in 0 until gw) if (!isGutter[off + x]) count++
            if (count >= rowThreshold) break
            top++
        }
        var bottom = gh
        while (bottom > top) {
            var count = 0
            val off = (bottom - 1) * gw
            for (x in 0 until gw) if (!isGutter[off + x]) count++
            if (count >= rowThreshold) break
            bottom--
        }
        if (bottom - top < 8) return null

        var left = 0
        while (left < gw) {
            var count = 0
            for (y in top until bottom) if (!isGutter[y * gw + left]) count++
            if (count >= colThreshold) break
            left++
        }
        var right = gw
        while (right > left) {
            var count = 0
            for (y in top until bottom) if (!isGutter[y * gw + right - 1]) count++
            if (count >= colThreshold) break
            right--
        }
        if (right - left < 8) return null
        return GridRegion(left, top, right, bottom)
    }
}
