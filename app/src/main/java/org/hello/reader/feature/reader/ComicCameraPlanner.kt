package org.hello.reader.feature.reader

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * One Guided Panels camera position: a page region shown at a zoom.
 *
 * A shot shows one panel, one part of a tall or wide panel ([subStep] of [subStepCount]), or a group
 * of tiny neighbouring panels ([firstPanel]..[lastPanel]). [focus] is the page region (normalized
 * page coordinates) the shot is meant to show; [scale], [offsetX] and [offsetY] are the camera
 * transform that shows it (graphicsLayer about the view centre, as [ComicZoomState] applies it).
 */
data class CameraShot(
    val firstPanel: Int,
    val lastPanel: Int,
    val subStep: Int,
    val subStepCount: Int,
    val focus: NormalizedPanelRect,
    val scale: Float,
    val offsetX: Float,
    val offsetY: Float,
) {
    val isGroup: Boolean get() = lastPanel > firstPanel
    val isStepped: Boolean get() = subStepCount > 1
}

/** Everything the planner needs to know about the screen and the page. Sizes are in pixels. */
data class CameraGeometry(
    val viewportWidth: Float,
    val viewportHeight: Float,
    /** The page's size on screen at zoom 1 (ContentScale.Fit). */
    val drawnWidth: Float,
    val drawnHeight: Float,
    /** Horizontal alignment of the drawn page in the viewport, -1 (start) to 1 (end). */
    val horizontalAlignBias: Float = 0f,
    /** Screen pixels per millimetre; 0 when unknown (then the camera keeps its legacy rules). */
    val pxPerMmX: Float = 0f,
    val pxPerMmY: Float = 0f,
    /** Pixels of real page detail across the page's width; 0 when unknown (no detail cap). */
    val detailWidth: Float = 0f,
) {
    val isMeasured: Boolean get() = viewportWidth > 0f && viewportHeight > 0f && drawnWidth > 0f && drawnHeight > 0f
    val knowsPhysicalSize: Boolean get() = pxPerMmX > 0f && pxPerMmY > 0f
}

/**
 * Plans how Guided Panels shows a page's panels (Step 6 of the Guided Panels engine plan, Part D).
 *
 * - **Readable zoom:** a comic page is printed at about 168×259 mm (spreads: two pages side by
 *   side). The print ratio is the page's height on screen in millimetres over its printed height.
 *   Lettering is readable from a print ratio of [READABLE_PRINT_RATIO].
 * - **Caps:** never more than [MAX_SCREEN_PX_PER_DETAIL_PX] screen pixels per pixel of real page
 *   detail (beyond that the art only blurs), and never past [MAX_PRINT_RATIO] (a tiny panel is not
 *   blown up absurdly). Without a known screen size, the legacy [LEGACY_MAX_SCALE] cap applies.
 * - **Tall or wide panels** that would be too small when fitted are shown at a readable zoom in
 *   2–3 overlapping steps along their long side (top to bottom, or in reading direction).
 * - **Tiny neighbouring panels** on one row are shown together as one shot.
 *
 * Pure and deterministic, so it is unit-tested on the JVM.
 */
object ComicCameraPlanner {

    const val READABLE_PRINT_RATIO = 0.75f
    const val MAX_PRINT_RATIO = 2.5f
    const val MAX_SCREEN_PX_PER_DETAIL_PX = 2.0f
    const val LEGACY_MAX_SCALE = 3.5f
    const val MIN_SCALE = 1.0f

    private const val PRINT_PAGE_WIDTH_MM = 168f
    private const val PRINT_PAGE_HEIGHT_MM = 259f
    private const val SPREAD_ASPECT = 1.25f

    /** Fraction of the viewport a framed panel may use (the rest is breathing room). */
    private const val FIT_WIDTH_FRACTION = 0.96f
    private const val FIT_HEIGHT_FRACTION = 0.94f

    /** Consecutive steps through a long panel overlap by this much, so no line is cut in two. */
    private const val STEP_OVERLAP = 0.10f
    private const val MAX_STEPS = 3

    /** Stepping must zoom at least this much more than fitting, or it isn't worth the extra taps. */
    private const val MIN_STEP_GAIN = 1.15f

    /** A tiny panel's shot fills less than this share of the viewport (see [isTiny]). */
    private const val TINY_FILL = 0.40f

    /** Panels count as one row when they overlap vertically by this share of the smaller one. */
    private const val SAME_ROW_OVERLAP = 0.5f

    /** Print ratio at zoom 1, or 0 when the screen's physical size is unknown. */
    fun printRatioAtScale1(g: CameraGeometry): Float {
        if (!g.knowsPhysicalSize || !g.isMeasured) return 0f
        val pageAspect = g.drawnWidth / g.drawnHeight
        val boxW = if (pageAspect > SPREAD_ASPECT) PRINT_PAGE_WIDTH_MM * 2f else PRINT_PAGE_WIDTH_MM
        val boxH = PRINT_PAGE_HEIGHT_MM
        val printHeightMm = if (pageAspect > boxW / boxH) boxW / pageAspect else boxH
        val drawnHeightMm = g.drawnHeight / g.pxPerMmY
        return drawnHeightMm / printHeightMm
    }

    /** Smallest zoom at which lettering is readable; 0 when the screen size is unknown. */
    fun readableScale(g: CameraGeometry): Float {
        val r1 = printRatioAtScale1(g)
        return if (r1 <= 0f) 0f else READABLE_PRINT_RATIO / r1
    }

    /** Largest zoom the camera frames with. */
    fun maxScale(g: CameraGeometry): Float {
        val r1 = printRatioAtScale1(g)
        if (r1 <= 0f) return LEGACY_MAX_SCALE
        val comfort = MAX_PRINT_RATIO / r1
        val detail = if (g.detailWidth > 0f && g.drawnWidth > 0f) {
            MAX_SCREEN_PX_PER_DETAIL_PX * g.detailWidth / g.drawnWidth
        } else {
            Float.POSITIVE_INFINITY
        }
        return max(MIN_SCALE, min(comfort, detail))
    }

    /** Plans every shot for [panels] (in reading order) on this screen. */
    fun plan(panels: List<NormalizedPanelRect>, g: CameraGeometry, isRtl: Boolean): List<CameraShot> {
        if (panels.isEmpty()) return emptyList()
        if (!g.isMeasured) {
            // Not measured yet: one whole-page shot per panel. Re-planned once the size arrives.
            return panels.indices.map { i -> CameraShot(i, i, 0, 1, panels[i], 1f, 0f, 0f) }
        }
        val readable = readableScale(g)
        val maxScale = maxScale(g)
        val shots = ArrayList<CameraShot>(panels.size)
        var i = 0
        while (i < panels.size) {
            val groupEnd = if (readable > 0f) growTinyGroup(panels, i, g, readable, maxScale) else i
            if (groupEnd > i) {
                val union = unionOf(panels.subList(i, groupEnd + 1))
                shots += shotFor(union, i, groupEnd, 0, 1, fitScale(union, g, maxScale), g)
                i = groupEnd + 1
                continue
            }
            shots += shotsForPanel(panels[i], i, g, readable, maxScale, isRtl)
            i++
        }
        return shots
    }

    private fun isWholePage(rect: NormalizedPanelRect): Boolean =
        rect.isOverview || (rect.width >= 0.90f && rect.height >= 0.90f)

    /** Zoom that fits [rect] with breathing room, within [MIN_SCALE]..[maxScale]. */
    internal fun fitScale(rect: NormalizedPanelRect, g: CameraGeometry, maxScale: Float): Float {
        val pw = (rect.width * g.drawnWidth).coerceAtLeast(1f)
        val ph = (rect.height * g.drawnHeight).coerceAtLeast(1f)
        val padded = min(g.viewportWidth * FIT_WIDTH_FRACTION / pw, g.viewportHeight * FIT_HEIGHT_FRACTION / ph)
        val full = min(g.viewportWidth / pw, g.viewportHeight / ph)
        return min(padded, full).coerceIn(MIN_SCALE, max(MIN_SCALE, maxScale))
    }

    private fun shotsForPanel(
        rect: NormalizedPanelRect,
        index: Int,
        g: CameraGeometry,
        readable: Float,
        maxScale: Float,
        isRtl: Boolean,
    ): List<CameraShot> {
        if (isWholePage(rect)) return listOf(CameraShot(index, index, 0, 1, rect, 1f, 0f, 0f))
        val fit = fitScale(rect, g, maxScale)
        if (readable <= 0f || fit >= readable || fit >= maxScale) {
            return listOf(shotFor(rect, index, index, 0, 1, fit, g))
        }
        val pw = rect.width * g.drawnWidth
        val ph = rect.height * g.drawnHeight
        val viewW = g.viewportWidth * FIT_WIDTH_FRACTION
        val viewH = g.viewportHeight * FIT_HEIGHT_FRACTION
        // Tall when the panel is more upright than the viewport; then it steps top to bottom.
        val tall = ph / pw > viewH / viewW
        val shortFill = if (tall) viewW / pw else viewH / ph
        val longLen = if (tall) ph else pw
        val viewLong = if (tall) viewH else viewW
        // The zoom that makes the short side fill the view, capped, and never more than readable
        // needs: going past readable only adds steps.
        var s = min(min(shortFill, maxScale), max(readable, fit))
        // How many overlapping windows cover the long side: window w = viewLong / s, and each next
        // window may start at most (1 - overlap) * w further on.
        fun stepsAt(scale: Float): Int {
            val w = viewLong / scale
            if (longLen <= w) return 1
            return ceil(((longLen / w) - 1f) / (1f - STEP_OVERLAP)).toInt() + 1
        }
        if (stepsAt(s) > MAX_STEPS) {
            // Lower the zoom until three windows cover the panel.
            s = viewLong * (1f + (1f - STEP_OVERLAP) * (MAX_STEPS - 1)) / longLen
        }
        if (s < fit * MIN_STEP_GAIN) return listOf(shotFor(rect, index, index, 0, 1, fit, g))
        val n = stepsAt(s).coerceIn(1, MAX_STEPS)
        if (n <= 1) return listOf(shotFor(rect, index, index, 0, 1, max(fit, s), g))

        val windowNorm = if (tall) (viewLong / s) / g.drawnHeight else (viewLong / s) / g.drawnWidth
        val start = if (tall) rect.top else rect.left
        val end = if (tall) rect.bottom else rect.right
        val span = (end - start - windowNorm).coerceAtLeast(0f)
        return (0 until n).map { k ->
            // Wide panels follow the reading direction; tall ones always go top to bottom.
            val pos = if (!tall && isRtl) n - 1 - k else k
            val a = start + span * pos / (n - 1)
            val b = (a + windowNorm).coerceAtMost(end)
            val focus = if (tall) {
                NormalizedPanelRect(rect.left, a, rect.right, b)
            } else {
                NormalizedPanelRect(a, rect.top, b, rect.bottom)
            }
            shotFor(focus, index, index, k, n, s, g)
        }
    }

    /**
     * Grows a group of tiny panels starting at [start]; returns the last panel index in the group
     * ([start] itself when no group forms).
     */
    private fun growTinyGroup(
        panels: List<NormalizedPanelRect>,
        start: Int,
        g: CameraGeometry,
        readable: Float,
        maxScale: Float,
    ): Int {
        if (!isTiny(panels[start], g, maxScale)) return start
        var end = start
        while (end + 1 < panels.size) {
            val next = panels[end + 1]
            if (!isTiny(next, g, maxScale) || !sameRow(panels[end], next)) break
            val union = unionOf(panels.subList(start, end + 2))
            // The group must still get the zoom each panel would get alone: readable, or the cap
            // when the page's detail doesn't allow readable zoom at all.
            if (fitScale(union, g, maxScale) < min(readable, maxScale) - 1e-4f) break
            val others = panels.indices.filter { it !in start..end + 1 }
            if (others.any { o -> contains(union, panels[o]) }) break
            end++
        }
        return end
    }

    /**
     * Tiny: the panel can't fill the view even at the maximum zoom, and its shot would fill less than
     * [TINY_FILL] of the view. (A tall, narrow panel fills little of the view too, but it is not tiny:
     * it is limited by its height, not by the zoom cap.)
     */
    private fun isTiny(rect: NormalizedPanelRect, g: CameraGeometry, maxScale: Float): Boolean {
        if (isWholePage(rect)) return false
        val uncapped = fitScale(rect, g, Float.MAX_VALUE)
        if (uncapped <= maxScale) return false
        val s = fitScale(rect, g, maxScale)
        val shownW = rect.width * g.drawnWidth * s
        val shownH = rect.height * g.drawnHeight * s
        return (shownW * shownH) / (g.viewportWidth * g.viewportHeight) < TINY_FILL
    }

    private fun sameRow(a: NormalizedPanelRect, b: NormalizedPanelRect): Boolean {
        val overlap = min(a.bottom, b.bottom) - max(a.top, b.top)
        return overlap >= SAME_ROW_OVERLAP * min(a.height, b.height)
    }

    /** True when [inner]'s centre lies inside [outer]. */
    private fun contains(outer: NormalizedPanelRect, inner: NormalizedPanelRect): Boolean =
        inner.centerX in outer.left..outer.right && inner.centerY in outer.top..outer.bottom

    private fun unionOf(rects: List<NormalizedPanelRect>): NormalizedPanelRect = NormalizedPanelRect(
        left = rects.minOf { it.left },
        top = rects.minOf { it.top },
        right = rects.maxOf { it.right },
        bottom = rects.maxOf { it.bottom },
    )

    /**
     * The camera transform that centres [focus] at [scale], kept inside the page: the camera never
     * shows past the page's edge when the zoomed page is larger than the view.
     */
    internal fun shotFor(
        focus: NormalizedPanelRect,
        firstPanel: Int,
        lastPanel: Int,
        subStep: Int,
        subStepCount: Int,
        scale: Float,
        g: CameraGeometry,
    ): CameraShot {
        val (ox, oy) = offsetsFor(focus, scale, g)
        return CameraShot(firstPanel, lastPanel, subStep, subStepCount, focus, scale, ox, oy)
    }

    internal fun offsetsFor(focus: NormalizedPanelRect, scale: Float, g: CameraGeometry): Pair<Float, Float> {
        val imgCenterOffsetX = (g.viewportWidth - g.drawnWidth) * 0.5f * g.horizontalAlignBias
        val centerRelX = imgCenterOffsetX + (focus.centerX - 0.5f) * g.drawnWidth
        val centerRelY = (focus.centerY - 0.5f) * g.drawnHeight
        val rawOx = -centerRelX * scale
        val rawOy = -centerRelY * scale
        val ox = if (g.drawnWidth * scale <= g.viewportWidth) {
            -imgCenterOffsetX * scale
        } else {
            val minOx = g.viewportWidth * 0.5f - (imgCenterOffsetX + g.drawnWidth * 0.5f) * scale
            val maxOx = -g.viewportWidth * 0.5f - (imgCenterOffsetX - g.drawnWidth * 0.5f) * scale
            rawOx.coerceIn(minOx, maxOx)
        }
        val oy = if (g.drawnHeight * scale <= g.viewportHeight) {
            0f
        } else {
            val maxOy = (g.drawnHeight * scale - g.viewportHeight) * 0.5f
            rawOy.coerceIn(-maxOy, maxOy)
        }
        return ox to oy
    }
}

/**
 * Screen pixels per millimetre from the display metrics. Some devices and emulators report
 * xdpi/ydpi far from the truth; when a value is more than 40% off the density bucket, the bucket
 * is used instead.
 */
internal fun physicalPxPerMm(xdpi: Float, ydpi: Float, densityDpi: Int): Pair<Float, Float> {
    val bucket = densityDpi.toFloat().coerceAtLeast(1f)
    fun pick(v: Float): Float = if (v > 0f && kotlin.math.abs(v - bucket) <= bucket * 0.4f) v else bucket
    return pick(xdpi) / 25.4f to pick(ydpi) / 25.4f
}
