package org.hello.reader.feature.reader.panels

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import org.hello.reader.feature.reader.NormalizedPanelRect

/** Candidate generation strategies in Part B2. */
internal enum class CandidateMethod {
    HARD_XY_CUT,
    SOFT_VALLEY_XY_CUT,
    CONNECTED_COMPONENTS,
    BORDER_LINE_BOXES,
}

/** One candidate panel layout produced by a Part B2 generator. */
internal data class CandidateProposal(
    val method: CandidateMethod,
    val regions: List<GridRegion>,
    val panels: List<NormalizedPanelRect>,
)

/**
 * Part B2 candidate generators: produces up to four independent panel layout proposals from shared
 * [PanelPageFeatures] (Hard XY-Cut, Soft-Valley XY-Cut, Connected Components + Neck-Cut, and
 * Border-Line Boxes).
 */
internal object PanelCandidateGenerators {

    private const val MAX_SPLIT_DEPTH = 4
    private const val MAX_PANELS_PER_PAGE = 12
    private const val PANEL_BREATHING_MARGIN = 0.015f
    private const val EDGE_LINE_THRESHOLD = 44

    fun generateAll(
        features: PanelPageFeatures,
        isRtl: Boolean,
        enabledMethods: Set<CandidateMethod> = CandidateMethod.entries.toSet(),
    ): List<CandidateProposal> {
        val active = features.activeRegion ?: return emptyList()
        if (active.width < features.gw * 0.25f || active.height < features.gh * 0.25f) {
            return emptyList()
        }

        val proposals = ArrayList<CandidateProposal>(4)

        if (CandidateMethod.HARD_XY_CUT in enabledMethods) {
            val regions = runHardXyCut(features, active, isRtl)
            buildProposal(CandidateMethod.HARD_XY_CUT, regions, features, tighten = true)?.let { proposals += it }
        }

        if (CandidateMethod.SOFT_VALLEY_XY_CUT in enabledMethods) {
            val regions = runSoftValleyXyCut(features, active, isRtl)
            buildProposal(CandidateMethod.SOFT_VALLEY_XY_CUT, regions, features, tighten = true)?.let { proposals += it }
        }

        if (CandidateMethod.CONNECTED_COMPONENTS in enabledMethods) {
            val regions = runConnectedComponentsWithNeckCut(features, active, isRtl)
            buildProposal(CandidateMethod.CONNECTED_COMPONENTS, regions, features, tighten = false)?.let { proposals += it }
        }

        if (CandidateMethod.BORDER_LINE_BOXES in enabledMethods) {
            val regions = runBorderLineBoxes(features, active, isRtl)
            buildProposal(CandidateMethod.BORDER_LINE_BOXES, regions, features, tighten = false)?.let { proposals += it }
        }

        return proposals
    }

    // ── Candidate 1: Classic Hard XY-Cut ──────────────────────────────────────

    private fun runHardXyCut(
        features: PanelPageFeatures,
        active: GridRegion,
        isRtl: Boolean,
    ): List<GridRegion> {
        val minPanelW = (active.width * 0.14f).roundToInt().coerceAtLeast(8)
        val minPanelH = (active.height * 0.11f).roundToInt().coerceAtLeast(8)
        val minGutterW = if (features.gw >= 120) 2 else 1
        val minGutterH = if (features.gh >= 120) 2 else 1
        val out = mutableListOf<GridRegion>()
        splitHardRecursive(
            region = active,
            isGutter = features.isGutter,
            gw = features.gw,
            gh = features.gh,
            minPanelW = minPanelW,
            minPanelH = minPanelH,
            minGutterW = minGutterW,
            minGutterH = minGutterH,
            isRtl = isRtl,
            depth = 0,
            out = out,
        )
        return out
    }

    private fun splitHardRecursive(
        region: GridRegion,
        isGutter: BooleanArray,
        gw: Int,
        gh: Int,
        minPanelW: Int,
        minPanelH: Int,
        minGutterW: Int,
        minGutterH: Int,
        isRtl: Boolean,
        depth: Int,
        out: MutableList<GridRegion>,
    ) {
        if (depth >= MAX_SPLIT_DEPTH) {
            out += region
            return
        }

        val hSplits = if (region.height >= minPanelH * 2 + minGutterH) {
            findHardHorizontalSplits(region, isGutter, gw, gh, minPanelH, minGutterH)
        } else {
            emptyList()
        }
        if (hSplits.size >= 2) {
            for (band in hSplits) {
                splitHardRecursive(band, isGutter, gw, gh, minPanelW, minPanelH, minGutterW, minGutterH, isRtl, depth + 1, out)
            }
            return
        }

        val vSplits = if (region.width >= minPanelW * 2 + minGutterW) {
            findHardVerticalSplits(region, isGutter, gw, minPanelW, minGutterW)
        } else {
            emptyList()
        }
        if (vSplits.size >= 2) {
            val ordered = if (isRtl) vSplits.asReversed() else vSplits
            for (col in ordered) {
                splitHardRecursive(col, isGutter, gw, gh, minPanelW, minPanelH, minGutterW, minGutterH, isRtl, depth + 1, out)
            }
            return
        }

        out += region
    }

    private fun findHardHorizontalSplits(
        region: GridRegion,
        isGutter: BooleanArray,
        gw: Int,
        gh: Int,
        minPanelH: Int,
        minGutterH: Int,
    ): List<GridRegion> {
        val maxNonGutter = (region.width * 0.03f).toInt()
        val isGutterRow = BooleanArray(region.height)
        for (ry in 0 until region.height) {
            val y = region.y0 + ry
            val off = y * gw
            var nonGutter = 0
            for (x in region.x0 until region.x1) {
                if (!isGutter[off + x]) {
                    nonGutter++
                    if (nonGutter > maxNonGutter) break
                }
            }
            if (nonGutter <= maxNonGutter) {
                if (nonGutter == 0 || !crossesVerticalWalls(region, y, isGutter, gw, gh)) {
                    isGutterRow[ry] = true
                }
            }
        }
        return splitRegionByCutFlags(region, isGutterRow, isHorizontal = true, minPanelSize = minPanelH, minGutter = minGutterH, isGutter = isGutter, gw = gw)
    }

    private fun findHardVerticalSplits(
        region: GridRegion,
        isGutter: BooleanArray,
        gw: Int,
        minPanelW: Int,
        minGutterW: Int,
    ): List<GridRegion> {
        val maxNonGutter = (region.height * 0.03f).toInt()
        val isGutterCol = BooleanArray(region.width)
        for (rx in 0 until region.width) {
            val x = region.x0 + rx
            var nonGutter = 0
            for (y in region.y0 until region.y1) {
                if (!isGutter[y * gw + x]) {
                    nonGutter++
                    if (nonGutter > maxNonGutter) break
                }
            }
            if (nonGutter <= maxNonGutter) {
                if (nonGutter == 0 || !crossesHorizontalWalls(region, x, isGutter, gw)) {
                    isGutterCol[rx] = true
                }
            }
        }
        return splitRegionByCutFlags(region, isGutterCol, isHorizontal = false, minPanelSize = minPanelW, minGutter = minGutterW, isGutter = isGutter, gw = gw)
    }

    // ── Candidate 2: Soft-Valley XY-Cut (with ±1.2° skew sweep) ───────────────

    private fun runSoftValleyXyCut(
        features: PanelPageFeatures,
        active: GridRegion,
        isRtl: Boolean,
    ): List<GridRegion> {
        val minPanelW = (active.width * 0.14f).roundToInt().coerceAtLeast(8)
        val minPanelH = (active.height * 0.11f).roundToInt().coerceAtLeast(8)
        // Soft valleys can be 1 cell wide at the exact minimum of a skewed or balloon-pinched gutter.
        val minGutterW = 1
        val minGutterH = 1
        val out = mutableListOf<GridRegion>()
        splitSoftRecursive(
            region = active,
            features = features,
            minPanelW = minPanelW,
            minPanelH = minPanelH,
            minGutterW = minGutterW,
            minGutterH = minGutterH,
            isRtl = isRtl,
            depth = 0,
            out = out,
        )
        return out
    }

    private fun splitSoftRecursive(
        region: GridRegion,
        features: PanelPageFeatures,
        minPanelW: Int,
        minPanelH: Int,
        minGutterW: Int,
        minGutterH: Int,
        isRtl: Boolean,
        depth: Int,
        out: MutableList<GridRegion>,
    ) {
        if (depth >= MAX_SPLIT_DEPTH) {
            out += region
            return
        }

        val hSplits = if (region.height >= minPanelH * 2 + minGutterH) {
            findSoftHorizontalSplits(region, features, minPanelH, minGutterH)
        } else {
            emptyList()
        }
        if (hSplits.size >= 2) {
            for (band in hSplits) {
                splitSoftRecursive(band, features, minPanelW, minPanelH, minGutterW, minGutterH, isRtl, depth + 1, out)
            }
            return
        }

        val vSplits = if (region.width >= minPanelW * 2 + minGutterW) {
            findSoftVerticalSplits(region, features, minPanelW, minGutterW)
        } else {
            emptyList()
        }
        if (vSplits.size >= 2) {
            val ordered = if (isRtl) vSplits.asReversed() else vSplits
            for (col in ordered) {
                splitSoftRecursive(col, features, minPanelW, minPanelH, minGutterW, minGutterH, isRtl, depth + 1, out)
            }
            return
        }

        out += region
    }

    private fun findSoftHorizontalSplits(
        region: GridRegion,
        features: PanelPageFeatures,
        minPanelH: Int,
        minGutterH: Int,
    ): List<GridRegion> {
        val gw = features.gw
        val gh = features.gh
        val isGutter = features.isGutter
        // Tolerate speech balloons straddling gutters or slight scan skew.
        val maxFgFrac = if (features.gutterTolerance >= 34) 0.40f else 0.34f
        val tiltedSlopes = floatArrayOf(0.012f, -0.012f, 0.020f, -0.020f, 0.027f, -0.027f)
        val isValleyRow = BooleanArray(region.height)
        val midX = (region.x0 + region.x1) * 0.5f
        val regW = region.width.coerceAtLeast(1).toFloat()

        for (ry in 0 until region.height) {
            val y = region.y0 + ry
            val off = y * gw
            var flatFg = 0
            for (x in region.x0 until region.x1) {
                if (!isGutter[off + x]) flatFg++
            }
            val flatFrac = flatFg.toFloat() / regW
            var bestFrac = flatFrac
            var usedTilt = false
            // Only test tilted slopes on plausible valley candidates (5x faster on art rows).
            if (bestFrac in 0.03f..0.68f) {
                for (slope in tiltedSlopes) {
                    var fg = 0
                    var total = 0
                    for (x in region.x0 until region.x1) {
                        val sy = (y + (x - midX) * slope).roundToInt()
                        if (sy in 0 until gh) {
                            total++
                            if (!isGutter[sy * gw + x]) fg++
                        }
                    }
                    if (total > 0) {
                        val frac = fg.toFloat() / total.toFloat()
                        if (frac < bestFrac) {
                            bestFrac = frac
                            usedTilt = true
                        }
                        if (bestFrac <= 0.03f) break
                    }
                }
            }
            if (bestFrac <= maxFgFrac) {
                val isSkewedGutter = features.gutterTolerance >= 34 && usedTilt && bestFrac < flatFrac - 0.06f
                val hasWalls = !isSkewedGutter && bestFrac > 0.01f && crossesLongVerticalPanelWalls(region, y, isGutter, gw, gh)
                if (!hasWalls) {
                    isValleyRow[ry] = true
                }
            }
        }
        return splitRegionByCutFlags(region, isValleyRow, isHorizontal = true, minPanelSize = minPanelH, minGutter = minGutterH, isGutter = isGutter, gw = gw)
    }

    private fun findSoftVerticalSplits(
        region: GridRegion,
        features: PanelPageFeatures,
        minPanelW: Int,
        minGutterW: Int,
    ): List<GridRegion> {
        val gw = features.gw
        val gh = features.gh
        val isGutter = features.isGutter
        val maxFgFrac = if (features.gutterTolerance >= 34) 0.42f else 0.36f
        val tiltedSlopes = floatArrayOf(0.012f, -0.012f, 0.020f, -0.020f, 0.027f, -0.027f)
        val isValleyCol = BooleanArray(region.width)
        val midY = (region.y0 + region.y1) * 0.5f
        val regH = region.height.coerceAtLeast(1).toFloat()

        for (rx in 0 until region.width) {
            val x = region.x0 + rx
            var flatFg = 0
            for (y in region.y0 until region.y1) {
                if (!isGutter[y * gw + x]) flatFg++
            }
            val flatFrac = flatFg.toFloat() / regH
            var bestFrac = flatFrac
            var usedTilt = false
            if (bestFrac in 0.03f..0.68f) {
                for (slope in tiltedSlopes) {
                    var fg = 0
                    var total = 0
                    for (y in region.y0 until region.y1) {
                        val sx = (x + (y - midY) * slope).roundToInt()
                        if (sx in 0 until gw) {
                            total++
                            if (!isGutter[y * gw + sx]) fg++
                        }
                    }
                    if (total > 0) {
                        val frac = fg.toFloat() / total.toFloat()
                        if (frac < bestFrac) {
                            bestFrac = frac
                            usedTilt = true
                        }
                        if (bestFrac <= 0.03f) break
                    }
                }
            }
            if (bestFrac <= maxFgFrac) {
                val isSkewedGutter = features.gutterTolerance >= 34 && usedTilt && bestFrac < flatFrac - 0.06f
                val hasWalls = !isSkewedGutter && bestFrac > 0.01f && crossesLongHorizontalPanelWalls(region, x, isGutter, gw)
                if (!hasWalls) {
                    isValleyCol[rx] = true
                }
            }
        }
        return splitRegionByCutFlags(region, isValleyCol, isHorizontal = false, minPanelSize = minPanelW, minGutter = minGutterW, isGutter = isGutter, gw = gw)
    }

    // ── Candidate 3: Connected Components + Neck-Cut ──────────────────────────

    private fun runConnectedComponentsWithNeckCut(
        features: PanelPageFeatures,
        active: GridRegion,
        isRtl: Boolean,
    ): List<GridRegion> {
        val gw = features.gw
        val gh = features.gh
        val activeArea = active.area.coerceAtLeast(1).toFloat()
        val mask = BooleanArray(gw * gh)
        for (y in active.y0 until active.y1) {
            val off = y * gw
            for (x in active.x0 until active.x1) {
                mask[off + x] = features.fgMask[off + x]
            }
        }

        // First connected-component pass.
        var boxes = extractComponentBoxes(mask, active, gw, gh, activeArea)

        // Neck-cut pass: if a large component (>= 22% active area) has a deep interior constriction
        // (e.g., two panels bridged by a speech balloon or art overlap), sever the narrow neck.
        var didCut = false
        for (box in boxes) {
            if (box.area / activeArea >= 0.22f) {
                if (tryCutNeck(mask, box, gw, activeArea)) {
                    didCut = true
                }
            }
        }
        if (didCut) {
            boxes = extractComponentBoxes(mask, active, gw, gh, activeArea)
        }

        if (boxes.size < 2 || boxes.size > MAX_PANELS_PER_PAGE) return emptyList()
        return orderRegionsForReading(boxes, isRtl)
    }

    private fun extractComponentBoxes(
        mask: BooleanArray,
        active: GridRegion,
        gw: Int,
        gh: Int,
        activeArea: Float,
    ): List<GridRegion> {
        val visited = BooleanArray(gw * gh)
        val queue = IntArray(gw * gh)
        val minW = (active.width * 0.12f).roundToInt().coerceAtLeast(6)
        val minH = (active.height * 0.09f).roundToInt().coerceAtLeast(6)
        val minPixels = (activeArea * 0.012f).roundToInt().coerceAtLeast(24)
        val boxes = mutableListOf<GridRegion>()

        for (y in active.y0 until active.y1) {
            val rowOff = y * gw
            for (x in active.x0 until active.x1) {
                val startIdx = rowOff + x
                if (!mask[startIdx] || visited[startIdx]) continue

                var head = 0
                var tail = 0
                queue[tail++] = startIdx
                visited[startIdx] = true

                var minX = x
                var maxX = x
                var minY = y
                var maxY = y
                var count = 0

                while (head < tail) {
                    val idx = queue[head++]
                    val cx = idx % gw
                    val cy = idx / gw
                    count++
                    if (cx < minX) minX = cx
                    if (cx > maxX) maxX = cx
                    if (cy < minY) minY = cy
                    if (cy > maxY) maxY = cy

                    if (cx > active.x0) {
                        val n = idx - 1
                        if (mask[n] && !visited[n]) {
                            visited[n] = true
                            queue[tail++] = n
                        }
                    }
                    if (cx + 1 < active.x1) {
                        val n = idx + 1
                        if (mask[n] && !visited[n]) {
                            visited[n] = true
                            queue[tail++] = n
                        }
                    }
                    if (cy > active.y0) {
                        val n = idx - gw
                        if (mask[n] && !visited[n]) {
                            visited[n] = true
                            queue[tail++] = n
                        }
                    }
                    if (cy + 1 < active.y1) {
                        val n = idx + gw
                        if (mask[n] && !visited[n]) {
                            visited[n] = true
                            queue[tail++] = n
                        }
                    }
                }

                val bw = maxX - minX + 1
                val bh = maxY - minY + 1
                if (count >= minPixels && bw >= minW && bh >= minH) {
                    boxes += GridRegion(minX, minY, maxX + 1, maxY + 1)
                }
            }
        }
        return boxes
    }

    /**
     * Checks if [box] contains a narrow horizontal or vertical "neck" (<= 22% fill across >= 2 cells)
     * separating two substantial halves (>= 10% active area each), and severs it in [mask].
     */
    private fun tryCutNeck(
        mask: BooleanArray,
        box: GridRegion,
        gw: Int,
        activeArea: Float,
    ): Boolean {
        val marginY = (box.height * 0.16f).roundToInt().coerceAtLeast(6)
        val marginX = (box.width * 0.16f).roundToInt().coerceAtLeast(6)
        val minHalfPixels = (activeArea * 0.08f).roundToInt().coerceAtLeast(40)

        // Try horizontal neck first.
        if (box.height >= marginY * 2 + 4) {
            val rowCounts = IntArray(box.height)
            val prefixSum = IntArray(box.height + 1)
            for (ry in 0 until box.height) {
                val off = (box.y0 + ry) * gw
                var c = 0
                for (x in box.x0 until box.x1) if (mask[off + x]) c++
                rowCounts[ry] = c
                prefixSum[ry + 1] = prefixSum[ry] + c
            }
            val totalPixels = prefixSum[box.height]
            val neckMax = (box.width * 0.22f).roundToInt()
            var bestRy = -1
            var bestCount = Int.MAX_VALUE
            for (ry in marginY until box.height - marginY) {
                if (rowCounts[ry] <= neckMax && rowCounts[ry] > 0) {
                    val topPixels = prefixSum[ry]
                    val botPixels = totalPixels - prefixSum[ry + 1]
                    if (topPixels >= minHalfPixels && botPixels >= minHalfPixels && rowCounts[ry] < bestCount) {
                        bestCount = rowCounts[ry]
                        bestRy = ry
                    }
                }
            }
            if (bestRy >= 0) {
                val cutY0 = (box.y0 + bestRy - 1).coerceAtLeast(box.y0)
                val cutY1 = (box.y0 + bestRy + 1).coerceAtMost(box.y1 - 1)
                for (y in cutY0..cutY1) {
                    val off = y * gw
                    for (x in box.x0 until box.x1) mask[off + x] = false
                }
                return true
            }
        }

        // Try vertical neck.
        if (box.width >= marginX * 2 + 4) {
            val colCounts = IntArray(box.width)
            val prefixSum = IntArray(box.width + 1)
            for (rx in 0 until box.width) {
                val x = box.x0 + rx
                var c = 0
                for (y in box.y0 until box.y1) if (mask[y * gw + x]) c++
                colCounts[rx] = c
                prefixSum[rx + 1] = prefixSum[rx] + c
            }
            val totalPixels = prefixSum[box.width]
            val neckMax = (box.height * 0.22f).roundToInt()
            var bestRx = -1
            var bestCount = Int.MAX_VALUE
            for (rx in marginX until box.width - marginX) {
                if (colCounts[rx] <= neckMax && colCounts[rx] > 0) {
                    val leftPixels = prefixSum[rx]
                    val rightPixels = totalPixels - prefixSum[rx + 1]
                    if (leftPixels >= minHalfPixels && rightPixels >= minHalfPixels && colCounts[rx] < bestCount) {
                        bestCount = colCounts[rx]
                        bestRx = rx
                    }
                }
            }
            if (bestRx >= 0) {
                val cutX0 = (box.x0 + bestRx - 1).coerceAtLeast(box.x0)
                val cutX1 = (box.x0 + bestRx + 1).coerceAtMost(box.x1 - 1)
                for (y in box.y0 until box.y1) {
                    val off = y * gw
                    for (x in cutX0..cutX1) mask[off + x] = false
                }
                return true
            }
        }

        return false
    }

    // ── Candidate 4: Border-Line Box Finder ───────────────────────────────────

    private fun runBorderLineBoxes(
        features: PanelPageFeatures,
        active: GridRegion,
        isRtl: Boolean,
    ): List<GridRegion> {
        val gw = features.gw
        val hEdge = features.horizEdge
        val vEdge = features.vertEdge
        // Dark-gutter comics often use subtle low-contrast panel frames; adapt threshold accordingly.
        val edgeThresh = if (features.gutterColor?.isDark == true) 24 else EDGE_LINE_THRESHOLD

        // Project horizontal edges across active width to find horizontal panel border lines.
        val hLines = findStrongLinePositions(
            start = active.y0,
            end = active.y1,
            span = active.width,
            minSupportFrac = 0.28f,
        ) { y ->
            val off = y * gw
            var hits = 0
            for (x in active.x0 until active.x1) if (hEdge[off + x] >= edgeThresh) hits++
            hits
        }
        val vLines = findStrongLinePositions(
            start = active.x0,
            end = active.x1,
            span = active.height,
            minSupportFrac = 0.20f,
        ) { x ->
            var hits = 0
            for (y in active.y0 until active.y1) if (vEdge[y * gw + x] >= edgeThresh) hits++
            hits
        }

        if (hLines.size < 2 || vLines.size < 2) return emptyList()

        val minPanelW = (active.width * 0.16f).roundToInt().coerceAtLeast(10)
        val minPanelH = (active.height * 0.12f).roundToInt().coerceAtLeast(10)

        // Form candidate rectangles from pairs of adjacent/spanning horizontal lines and vertical lines.
        val candidates = mutableListOf<GridRegion>()
        for (i in 0 until hLines.size - 1) {
            val y0 = hLines[i]
            // Find the nearest valid bottom border line with strong 4-side support.
            for (j in i + 1 until hLines.size) {
                val y1 = hLines[j]
                if (y1 - y0 < minPanelH) continue
                // Check if this horizontal band is subdivided by interior vertical borders.
                val bandBoxes = mutableListOf<GridRegion>()
                var leftIdx = 0
                while (leftIdx < vLines.size - 1) {
                    val x0 = vLines[leftIdx]
                    var matchedRight = -1
                    for (rIdx in leftIdx + 1 until vLines.size) {
                        val x1 = vLines[rIdx]
                        if (x1 - x0 < minPanelW) continue
                        val rect = GridRegion(x0, y0, x1, y1)
                        if (hasFourSideBorderSupport(rect, features) &&
                            hasSubstantialContent(rect, features.isGutter, gw)
                        ) {
                            matchedRight = rIdx
                            break
                        }
                    }
                    if (matchedRight >= 0) {
                        bandBoxes += GridRegion(x0, y0, vLines[matchedRight], y1)
                        leftIdx = matchedRight
                    } else {
                        leftIdx++
                    }
                }
                if (bandBoxes.isNotEmpty()) {
                    candidates += bandBoxes
                    break
                }
            }
        }

        val deduped = removeNestedOrDuplicateBoxes(candidates)
        if (deduped.size < 2 || deduped.size > MAX_PANELS_PER_PAGE) return emptyList()
        return orderRegionsForReading(deduped, isRtl)
    }

    private fun findStrongLinePositions(
        start: Int,
        end: Int,
        span: Int,
        minSupportFrac: Float,
        hitsAt: (Int) -> Int,
    ): List<Int> {
        val threshold = (span * minSupportFrac).roundToInt().coerceAtLeast(6)
        val raw = mutableListOf<Pair<Int, Int>>()
        for (pos in start until end) {
            val hits = hitsAt(pos)
            if (hits >= threshold) raw += pos to hits
        }
        if (raw.isEmpty()) return emptyList()

        // Non-maximum suppression within ±3 cells to collapse thick border lines to their peak.
        val merged = mutableListOf<Int>()
        var i = 0
        while (i < raw.size) {
            var bestPos = raw[i].first
            var bestHits = raw[i].second
            var j = i + 1
            while (j < raw.size && raw[j].first - raw[j - 1].first <= 4) {
                if (raw[j].second > bestHits) {
                    bestHits = raw[j].second
                    bestPos = raw[j].first
                }
                j++
            }
            merged += bestPos
            i = j
        }
        return merged
    }

    private fun hasFourSideBorderSupport(rect: GridRegion, features: PanelPageFeatures): Boolean {
        val gw = features.gw
        val gh = features.gh
        val hEdge = features.horizEdge
        val vEdge = features.vertEdge
        val edgeThresh = if (features.gutterColor?.isDark == true) 24 else EDGE_LINE_THRESHOLD

        fun horizSupport(y: Int): Float {
            var hits = 0
            val yMin = (y - 1).coerceAtLeast(0)
            val yMax = (y + 1).coerceAtMost(gh - 1)
            for (x in rect.x0 until rect.x1) {
                var ok = false
                for (yy in yMin..yMax) {
                    if (hEdge[yy * gw + x] >= edgeThresh) {
                        ok = true
                        break
                    }
                }
                if (ok) hits++
            }
            return hits.toFloat() / rect.width.coerceAtLeast(1).toFloat()
        }

        fun vertSupport(x: Int): Float {
            var hits = 0
            val xMin = (x - 1).coerceAtLeast(0)
            val xMax = (x + 1).coerceAtMost(gw - 1)
            for (y in rect.y0 until rect.y1) {
                val off = y * gw
                var ok = false
                for (xx in xMin..xMax) {
                    if (vEdge[off + xx] >= edgeThresh) {
                        ok = true
                        break
                    }
                }
                if (ok) hits++
            }
            return hits.toFloat() / rect.height.coerceAtLeast(1).toFloat()
        }

        val topS = horizSupport(rect.y0)
        val botS = horizSupport((rect.y1 - 1).coerceAtLeast(0))
        val leftS = vertSupport(rect.x0)
        val rightS = vertSupport((rect.x1 - 1).coerceAtLeast(0))
        // Require at least 48% support per side (tolerant of broken borders & dark art touching edges)
        // and mean support >= 62%.
        val minSide = min(min(topS, botS), min(leftS, rightS))
        val meanSide = (topS + botS + leftS + rightS) * 0.25f
        return minSide >= 0.48f && meanSide >= 0.62f
    }

    private fun removeNestedOrDuplicateBoxes(boxes: List<GridRegion>): List<GridRegion> {
        val sorted = boxes.sortedByDescending { it.area }
        val kept = mutableListOf<GridRegion>()
        for (b in sorted) {
            val overlapsExisting = kept.any { k ->
                val ix = (min(b.x1, k.x1) - max(b.x0, k.x0)).coerceAtLeast(0)
                val iy = (min(b.y1, k.y1) - max(b.y0, k.y0)).coerceAtLeast(0)
                val inter = ix * iy
                val minArea = min(b.area, k.area).coerceAtLeast(1)
                inter.toFloat() / minArea.toFloat() > 0.45f
            }
            if (!overlapsExisting) kept += b
        }
        return kept
    }

    // ── Shared Utilities ──────────────────────────────────────────────────────

    private fun buildProposal(
        method: CandidateMethod,
        rawRegions: List<GridRegion>,
        features: PanelPageFeatures,
        tighten: Boolean,
    ): CandidateProposal? {
        val active = features.activeRegion ?: return null
        val activeArea = active.area.toFloat().coerceAtLeast(1f)
        val minPanelW = (active.width * 0.14f).roundToInt().coerceAtLeast(8)
        val minPanelH = (active.height * 0.11f).roundToInt().coerceAtLeast(8)

        val finalRegions = ArrayList<GridRegion>(rawRegions.size)
        val panels = ArrayList<NormalizedPanelRect>(rawRegions.size)

        for (reg in rawRegions) {
            val tight = if (tighten) tightenRegion(reg, features.isGutter, features.gw) ?: continue else reg
            val areaFrac = tight.area.toFloat() / activeArea
            if (tight.width < minPanelW * 0.85f || tight.height < minPanelH * 0.85f || areaFrac < 0.025f) {
                continue
            }
            val left = (tight.x0.toFloat() / features.gw - PANEL_BREATHING_MARGIN).coerceIn(0f, 1f)
            val top = (tight.y0.toFloat() / features.gh - PANEL_BREATHING_MARGIN).coerceIn(0f, 1f)
            val right = (tight.x1.toFloat() / features.gw + PANEL_BREATHING_MARGIN).coerceIn(0f, 1f)
            val bottom = (tight.y1.toFloat() / features.gh + PANEL_BREATHING_MARGIN).coerceIn(0f, 1f)
            if (right - left < 0.08f || bottom - top < 0.06f) continue
            finalRegions += tight
            panels += NormalizedPanelRect(left = left, top = top, right = right, bottom = bottom)
        }

        if (panels.size < 2 || panels.size > MAX_PANELS_PER_PAGE) return null
        return CandidateProposal(method = method, regions = finalRegions, panels = panels)
    }

    /**
     * Orders regions into reading rows (top-to-bottom, LTR or RTL within rows), applying the
     * position rule for insets (top-left inset read before its host; otherwise after its host).
     */
    private fun orderRegionsForReading(regions: List<GridRegion>, isRtl: Boolean): List<GridRegion> {
        // Detect inset relationships: small box >= 80% contained inside a larger host box.
        val insetOf = HashMap<Int, Int>() // insetIdx -> hostIdx
        for (i in regions.indices) {
            val a = regions[i]
            for (j in regions.indices) {
                if (i == j) continue
                val b = regions[j]
                if (a.area >= b.area * 0.70f) continue
                val ix = (min(a.x1, b.x1) - max(a.x0, b.x0)).coerceAtLeast(0)
                val iy = (min(a.y1, b.y1) - max(a.y0, b.y0)).coerceAtLeast(0)
                if ((ix * iy).toFloat() / a.area.coerceAtLeast(1).toFloat() >= 0.80f) {
                    insetOf[i] = j
                    break
                }
            }
        }

        val mainIndices = regions.indices.filter { it !in insetOf }
        // Group main boxes into horizontal rows by vertical overlap (>= 40% of shorter height).
        val sortedByTop = mainIndices.sortedBy { regions[it].y0 }
        val rows = mutableListOf<MutableList<Int>>()
        for (idx in sortedByTop) {
            val r = regions[idx]
            val targetRow = rows.firstOrNull { row ->
                row.any { existingIdx ->
                    val e = regions[existingIdx]
                    val overlapY = (min(r.y1, e.y1) - max(r.y0, e.y0)).coerceAtLeast(0)
                    overlapY >= min(r.height, e.height) * 0.40f
                }
            }
            if (targetRow != null) targetRow += idx else rows += mutableListOf(idx)
        }

        val ordered = mutableListOf<GridRegion>()
        for (row in rows) {
            if (isRtl) row.sortByDescending { regions[it].x1 } else row.sortBy { regions[it].x0 }
            for (hostIdx in row) {
                val host = regions[hostIdx]
                val insets = insetOf.entries.filter { it.value == hostIdx }.map { regions[it.key] }
                val beforeHost = insets.filter { inset ->
                    val relX = ((inset.x0 + inset.x1) * 0.5f - host.x0) / host.width.coerceAtLeast(1)
                    val relY = ((inset.y0 + inset.y1) * 0.5f - host.y0) / host.height.coerceAtLeast(1)
                    if (isRtl) relX > 0.55f && relY < 0.45f else relX < 0.45f && relY < 0.45f
                }
                val afterHost = insets.filter { it !in beforeHost }
                ordered += beforeHost
                ordered += host
                ordered += afterHost
            }
        }
        return ordered
    }

    private fun splitRegionByCutFlags(
        region: GridRegion,
        cutFlags: BooleanArray,
        isHorizontal: Boolean,
        minPanelSize: Int,
        minGutter: Int,
        isGutter: BooleanArray,
        gw: Int,
    ): List<GridRegion> {
        val len = cutFlags.size
        val cutCenters = mutableListOf<Int>()
        var i = 0
        while (i < len) {
            if (!cutFlags[i]) {
                i++
                continue
            }
            val start = i
            while (i < len && cutFlags[i]) i++
            val end = i
            val thickness = end - start
            val isInterior = start > 0 && end < len
            if (isInterior && thickness >= minGutter) {
                cutCenters += (if (isHorizontal) region.y0 else region.x0) + (start + end) / 2
            }
        }
        if (cutCenters.isEmpty()) return emptyList()

        val parts = mutableListOf<GridRegion>()
        var cursor = if (isHorizontal) region.y0 else region.x0
        val limit = if (isHorizontal) region.y1 else region.x1
        for (cut in cutCenters) {
            val candidate = if (isHorizontal) {
                GridRegion(region.x0, cursor, region.x1, cut)
            } else {
                GridRegion(cursor, region.y0, cut, region.y1)
            }
            val size = if (isHorizontal) candidate.height else candidate.width
            val remaining = limit - cut
            if (size >= minPanelSize && remaining >= minPanelSize && hasSubstantialContent(candidate, isGutter, gw)) {
                parts += candidate
                cursor = cut
            }
        }
        val lastPart = if (isHorizontal) {
            GridRegion(region.x0, cursor, region.x1, region.y1)
        } else {
            GridRegion(cursor, region.y0, region.x1, region.y1)
        }
        val lastSize = if (isHorizontal) lastPart.height else lastPart.width
        if (parts.isNotEmpty() && lastSize >= minPanelSize && hasSubstantialContent(lastPart, isGutter, gw)) {
            parts += lastPart
            return parts
        }
        return emptyList()
    }

    /**
     * Stricter wall guard for Soft-Valley XY-Cut: requires two continuous vertical strokes >= 7 cells
     * tall separated by >= 35% of the region width (true framed panel borders, not speech-balloon
     * outlines or JPEG noise flecks).
     */
    private fun crossesLongVerticalPanelWalls(
        region: GridRegion,
        y: Int,
        isGutter: BooleanArray,
        gw: Int,
        gh: Int,
    ): Boolean {
        if (y < 3 || y >= gh - 3) return false
        var firstWallX = -1
        val minSpan = (region.width * 0.35f).roundToInt().coerceAtLeast(12)
        for (x in region.x0 until region.x1) {
            var hits = 0
            for (dy in -3..3) {
                if (!isGutter[(y + dy) * gw + x]) hits++
            }
            if (hits >= 5) {
                if (firstWallX < 0) {
                    firstWallX = x
                } else if (x - firstWallX >= minSpan) {
                    return true
                }
            }
        }
        return false
    }

    private fun crossesLongHorizontalPanelWalls(
        region: GridRegion,
        x: Int,
        isGutter: BooleanArray,
        gw: Int,
    ): Boolean {
        if (x < 3 || x >= gw - 3) return false
        var firstWallY = -1
        val minSpan = (region.height * 0.35f).roundToInt().coerceAtLeast(12)
        for (y in region.y0 until region.y1) {
            val off = y * gw
            var hits = 0
            for (dx in -3..3) {
                if (!isGutter[off + x + dx]) hits++
            }
            if (hits >= 5) {
                if (firstWallY < 0) {
                    firstWallY = y
                } else if (y - firstWallY >= minSpan) {
                    return true
                }
            }
        }
        return false
    }

    private fun crossesVerticalWalls(
        region: GridRegion,
        y: Int,
        isGutter: BooleanArray,
        gw: Int,
        gh: Int,
    ): Boolean {
        if (y <= 0 || y >= gh - 1) return false
        var wallRuns = 0
        var inWall = false
        val prevOff = (y - 1) * gw
        val curOff = y * gw
        val nextOff = (y + 1) * gw
        for (x in region.x0 until region.x1) {
            val verticalStroke = !isGutter[prevOff + x] && !isGutter[curOff + x] && !isGutter[nextOff + x]
            if (verticalStroke) {
                if (!inWall) {
                    wallRuns++
                    inWall = true
                    if (wallRuns >= 2) return true
                }
            } else {
                inWall = false
            }
        }
        return false
    }

    private fun crossesHorizontalWalls(
        region: GridRegion,
        x: Int,
        isGutter: BooleanArray,
        gw: Int,
    ): Boolean {
        if (x <= 0 || x >= gw - 1) return false
        var wallRuns = 0
        var inWall = false
        for (y in region.y0 until region.y1) {
            val off = y * gw
            val horizStroke = !isGutter[off + x - 1] && !isGutter[off + x] && !isGutter[off + x + 1]
            if (horizStroke) {
                if (!inWall) {
                    wallRuns++
                    inWall = true
                    if (wallRuns >= 2) return true
                }
            } else {
                inWall = false
            }
        }
        return false
    }

    internal fun hasSubstantialContent(region: GridRegion, isGutter: BooleanArray, gw: Int): Boolean {
        var nonGutter = 0
        val needed = (region.area * 0.03f).roundToInt().coerceAtLeast(6)
        for (y in region.y0 until region.y1) {
            val off = y * gw
            for (x in region.x0 until region.x1) {
                if (!isGutter[off + x]) {
                    nonGutter++
                    if (nonGutter >= needed) return true
                }
            }
        }
        return false
    }

    private fun tightenRegion(region: GridRegion, isGutter: BooleanArray, gw: Int): GridRegion? {
        val rowMin = (region.width * 0.02f).roundToInt().coerceAtLeast(1)
        val colMin = (region.height * 0.02f).roundToInt().coerceAtLeast(1)

        var top = region.y0
        while (top < region.y1) {
            var c = 0
            val off = top * gw
            for (x in region.x0 until region.x1) if (!isGutter[off + x]) c++
            if (c >= rowMin) break
            top++
        }
        var bottom = region.y1
        while (bottom > top) {
            var c = 0
            val off = (bottom - 1) * gw
            for (x in region.x0 until region.x1) if (!isGutter[off + x]) c++
            if (c >= rowMin) break
            bottom--
        }
        if (bottom - top < 4) return null

        var left = region.x0
        while (left < region.x1) {
            var c = 0
            for (y in top until bottom) if (!isGutter[y * gw + left]) c++
            if (c >= colMin) break
            left++
        }
        var right = region.x1
        while (right > left) {
            var c = 0
            for (y in top until bottom) if (!isGutter[y * gw + right - 1]) c++
            if (c >= colMin) break
            right--
        }
        if (right - left < 4) return null
        return GridRegion(left, top, right, bottom)
    }
}
