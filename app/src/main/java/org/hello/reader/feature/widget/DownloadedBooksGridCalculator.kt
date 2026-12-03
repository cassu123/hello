package org.hello.reader.feature.widget

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.min

data class GridCalculationResult(
    val columns: Int,
    val rows: Int,
    val tileWidth: Dp,
    val tileHeight: Dp,
    val showHeader: Boolean,
    val maxVisibleBooks: Int,
    val isEmpty: Boolean,
)

object DownloadedBooksGridCalculator {

    const val ASPECT_RATIO = 1.5f // 2:3 width to height
    val HORIZONTAL_PADDING = 16.dp // 8dp on each side from outer Column
    val VERTICAL_PADDING = 16.dp // 8dp on top & bottom from outer Column
    val HEADER_HEIGHT = 32.dp
    val GAP = 8.dp

    fun compute(
        width: Dp,
        height: Dp,
        bookCount: Int,
        isLarge: Boolean = width >= 280.dp && height >= 180.dp,
    ): GridCalculationResult {
        val showHeader = isLarge
        if (bookCount <= 0) {
            return GridCalculationResult(
                columns = 1,
                rows = 1,
                tileWidth = 0.dp,
                tileHeight = 0.dp,
                showHeader = showHeader,
                maxVisibleBooks = 0,
                isEmpty = true,
            )
        }

        val contentWidth = (width - HORIZONTAL_PADDING).coerceAtLeast(0.dp)
        val contentHeight = (height - VERTICAL_PADDING - (if (showHeader) HEADER_HEIGHT else 0.dp)).coerceAtLeast(0.dp)

        if (contentWidth <= 0.dp || contentHeight <= 0.dp) {
            return GridCalculationResult(
                columns = 1,
                rows = 1,
                tileWidth = 0.dp,
                tileHeight = 0.dp,
                showHeader = showHeader,
                maxVisibleBooks = 0,
                isEmpty = true,
            )
        }

        // To fit at least one row of 56dp (56 * 1.5 = 84dp), contentHeight needs >= 84dp.
        // For 2 rows of 56dp tiles + 8dp gap: 2 * 84 + 8 = 176dp.
        // For 3 rows of 56dp tiles + 16dp gaps: 3 * 84 + 16 = 268dp.
        val maxRows = when {
            contentHeight < 176.dp -> 1
            contentHeight < 260.dp -> 2
            else -> 3
        }

        var bestResult: GridCalculationResult? = null
        var bestScore = -1f

        for (r in 1..maxRows) {
            val totalGapsHeight = GAP * (r - 1)
            val availHeight = contentHeight - totalGapsHeight
            if (availHeight <= 0.dp) continue
            val maxTileHeightFromHeight = availHeight / r

            val maxCols = min(bookCount, 5).coerceAtLeast(1)
            for (c in 1..maxCols) {
                val totalGapsWidth = GAP * (c - 1)
                val availWidth = contentWidth - totalGapsWidth
                if (availWidth <= 0.dp) continue
                val maxTileWidthFromWidth = availWidth / c

                // Width-limited height: maxTileWidthFromWidth * ASPECT_RATIO
                val heightLimitedByWidth = maxTileWidthFromWidth * ASPECT_RATIO

                // tileHeight = min(height-limited, width-limited incl. spacing)
                val tileHeight = if (maxTileHeightFromHeight < heightLimitedByWidth) {
                    maxTileHeightFromHeight
                } else {
                    heightLimitedByWidth
                }
                // tileWidth = tileHeight * 2 / 3
                val tileWidth = (tileHeight.value / ASPECT_RATIO).coerceAtMost(maxTileWidthFromWidth.value).dp

                // In compact single-row and multi-row widgets: require tileWidth >= 56dp unless c == 1
                if (c > 1 && tileWidth < 56.dp) continue

                val capacity = c * r
                val visible = min(bookCount, capacity)

                val tileArea = tileWidth.value * tileHeight.value
                val gridHeight = tileHeight * r + totalGapsHeight
                val heightUtil = (gridHeight.value / contentHeight.value).coerceIn(0f, 1f)

                // Choose layout with largest tile that FITS, prioritizing visible books
                val allShownBonus = if (visible == bookCount) 50_000f else 0f
                val score = allShownBonus + visible * 10_000f + tileArea * 2f + (if (maxRows == 1) heightUtil * 1_000f else 0f)

                if (score > bestScore) {
                    bestScore = score
                    bestResult = GridCalculationResult(
                        columns = c,
                        rows = r,
                        tileWidth = tileWidth,
                        tileHeight = tileHeight,
                        showHeader = showHeader,
                        maxVisibleBooks = visible,
                        isEmpty = false,
                    )
                }
            }
        }

        return bestResult ?: run {
            val h = min(contentHeight.value, contentWidth.value * ASPECT_RATIO).dp
            val w = (h.value / ASPECT_RATIO).dp
            GridCalculationResult(
                columns = 1,
                rows = 1,
                tileWidth = w,
                tileHeight = h,
                showHeader = showHeader,
                maxVisibleBooks = 1,
                isEmpty = false,
            )
        }
    }
}
