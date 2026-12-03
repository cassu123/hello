package org.hello.reader.feature.reader.panels

import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import org.hello.reader.feature.reader.NormalizedPanelRect

/**
 * Part B4 of the Guided Panels engine plan: how sure the detector is about the layout it chose.
 *
 * Seven measurable signals, each in 0..1, are combined by a logistic model into the chance that
 * the layout is right. The weights and the [THRESHOLD] were fitted once on the benchmark's TRAIN
 * split only (never on EVAL, HOLDOUT or real pages) and are fixed here. Below the threshold the
 * reader shows the full page instead of guessing (the owner's rule: a wrong zoom is worse than
 * no zoom).
 */
internal object PanelConfidence {

    /** Signal order: see [signals]. */
    val SIGNAL_NAMES = listOf(
        "agreement",
        "fgCoverage",
        "noOverlap",
        "borderAlignment",
        "gutterRing",
        "countPlausible",
        "activeArea",
    )

    // Fitted on the TRAIN split (TRAIN_SEED_BASE and 500_000, 24 pages per class each: 574 pages
    // with a chosen layout, 486 right, 88 wrong) by PanelConfidenceFitTool. TRAIN AUROC 0.997.
    // Threshold: lowest cost 2 × wrong zooms + 1 × needless fallbacks (0.70: 1.2% / 0.2%).
    private const val BIAS = -10.7295f
    private val WEIGHTS = floatArrayOf(1.4348f, -0.0882f, -0.3163f, 2.1503f, 0.9375f, -0.7801f, 10.8629f)
    const val THRESHOLD = 0.70f

    /** The logistic model: 1 / (1 + e^-(b + w·x)). */
    fun confidence(signals: FloatArray, weights: FloatArray = WEIGHTS, bias: Float = BIAS): Float {
        var z = bias
        for (i in signals.indices) z += weights[i] * signals[i]
        return (1.0 / (1.0 + exp(-z.toDouble()))).toFloat()
    }

    /**
     * The seven signals for [chosen], each in 0..1:
     * 1. **agreement** — mean matched F1 (IoU ≥ 0.5) between [chosen] and each other method's
     *    layout; independent methods that agree are rarely all wrong. 0 when no other method ran.
     * 2. **fgCoverage** — share of the page's art (non-gutter cells) inside the boxes.
     * 3. **noOverlap** — 1 − the share of box area that overlaps another box (insets excepted).
     * 4. **borderAlignment** — share of box top/bottom edges that sit on a real edge.
     * 5. **gutterRing** — share of the cells just outside each box that are gutter: clean cuts.
     * 6. **countPlausible** — 1 for 2–8 panels, 0.5 for 9–12, 0 otherwise.
     * 7. **activeArea** — share of the page's content area the boxes cover.
     */
    fun signals(
        chosen: CandidateProposal,
        others: List<CandidateProposal>,
        features: PanelPageFeatures,
        fgCoverage: Float,
        overlapFrac: Float,
        borderAlignment: Float,
        activeAreaFrac: Float,
    ): FloatArray {
        val agreement = if (others.isEmpty()) 0f else others.map { matchedF1(chosen.panels, it.panels) }.average().toFloat()
        val n = chosen.panels.size
        val count = when (n) {
            in 2..8 -> 1f
            in 9..12 -> 0.5f
            else -> 0f
        }
        return floatArrayOf(
            agreement,
            fgCoverage.coerceIn(0f, 1f),
            (1f - overlapFrac).coerceIn(0f, 1f),
            borderAlignment.coerceIn(0f, 1f),
            gutterRing(chosen.regions, features),
            count,
            activeAreaFrac.coerceIn(0f, 1f),
        )
    }

    /** Greedy one-to-one matching at IoU ≥ 0.5; F1 of the match count. */
    internal fun matchedF1(a: List<NormalizedPanelRect>, b: List<NormalizedPanelRect>): Float {
        if (a.isEmpty() || b.isEmpty()) return 0f
        val pairs = ArrayList<Triple<Int, Int, Float>>()
        for (i in a.indices) for (j in b.indices) {
            val v = iou(a[i], b[j])
            if (v >= 0.5f) pairs += Triple(i, j, v)
        }
        pairs.sortByDescending { it.third }
        val usedA = BooleanArray(a.size)
        val usedB = BooleanArray(b.size)
        var m = 0
        for ((i, j) in pairs) {
            if (!usedA[i] && !usedB[j]) {
                usedA[i] = true
                usedB[j] = true
                m++
            }
        }
        return 2f * m / (a.size + b.size)
    }

    private fun iou(a: NormalizedPanelRect, b: NormalizedPanelRect): Float {
        val iw = (min(a.right, b.right) - max(a.left, b.left)).coerceAtLeast(0f)
        val ih = (min(a.bottom, b.bottom) - max(a.top, b.top)).coerceAtLeast(0f)
        val inter = iw * ih
        if (inter <= 0f) return 0f
        val union = (a.right - a.left) * (a.bottom - a.top) + (b.right - b.left) * (b.bottom - b.top) - inter
        return if (union <= 0f) 0f else inter / union
    }

    /** Share of the grid cells in a one-cell ring just outside each box that are gutter. */
    internal fun gutterRing(regions: List<GridRegion>, features: PanelPageFeatures): Float {
        val gw = features.gw
        val gh = features.gh
        var gutter = 0
        var total = 0
        fun sample(x: Int, y: Int) {
            if (x !in 0 until gw || y !in 0 until gh) return
            // A cell inside another box is not a gutter cut, but it isn't a bad cut either: skip it.
            if (regions.any { x >= it.x0 && x < it.x1 && y >= it.y0 && y < it.y1 }) return
            total++
            if (features.isGutter[y * gw + x]) gutter++
        }
        for (r in regions) {
            for (x in r.x0 until r.x1) {
                sample(x, r.y0 - 1)
                sample(x, r.y1)
            }
            for (y in r.y0 until r.y1) {
                sample(r.x0 - 1, y)
                sample(r.x1, y)
            }
        }
        // Boxes that touch the page edge on every side have no ring to judge; treat as clean.
        return if (total == 0) 1f else gutter.toFloat() / total
    }
}
