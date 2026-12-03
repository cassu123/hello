package org.hello.reader.feature.reader.panelbench

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import org.hello.reader.feature.reader.NormalizedPanelRect

/**
 * High-level comic layout classes measured independently by the Part E benchmark gate.
 * Each class represents a general class of comic art, never a single book.
 */
enum class ComicLayoutClass {
    CLEAN_GRID_LIGHT,
    CLEAN_GRID_DARK,
    BANNER_AND_ASYMMETRIC,
    DARK_ART_ON_DARK_GUTTER,
    BALLOON_CROSSING_GUTTER,
    FRAMED_WHITE_SKY,
    STAGGERED_AND_INSET,
    BORDERLESS_AND_SLANTED,
    NOISY_AND_SKEWED,
    SPLASH_AND_SPREAD,
    MANGA_RTL,
    FULL_BLEED_MULTI_PANEL,
    TEXT_ONLY_PAGE,
}

/** Explicit safe fallback emitted when a detector is not confident enough to zoom to panels. */
enum class FallbackKind {
    FULL_PAGE,
    ROW_BANDS,
    SPREAD_HALVES,
}

/** A single benchmark page (synthetic or real) with known ground-truth panels in reading order. */
data class BenchmarkPage(
    val id: String,
    val layoutClass: ComicLayoutClass,
    val width: Int,
    val height: Int,
    val isRtl: Boolean,
    val groundTruthPanels: List<NormalizedPanelRect>,
    val pixels: IntArray,
) {
    fun pixelRgbAt(x: Int, y: Int): Int = pixels[y * width + x]
}

/**
 * Output of a panel detector for one page.
 *
 * - [confidence] is nullable so v1 (which does not emit confidence) records `null` (reported as `n/a`)
 *   while v2 can supply a calibrated `[0, 1]` score for calibration metrics.
 * - [fallback] distinguishes a deliberate safe fallback (e.g. [FallbackKind.FULL_PAGE]) from a
 *   confident wrong zoom, which is penalized separately via [PageMetrics.wrongZoom].
 */
data class DetectionResult(
    val panels: List<NormalizedPanelRect>,
    val confidence: Float? = null,
    val fallback: FallbackKind? = null,
)

/**
 * Per-page evaluation metrics produced by [PanelMetrics.evaluatePage].
 *
 * Note on [f1At75]: `ComicPanelDetector` applies a 1.5% `PANEL_BREATHING_MARGIN` around detected
 * panels so borders and lettering aren't clipped. On small panels, that intentional margin can
 * depress IoU below 0.75 even when framing is ideal — do not tighten the breathing margin just
 * to raise `f1At75`.
 */
data class PageMetrics(
    val pageId: String,
    val layoutClass: ComicLayoutClass,
    val groundTruthCount: Int,
    val detectedCount: Int,
    val recallAt50: Float,
    val precisionAt50: Float,
    val f1At50: Float,
    val recallAt75: Float,
    val precisionAt75: Float,
    val f1At75: Float,
    val readingOrderAccuracy: Float,
    val areaCoverage: Float,
    val overSplits: Int,
    val underSplits: Int,
    val isFallback: Boolean,
    val wrongZoom: Boolean,
    val confidence: Float?,
    val elapsedMs: Double,
)

/** Aggregated metrics for one [ComicLayoutClass] or an entire benchmark suite. */
data class AggregateMetrics(
    val pageCount: Int,
    val recallAt50: Float,
    val precisionAt50: Float,
    val f1At50: Float,
    val recallAt75: Float,
    val precisionAt75: Float,
    val f1At75: Float,
    val readingOrderAccuracy: Float,
    val areaCoverage: Float,
    val totalOverSplits: Int,
    val totalUnderSplits: Int,
    val fallbackRate: Float,
    val wrongZoomRate: Float,
    val meanConfidenceOnGoodPages: Float?,
    val meanConfidenceOnBadPages: Float?,
    val meanElapsedMs: Double,
    val p95ElapsedMs: Double,
)

object PanelMetrics {

    private const val COVERAGE_GRID_W = 100
    private const val COVERAGE_GRID_H = 150
    private const val GOOD_PAGE_F1_THRESHOLD = 0.75f
    private const val WRONG_ZOOM_COVERAGE_THRESHOLD = 0.95f

    /** Intersection-over-Union of two normalized rectangles in `[0, 1]`. */
    fun iou(a: NormalizedPanelRect, b: NormalizedPanelRect): Float {
        val ix0 = max(a.left, b.left)
        val iy0 = max(a.top, b.top)
        val ix1 = min(a.right, b.right)
        val iy1 = min(a.bottom, b.bottom)
        val iw = (ix1 - ix0).coerceAtLeast(0f)
        val ih = (iy1 - iy0).coerceAtLeast(0f)
        val inter = iw * ih
        if (inter <= 0f) return 0f
        val areaA = (a.right - a.left).coerceAtLeast(0f) * (a.bottom - a.top).coerceAtLeast(0f)
        val areaB = (b.right - b.left).coerceAtLeast(0f) * (b.bottom - b.top).coerceAtLeast(0f)
        val union = areaA + areaB - inter
        return if (union <= 0f) 0f else (inter / union).coerceIn(0f, 1f)
    }

    /**
     * Greedy 1-to-1 best-IoU matching between [groundTruth] and [detected] panels at [iouThreshold].
     * Returns pairs of `(groundTruthIndex, detectedIndex)` sorted by `groundTruthIndex`.
     */
    fun matchPanels(
        groundTruth: List<NormalizedPanelRect>,
        detected: List<NormalizedPanelRect>,
        iouThreshold: Float,
        iouFn: (NormalizedPanelRect, NormalizedPanelRect) -> Float = ::iou,
    ): List<Pair<Int, Int>> {
        if (groundTruth.isEmpty() || detected.isEmpty()) return emptyList()

        data class PairScore(val gtIdx: Int, val detIdx: Int, val score: Float)

        val candidates = ArrayList<PairScore>()
        for (g in groundTruth.indices) {
            for (d in detected.indices) {
                val score = iouFn(groundTruth[g], detected[d])
                if (score >= iouThreshold) {
                    candidates += PairScore(g, d, score)
                }
            }
        }
        candidates.sortByDescending { it.score }

        val usedGt = BooleanArray(groundTruth.size)
        val usedDet = BooleanArray(detected.size)
        val matches = ArrayList<Pair<Int, Int>>()
        for (c in candidates) {
            if (!usedGt[c.gtIdx] && !usedDet[c.detIdx]) {
                usedGt[c.gtIdx] = true
                usedDet[c.detIdx] = true
                matches += c.gtIdx to c.detIdx
            }
        }
        matches.sortBy { it.first }
        return matches
    }

    /**
     * Pairwise Kendall-style reading-order accuracy across matched panels.
     *
     * For every pair of matched ground-truth panels `(g1, d1)` and `(g2, d2)` with `g1 < g2`,
     * the pair is ordered correctly iff `d1 < d2`.
     *
     * When fewer than 2 panels match:
     * - Returns `1.0f` if `groundTruthCount <= 1` and at least 1 panel matched.
     * - Returns `0.0f` if `groundTruthCount >= 2` (failed to recover order of a multi-panel page).
     */
    fun readingOrderAccuracy(
        matches: List<Pair<Int, Int>>,
        groundTruthCount: Int,
    ): Float {
        if (groundTruthCount <= 1) {
            return if (matches.isNotEmpty()) 1f else 0f
        }
        if (matches.size < 2) return 0f

        var totalPairs = 0
        var orderedPairs = 0
        for (i in 0 until matches.size) {
            for (j in i + 1 until matches.size) {
                totalPairs++
                if (matches[i].second < matches[j].second) {
                    orderedPairs++
                }
            }
        }
        return if (totalPairs == 0) 0f else orderedPairs.toFloat() / totalPairs.toFloat()
    }

    /**
     * Fraction of the union of [groundTruth] panel area that is covered by the union of [detected]
     * panels, computed on a deterministic discrete grid so overlapping boxes are never double-counted.
     */
    fun areaCoverage(
        groundTruth: List<NormalizedPanelRect>,
        detected: List<NormalizedPanelRect>,
    ): Float {
        if (groundTruth.isEmpty()) return 1f
        if (detected.isEmpty()) return 0f

        var gtCells = 0
        var coveredCells = 0
        for (gy in 0 until COVERAGE_GRID_H) {
            val cy = (gy + 0.5f) / COVERAGE_GRID_H
            for (gx in 0 until COVERAGE_GRID_W) {
                val cx = (gx + 0.5f) / COVERAGE_GRID_W
                val inGt = groundTruth.any { cx >= it.left && cx <= it.right && cy >= it.top && cy <= it.bottom }
                if (inGt) {
                    gtCells++
                    val inDet = detected.any { cx >= it.left && cx <= it.right && cy >= it.top && cy <= it.bottom }
                    if (inDet) coveredCells++
                }
            }
        }
        return if (gtCells == 0) 1f else coveredCells.toFloat() / gtCells.toFloat()
    }

    private fun f1(precision: Float, recall: Float): Float =
        if (precision + recall <= 0f) 0f else (2f * precision * recall) / (precision + recall)

    /**
     * Counts over-splits (a single ground-truth panel cut into 2+ detected panels whose areas lie
     * predominantly inside it) and under-splits (a single detected panel swallowing 2+ ground-truth
     * panels whose areas lie predominantly inside it).
     */
    fun countSplits(
        groundTruth: List<NormalizedPanelRect>,
        detected: List<NormalizedPanelRect>,
    ): Pair<Int, Int> {
        var overSplits = 0
        for (gt in groundTruth) {
            var insideCount = 0
            for (det in detected) {
                if (fractionInside(inner = det, outer = gt) >= 0.55f) {
                    insideCount++
                }
            }
            if (insideCount >= 2) overSplits += (insideCount - 1)
        }

        var underSplits = 0
        for (det in detected) {
            var swallowedCount = 0
            for (gt in groundTruth) {
                if (fractionInside(inner = gt, outer = det) >= 0.55f) {
                    swallowedCount++
                }
            }
            if (swallowedCount >= 2) underSplits += (swallowedCount - 1)
        }
        return overSplits to underSplits
    }

    private fun fractionInside(inner: NormalizedPanelRect, outer: NormalizedPanelRect): Float {
        val innerArea = (inner.right - inner.left).coerceAtLeast(0f) *
            (inner.bottom - inner.top).coerceAtLeast(0f)
        if (innerArea <= 0f) return 0f
        val iw = (min(inner.right, outer.right) - max(inner.left, outer.left)).coerceAtLeast(0f)
        val ih = (min(inner.bottom, outer.bottom) - max(inner.top, outer.top)).coerceAtLeast(0f)
        return ((iw * ih) / innerArea).coerceIn(0f, 1f)
    }

    fun evaluatePage(
        page: BenchmarkPage,
        result: DetectionResult,
        elapsedMs: Double,
        iouFn: (NormalizedPanelRect, NormalizedPanelRect) -> Float = ::iou,
        orderFn: (List<Pair<Int, Int>>, Int) -> Float = ::readingOrderAccuracy,
    ): PageMetrics {
        val gt = page.groundTruthPanels
        val det = result.panels

        val matches50 = matchPanels(gt, det, iouThreshold = 0.50f, iouFn = iouFn)
        val matches75 = matchPanels(gt, det, iouThreshold = 0.75f, iouFn = iouFn)

        val recall50 = if (gt.isEmpty()) 1f else matches50.size.toFloat() / gt.size.toFloat()
        val precision50 = if (det.isEmpty()) 0f else matches50.size.toFloat() / det.size.toFloat()
        val f150 = f1(precision50, recall50)

        val recall75 = if (gt.isEmpty()) 1f else matches75.size.toFloat() / gt.size.toFloat()
        val precision75 = if (det.isEmpty()) 0f else matches75.size.toFloat() / det.size.toFloat()
        val f175 = f1(precision75, recall75)

        val orderAcc = orderFn(matches50, gt.size)
        val coverage = areaCoverage(gt, det)
        val (overSplits, underSplits) = countSplits(gt, det)
        val isFallback = result.fallback != null
        val wrongZoom = !isFallback && (f150 < GOOD_PAGE_F1_THRESHOLD || coverage < WRONG_ZOOM_COVERAGE_THRESHOLD)

        return PageMetrics(
            pageId = page.id,
            layoutClass = page.layoutClass,
            groundTruthCount = gt.size,
            detectedCount = det.size,
            recallAt50 = recall50,
            precisionAt50 = precision50,
            f1At50 = f150,
            recallAt75 = recall75,
            precisionAt75 = precision75,
            f1At75 = f175,
            readingOrderAccuracy = orderAcc,
            areaCoverage = coverage,
            overSplits = overSplits,
            underSplits = underSplits,
            isFallback = isFallback,
            wrongZoom = wrongZoom,
            confidence = result.confidence,
            elapsedMs = elapsedMs,
        )
    }

    fun aggregate(pages: List<PageMetrics>): AggregateMetrics {
        if (pages.isEmpty()) {
            return AggregateMetrics(
                pageCount = 0,
                recallAt50 = 0f,
                precisionAt50 = 0f,
                f1At50 = 0f,
                recallAt75 = 0f,
                precisionAt75 = 0f,
                f1At75 = 0f,
                readingOrderAccuracy = 0f,
                areaCoverage = 0f,
                totalOverSplits = 0,
                totalUnderSplits = 0,
                fallbackRate = 0f,
                wrongZoomRate = 0f,
                meanConfidenceOnGoodPages = null,
                meanConfidenceOnBadPages = null,
                meanElapsedMs = 0.0,
                p95ElapsedMs = 0.0,
            )
        }
        val n = pages.size.toFloat()
        val goodConfs = pages.filter { it.f1At50 >= GOOD_PAGE_F1_THRESHOLD }.mapNotNull { it.confidence }
        val badConfs = pages.filter { it.f1At50 < GOOD_PAGE_F1_THRESHOLD }.mapNotNull { it.confidence }
        val sortedTimes = pages.map { it.elapsedMs }.sorted()
        val p95Index = ((sortedTimes.size - 1) * 0.95).roundToInt().coerceIn(0, sortedTimes.lastIndex)

        return AggregateMetrics(
            pageCount = pages.size,
            recallAt50 = pages.sumOf { it.recallAt50.toDouble() }.toFloat() / n,
            precisionAt50 = pages.sumOf { it.precisionAt50.toDouble() }.toFloat() / n,
            f1At50 = pages.sumOf { it.f1At50.toDouble() }.toFloat() / n,
            recallAt75 = pages.sumOf { it.recallAt75.toDouble() }.toFloat() / n,
            precisionAt75 = pages.sumOf { it.precisionAt75.toDouble() }.toFloat() / n,
            f1At75 = pages.sumOf { it.f1At75.toDouble() }.toFloat() / n,
            readingOrderAccuracy = pages.sumOf { it.readingOrderAccuracy.toDouble() }.toFloat() / n,
            areaCoverage = pages.sumOf { it.areaCoverage.toDouble() }.toFloat() / n,
            totalOverSplits = pages.sumOf { it.overSplits },
            totalUnderSplits = pages.sumOf { it.underSplits },
            fallbackRate = pages.count { it.isFallback }.toFloat() / n,
            wrongZoomRate = pages.count { it.wrongZoom }.toFloat() / n,
            meanConfidenceOnGoodPages = if (goodConfs.isEmpty()) null else goodConfs.average().toFloat(),
            meanConfidenceOnBadPages = if (badConfs.isEmpty()) null else badConfs.average().toFloat(),
            meanElapsedMs = sortedTimes.average(),
            p95ElapsedMs = sortedTimes[p95Index],
        )
    }
}
