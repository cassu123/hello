package org.hello.reader.feature.reader

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import kotlin.math.max
import kotlin.math.min
import org.hello.reader.core.engine.smil.AuthoredPanels
import org.hello.reader.core.util.AppLog
import org.hello.reader.feature.reader.panels.CandidateMethod
import org.hello.reader.feature.reader.panels.CandidateProposal
import org.hello.reader.feature.reader.panels.GridRegion
import org.hello.reader.feature.reader.panels.PanelCandidateGenerators
import org.hello.reader.feature.reader.panels.PanelConfidence
import org.hello.reader.feature.reader.panels.PanelReadingOrder
import org.hello.reader.feature.reader.panels.PanelFeatureExtractor
import org.hello.reader.feature.reader.panels.PanelPageFeatures

/**
 * Normalized bounding box of a detected comic panel in `[0f..1f]` relative to the page image's
 * intrinsic width and height.
 */
data class NormalizedPanelRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val isOverview: Boolean = false,
) {
    val width: Float get() = (right - left).coerceAtLeast(0.01f)
    val height: Float get() = (bottom - top).coerceAtLeast(0.01f)
    val centerX: Float get() = (left + right) * 0.5f
    val centerY: Float get() = (top + bottom) * 0.5f
    val area: Float get() = width * height
}

/**
 * Fast, client-side comic panel detector using Part B1 shared feature masks (area-average +
 * max-pool contrast downsampling, interior-aware adaptive gutter mask, 3x3 Sobel edges) and
 * Part B2 multi-candidate generation (Hard XY-Cut, Soft-Valley XY-Cut, Connected Components +
 * Neck-Cut, and Border-Line Boxes).
 *
 * Works entirely from the extracted page image without modifying the EPUB/CBZ/PDF source and
 * caches detected panel rectangles per file in a bounded in-memory LRU cache.
 */
object ComicPanelDetector {

    private const val TAG = "ComicPanelDetector"
    private const val MAX_DECODE_LONG_SIDE = 420
    private const val CACHE_CAPACITY = 128

    val FULL_PAGE_OVERVIEW = NormalizedPanelRect(
        left = 0f,
        top = 0f,
        right = 1f,
        bottom = 1f,
        isOverview = true,
    )

    private val panelCache: MutableMap<String, List<NormalizedPanelRect>> =
        object : LinkedHashMap<String, List<NormalizedPanelRect>>(CACHE_CAPACITY, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<NormalizedPanelRect>>?): Boolean =
                size > CACHE_CAPACITY
        }

    /** Clears the in-memory panel cache (primarily for tests). */
    fun clearCache() {
        synchronized(panelCache) { panelCache.clear() }
    }

    /**
     * Returns cached detected panels for [file] if already analyzed, or `null` on cache miss.
     */
    fun getCachedPanels(file: File, isRtl: Boolean): List<NormalizedPanelRect>? {
        val key = cacheKey(file, isRtl)
        return synchronized(panelCache) { panelCache[key] }
    }

    /**
     * Decodes a downsampled thumbnail of [file], detects its comic panels in reading order,
     * and caches the result. Always returns at least one panel (falling back to full-page view
     * for covers, splash pages, SVGs, or unreadable images).
     */
    fun detectPanelsFromFile(file: File, isRtl: Boolean): List<NormalizedPanelRect> {
        if (!file.isFile) return listOf(FULL_PAGE_OVERVIEW)
        val key = cacheKey(file, isRtl)
        synchronized(panelCache) {
            panelCache[key]?.let { return it }
        }
        // The book's own panels (ACBF, EPUB region-based navigation) win: no detection, and their
        // order is the book's.
        AuthoredPanels.readSidecar(file)?.let { authored ->
            val panels = authored.map { NormalizedPanelRect(it.left, it.top, it.right, it.bottom) }
            synchronized(panelCache) { panelCache[key] = panels }
            return panels
        }
        val detected = runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            val srcW = bounds.outWidth
            val srcH = bounds.outHeight
            if (srcW < 16 || srcH < 16) return@runCatching listOf(FULL_PAGE_OVERVIEW)

            var sampleSize = 1
            val longSide = max(srcW, srcH)
            while (longSide / (sampleSize * 2) >= MAX_DECODE_LONG_SIDE) {
                sampleSize *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val bitmap = BitmapFactory.decodeFile(file.absolutePath, decodeOpts)
                ?: return@runCatching listOf(FULL_PAGE_OVERVIEW)
            try {
                val bw = bitmap.width
                val bh = bitmap.height
                if (bw < 16 || bh < 16) return@runCatching listOf(FULL_PAGE_OVERVIEW)
                val pixels = IntArray(bw * bh)
                bitmap.getPixels(pixels, 0, bw, 0, 0, bw, bh)
                val startNs = System.nanoTime()
                val detection = detectDetailed(width = bw, height = bh, isRtl = isRtl) { x, y ->
                    pixels[y * bw + x]
                }
                if (org.hello.reader.BuildConfig.DEBUG) {
                    // Per-page cost on real devices (the plan's 100 ms budget), debug builds only.
                    android.util.Log.d(
                        TAG,
                        "Panels for ${file.name}: ${(System.nanoTime() - startNs) / 1_000_000} ms at ${bw}x$bh, " +
                            "${detection.panels.size} panel(s), confidence ${detection.confidence ?: "n/a"}" +
                            if (detection.gatedToFullPage) " (unsure: full page)" else "",
                    )
                }
                detection.panels
            } finally {
                bitmap.recycle()
            }
        }.onFailure { err ->
            AppLog.w(TAG, "Panel detection failed for ${file.name}", err)
        }.getOrElse { listOf(FULL_PAGE_OVERVIEW) }

        synchronized(panelCache) {
            panelCache[key] = detected
        }
        return detected
    }

    /**
     * Pure, JVM-testable comic panel detector.
     *
     * [pixelRgbAt] returns a packed ARGB/RGB int (`(r shl 16) or (g shl 8) or b`).
     */
    fun detectPanels(
        width: Int,
        height: Int,
        isRtl: Boolean = false,
        pixelRgbAt: (x: Int, y: Int) -> Int,
    ): List<NormalizedPanelRect> = detectPanelsWithMethods(
        width = width,
        height = height,
        isRtl = isRtl,
        enabledMethods = CandidateMethod.entries.toSet(),
        pixelRgbAt = pixelRgbAt,
    )

    /**
     * Internal seam allowing Step 3 ablation/mutation tests and Step 4 scoring to inspect or
     * restrict candidate methods without changing the public API.
     */
    internal fun detectPanelsWithMethods(
        width: Int,
        height: Int,
        isRtl: Boolean = false,
        enabledMethods: Set<CandidateMethod> = CandidateMethod.entries.toSet(),
        pixelRgbAt: (x: Int, y: Int) -> Int,
    ): List<NormalizedPanelRect> = detectDetailed(width, height, isRtl, enabledMethods, pixelRgbAt = pixelRgbAt).panels

    /**
     * What the detector found on a page and how sure it is.
     *
     * [confidence] is the calibrated chance that the chosen layout is right (null when no layout
     * was chosen: pre-guards and fallbacks). [chosenPanels] is the layout before the confidence
     * gate; [panels] is what the reader gets: [chosenPanels], or the full page when [confidence]
     * is below [PanelConfidence.THRESHOLD] (the owner's rule: when unsure, show the full page).
     */
    internal data class Detection(
        val panels: List<NormalizedPanelRect>,
        val chosenPanels: List<NormalizedPanelRect>,
        val confidence: Float?,
        val signals: FloatArray?,
        val gatedToFullPage: Boolean,
    )

    internal fun detectDetailed(
        width: Int,
        height: Int,
        isRtl: Boolean = false,
        enabledMethods: Set<CandidateMethod> = CandidateMethod.entries.toSet(),
        applyConfidenceGate: Boolean = true,
        pixelRgbAt: (x: Int, y: Int) -> Int,
    ): Detection {
        fun plain(panels: List<NormalizedPanelRect>) = Detection(panels, panels, null, null, false)
        if (width < 16 || height < 16) return plain(listOf(FULL_PAGE_OVERVIEW))

        val features = PanelFeatureExtractor.extract(width, height, pixelRgbAt)
        if (features.gutterColor == null) {
            return plain(fallbackSingleOrSpread(width, height, isRtl))
        }

        // Pre-guards for prose/credits pages and single full-bleed splashes.
        if (PanelFeatureExtractor.isProseTextPage(features) ||
            PanelFeatureExtractor.isSingleFullBleedSplash(features)
        ) {
            return plain(listOf(FULL_PAGE_OVERVIEW))
        }

        val proposals = PanelCandidateGenerators.generateAll(features, isRtl, enabledMethods)
        if (proposals.isEmpty()) {
            return plain(fallbackSingleOrSpread(width, height, isRtl))
        }

        val chosen = selectCandidateForStep3(proposals, features)
            ?: return plain(fallbackSingleOrSpread(width, height, isRtl))
        val quality = evaluateStructuralQuality(chosen, features)
        val signals = PanelConfidence.signals(
            chosen = chosen,
            others = proposals.filter { it !== chosen },
            features = features,
            fgCoverage = quality.fgCoverage,
            overlapFrac = quality.overlapFrac,
            borderAlignment = quality.borderAlignment,
            activeAreaFrac = quality.activeAreaFrac,
        )
        val confidence = PanelConfidence.confidence(signals)
        val gated = applyConfidenceGate && confidence < PanelConfidence.THRESHOLD
        val ordered = PanelReadingOrder.order(chosen.panels, isRtl, width.toFloat() / height.toFloat())
        return Detection(
            panels = if (gated) listOf(FULL_PAGE_OVERVIEW) else ordered,
            chosenPanels = ordered,
            confidence = confidence,
            signals = signals,
            gatedToFullPage = gated,
        )
    }

    /**
     * Temporary Step 3 candidate selector (to be replaced by Step 4's calibrated scorer and
     * confidence-gated full-page fallback).
     *
     * Rule:
     * 1. Prefer [CandidateMethod.BORDER_LINE_BOXES] when it covers >= 85% of foreground with clean
     *    non-overlapping boxes and fewer over-splits than Hard XY-Cut (fixes dark art on dark gutter).
     * 2. Prefer [CandidateMethod.CONNECTED_COMPONENTS] when it discovers additional non-overlapping
     *    panels that Hard XY-Cut could not separate (parallel slanted gutters, circular/staggered insets)
     *    while keeping foreground coverage >= 85%.
     * 3. Otherwise keep [CandidateMethod.HARD_XY_CUT] when it has >= 85% foreground coverage.
     * 4. Fall back to the highest structural score across all remaining candidates (picking up
     *    [CandidateMethod.SOFT_VALLEY_XY_CUT] on balloon-crossing and noisy/skewed pages).
     */
    private fun selectCandidateForStep3(
        proposals: List<CandidateProposal>,
        features: PanelPageFeatures,
    ): CandidateProposal? {
        if (proposals.size == 1) {
            val only = proposals.first()
            if (isLikelyIncompleteNoisySplit(only, hardPresent = only.method == CandidateMethod.HARD_XY_CUT, features)) {
                return null
            }
            return only
        }

        val byMethod = proposals.associateBy { it.method }
        val scores = proposals.associateWith { evaluateStructuralQuality(it, features) }

        val hard = byMethod[CandidateMethod.HARD_XY_CUT]
        val soft = byMethod[CandidateMethod.SOFT_VALLEY_XY_CUT]
        val border = byMethod[CandidateMethod.BORDER_LINE_BOXES]
        val cc = byMethod[CandidateMethod.CONNECTED_COMPONENTS]

        val hardQuality = hard?.let { scores[it] }
        val softQuality = soft?.let { scores[it] }
        val borderQuality = border?.let { scores[it] }
        val ccQuality = cc?.let { scores[it] }

        val maxHardCountForSoftSubdivide = if (features.gutterTolerance >= 34) 5 else 3
        val bestXy = when {
            hard != null && hardQuality != null &&
                soft != null && softQuality != null &&
                hard.panels.size <= maxHardCountForSoftSubdivide &&
                hard.panels.any { it.area >= 0.28f } &&
                soft.panels.size > hard.panels.size &&
                soft.panels.size <= 9 &&
                softQuality.fgCoverage >= hardQuality.fgCoverage - 0.02f &&
                soft.panels.all { it.area >= 0.055f } -> soft
            hard != null && hardQuality != null && hardQuality.fgCoverage >= 0.85f -> hard
            soft != null && softQuality != null && softQuality.fgCoverage >= 0.85f -> soft
            else -> null
        }
        val bestXyQuality = bestXy?.let { scores[it] }

        // 1) Border-line boxes beat XY-cut when they achieve strictly higher foreground coverage, OR
        //    on dark-gutter pages where XY-cut sliced through dark art silhouettes (dropping dark-pole
        //    area inside panels) while Border-Line recovers >= 6% more active area with fewer boxes.
        if (border != null && borderQuality != null &&
            borderQuality.fgCoverage >= 0.85f &&
            borderQuality.overlapFrac <= 0.08f
        ) {
            val beatsXy = bestXy == null || bestXyQuality == null ||
                borderQuality.fgCoverage > bestXyQuality.fgCoverage + 0.03f ||
                (features.gutterColor?.isDark == true &&
                    bestXyQuality.activeAreaFrac < 0.83f &&
                    border.panels.size < bestXy.panels.size &&
                    borderQuality.activeAreaFrac > bestXyQuality.activeAreaFrac + 0.05f &&
                    borderQuality.fgCoverage >= bestXyQuality.fgCoverage - 0.02f)
            if (beatsXy) return border
        }

        // 2) Connected components beat XY-cut when CC finds a non-rectangular layout (a framed inset
        //    or slanted pair whose bounding boxes overlap horizontally/vertically) without losing coverage.
        if (cc != null && ccQuality != null &&
            ccQuality.fgCoverage >= 0.85f &&
            ccQuality.overlapFrac <= 0.15f
        ) {
            val hasNonRectangularStructure = hasInsetOrSlantedOverlap(cc.regions, features)
            if (bestXy == null || bestXyQuality == null ||
                (hasNonRectangularStructure && cc.panels.size > bestXy.panels.size &&
                    ccQuality.fgCoverage >= bestXyQuality.fgCoverage)
            ) {
                return cc
            }
        }

        // 3) Return the winning XY-cut proposal (Hard XY-Cut on clean layouts; Soft-Valley on balloons/skew),
        //    falling back to full page when a noisy scan only achieved an incomplete partial split.
        if (bestXy != null) {
            if (isLikelyIncompleteNoisySplit(bestXy, hardPresent = hard != null, features)) return null
            return bestXy
        }

        // 4) Otherwise pick the candidate with the highest simple structural score.
        val winner = proposals.maxBy { p ->
            val q = scores.getValue(p)
            val tieBonus = when (p.method) {
                CandidateMethod.BORDER_LINE_BOXES -> 0.004f
                CandidateMethod.SOFT_VALLEY_XY_CUT -> 0.003f
                CandidateMethod.CONNECTED_COMPONENTS -> 0.002f
                CandidateMethod.HARD_XY_CUT -> 0.001f
            }
            q.fgCoverage + 0.15f * q.borderAlignment - 0.50f * q.overlapFrac + tieBonus
        }
        return if (isLikelyIncompleteNoisySplit(winner, hardPresent = hard != null, features)) null else winner
    }

    /**
     * Guards against zooming into a huge merged block when a noisy/skewed scan could only be
     * partially split (preferring safe full-page fallback over a wrong zoom).
     */
    private fun isLikelyIncompleteNoisySplit(
        proposal: CandidateProposal,
        hardPresent: Boolean,
        features: PanelPageFeatures,
    ): Boolean = features.gutterTolerance >= 34 &&
        proposal.method == CandidateMethod.SOFT_VALLEY_XY_CUT &&
        proposal.panels.size <= 3 &&
        proposal.panels.any { it.area >= 0.44f } &&
        (!hardPresent || proposal.panels.size <= 3)

    /**
     * Returns true when [regions] contains either a framed inset (>= 80% inside a host box with
     * real border/halo contrast, excluding unframed speech bubbles floating in white sky) or a
     * parallel-slanted pair whose bounding boxes overlap slightly along one axis.
     */
    private fun hasInsetOrSlantedOverlap(regions: List<GridRegion>, features: PanelPageFeatures): Boolean {
        val gw = features.gw
        val gh = features.gh
        for (i in regions.indices) {
            val a = regions[i]
            for (j in i + 1 until regions.size) {
                val b = regions[j]
                val ix = (min(a.x1, b.x1) - max(a.x0, b.x0)).coerceAtLeast(0)
                val iy = (min(a.y1, b.y1) - max(a.y0, b.y0)).coerceAtLeast(0)
                val inter = (ix * iy).toFloat()
                if (inter <= 0f) continue
                val smaller = if (a.area <= b.area) a else b
                val ratio = inter / smaller.area.coerceAtLeast(1).toFloat()
                if (ratio >= 0.80f) {
                    // Require the inset to be a substantial panel-sized box with crisp edge contrast.
                    val isPanelSized = smaller.width >= gw * 0.20f && smaller.height >= gh * 0.14f
                    if (isPanelSized && hasPerimeterEdges(smaller, features)) return true
                } else if (ratio in 0.02f..0.35f) {
                    return true // slanted neighbor overlap
                }
            }
        }
        return false
    }

    private fun hasPerimeterEdges(r: GridRegion, features: PanelPageFeatures): Boolean {
        val gw = features.gw
        val gh = features.gh
        var hits = 0
        var total = 0
        val topOff = r.y0.coerceIn(0, gh - 1) * gw
        val botOff = (r.y1 - 1).coerceIn(0, gh - 1) * gw
        for (x in r.x0 until r.x1) {
            if (features.edgeMag[topOff + x] >= 60) hits++
            if (features.edgeMag[botOff + x] >= 60) hits++
            total += 2
        }
        return total > 0 && hits.toFloat() / total.toFloat() >= 0.55f
    }

    private data class StructuralQuality(
        val fgCoverage: Float,
        val activeAreaFrac: Float,
        val borderAlignment: Float,
        val overlapFrac: Float,
    )

    private fun evaluateStructuralQuality(
        proposal: CandidateProposal,
        features: PanelPageFeatures,
    ): StructuralQuality {
        val active = features.activeRegion ?: return StructuralQuality(0f, 0f, 0f, 0f)
        val gw = features.gw
        val isGutter = features.isGutter

        // Foreground coverage inside active region (sampled on every 2nd cell for speed).
        var fgTotal = 0
        var fgCovered = 0
        var y = active.y0
        while (y < active.y1) {
            val off = y * gw
            var x = active.x0
            while (x < active.x1) {
                if (!isGutter[off + x]) {
                    fgTotal++
                    if (proposal.regions.any { x >= it.x0 && x < it.x1 && y >= it.y0 && y < it.y1 }) {
                        fgCovered++
                    }
                }
                x += 2
            }
            y += 2
        }
        val fgCoverage = if (fgTotal == 0) 0f else fgCovered.toFloat() / fgTotal.toFloat()

        // Pairwise non-inset overlap fraction.
        var overlapArea = 0f
        var totalArea = 0f
        for (i in proposal.regions.indices) {
            val a = proposal.regions[i]
            totalArea += a.area
            for (j in i + 1 until proposal.regions.size) {
                val b = proposal.regions[j]
                val ix = (min(a.x1, b.x1) - max(a.x0, b.x0)).coerceAtLeast(0)
                val iy = (min(a.y1, b.y1) - max(a.y0, b.y0)).coerceAtLeast(0)
                val inter = (ix * iy).toFloat()
                val smaller = min(a.area, b.area).coerceAtLeast(1).toFloat()
                // Do not penalize true insets (>= 80% inside host).
                if (inter > 0f && inter / smaller < 0.80f) {
                    overlapArea += inter
                }
            }
        }
        val overlapFrac = if (totalArea <= 0f) 0f else (overlapArea / totalArea).coerceIn(0f, 1f)

        // Mean edge alignment along region perimeters.
        var edgeHits = 0
        var edgeSamples = 0
        for (r in proposal.regions) {
            val topOff = r.y0.coerceIn(0, features.gh - 1) * gw
            val botOff = (r.y1 - 1).coerceIn(0, features.gh - 1) * gw
            var x = r.x0
            while (x < r.x1) {
                if (features.horizEdge[topOff + x] >= 36) edgeHits++
                if (features.horizEdge[botOff + x] >= 36) edgeHits++
                edgeSamples += 2
                x += 2
            }
        }
        val borderAlignment = if (edgeSamples == 0) 0f else edgeHits.toFloat() / edgeSamples.toFloat()

        val activeAreaFrac = ((totalArea - overlapArea) / active.area.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)

        return StructuralQuality(
            fgCoverage = fgCoverage,
            activeAreaFrac = activeAreaFrac,
            borderAlignment = borderAlignment,
            overlapFrac = overlapFrac,
        )
    }

    /** Composites an ARGB pixel over opaque white so transparent PNG gutters read as paper. */
    internal fun compositeOverWhite(argb: Int): Int {
        val a = (argb ushr 24) and 0xFF
        if (a == 0xFF) return argb
        if (a == 0) return 0xFFFFFFFF.toInt()
        val inv = 255 - a
        val r = (((argb ushr 16) and 0xFF) * a + 255 * inv) / 255
        val g = (((argb ushr 8) and 0xFF) * a + 255 * inv) / 255
        val b = ((argb and 0xFF) * a + 255 * inv) / 255
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    private fun cacheKey(file: File, isRtl: Boolean): String =
        "${file.absolutePath}:${file.lastModified()}:${file.length()}:$isRtl"

    private fun fallbackSingleOrSpread(width: Int, height: Int, isRtl: Boolean): List<NormalizedPanelRect> {
        // Wide stitched double-page spreads split cleanly into two page halves for phone readability.
        if (width > height * 1.25f) {
            val leftHalf = NormalizedPanelRect(0f, 0f, 0.52f, 1f)
            val rightHalf = NormalizedPanelRect(0.48f, 0f, 1f, 1f)
            return if (isRtl) listOf(rightHalf, leftHalf) else listOf(leftHalf, rightHalf)
        }
        return listOf(FULL_PAGE_OVERVIEW)
    }
}
