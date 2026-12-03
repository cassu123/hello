package org.hello.reader.feature.widget

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadedBooksGridCalculatorTest {

    @Test
    fun testEmptyBooksReturnsEmptyResult() {
        val result = DownloadedBooksGridCalculator.compute(
            width = 300.dp,
            height = 240.dp,
            bookCount = 0,
            isLarge = true,
        )
        assertTrue(result.isEmpty)
        assertEquals(0, result.maxVisibleBooks)
        assertTrue(result.showHeader)
    }

    @Test
    fun testThreeBooksOnLargeWidgetScalesCoversUp() {
        val result = DownloadedBooksGridCalculator.compute(
            width = 300.dp,
            height = 240.dp,
            bookCount = 3,
            isLarge = true,
        )
        assertFalse(result.isEmpty)
        assertEquals(3, result.columns)
        assertEquals(1, result.rows)
        assertEquals(3, result.maxVisibleBooks)
        assertTrue(result.showHeader)
        // Check tile width is scaled up (> 70.dp)
        assertTrue("Tile width should scale up, was ${result.tileWidth}", result.tileWidth > 70.dp)
        assertTrue("Tile height should scale up, was ${result.tileHeight}", result.tileHeight > 100.dp)
    }

    @Test
    fun testSingleBookScalesToHeroTile() {
        val result = DownloadedBooksGridCalculator.compute(
            width = 300.dp,
            height = 240.dp,
            bookCount = 1,
            isLarge = true,
        )
        assertFalse(result.isEmpty)
        assertEquals(1, result.columns)
        assertEquals(1, result.rows)
        assertEquals(1, result.maxVisibleBooks)
        assertTrue("Hero tile width should be large, was ${result.tileWidth}", result.tileWidth > 100.dp)
    }

    @Test
    fun testManyBooksFillsMultipleColumns() {
        val result = DownloadedBooksGridCalculator.compute(
            width = 300.dp,
            height = 240.dp,
            bookCount = 12,
            isLarge = true,
        )
        assertFalse(result.isEmpty)
        assertTrue("Should have at least 4 columns, was ${result.columns}", result.columns >= 4)
        assertTrue("Should show multiple books, was ${result.maxVisibleBooks}", result.maxVisibleBooks >= 6)
    }

    @Test
    fun testCompactWidgetNoHeader() {
        val result = DownloadedBooksGridCalculator.compute(
            width = 240.dp,
            height = 110.dp,
            bookCount = 3,
            isLarge = false,
        )
        assertFalse(result.isEmpty)
        assertFalse(result.showHeader)
        assertEquals(3, result.columns)
        assertEquals(1, result.rows)
    }

    @Test
    fun testTwelveBooksInFourByTwoBoxMaximizesTileHeight() {
        val widgetWidth = 280.dp
        val widgetHeight = 110.dp
        val contentHeight = widgetHeight - DownloadedBooksGridCalculator.VERTICAL_PADDING

        val result = DownloadedBooksGridCalculator.compute(
            width = widgetWidth,
            height = widgetHeight,
            bookCount = 12,
            isLarge = false,
        )

        assertFalse(result.isEmpty)
        assertFalse(result.showHeader)
        assertEquals("Must be 1 row in 4x2 box", 1, result.rows)
        assertTrue("Min tile width must be >= 56dp, was ${result.tileWidth}", result.tileWidth >= 56.dp)

        val heightUtilization = result.tileHeight.value / contentHeight.value
        assertTrue(
            "Tile height must use >=85% of content height (was ${heightUtilization * 100}%, tileHeight=${result.tileHeight}, contentHeight=$contentHeight)",
            heightUtilization >= 0.85f,
        )
    }

    @Test
    fun testPropertyAcrossBoxSizesAndBookCountsNoOverflow() {
        val boxSizes = listOf(
            110.dp to 110.dp,
            180.dp to 110.dp,
            280.dp to 110.dp,
            280.dp to 180.dp,
            350.dp to 350.dp,
            140.dp to 110.dp, // real 2x2 cell size
        )

        for ((w, h) in boxSizes) {
            val isLarge = w >= 280.dp && h >= 180.dp
            for (count in 1..30) {
                val result = DownloadedBooksGridCalculator.compute(
                    width = w,
                    height = h,
                    bookCount = count,
                    isLarge = isLarge,
                )

                val contentW = (w - DownloadedBooksGridCalculator.HORIZONTAL_PADDING).coerceAtLeast(0.dp)
                val contentH = (h - DownloadedBooksGridCalculator.VERTICAL_PADDING - (if (result.showHeader) DownloadedBooksGridCalculator.HEADER_HEIGHT else 0.dp)).coerceAtLeast(0.dp)

                val cols = result.columns
                val rows = result.rows
                val tileW = result.tileWidth
                val tileH = result.tileHeight
                val gap = DownloadedBooksGridCalculator.GAP
                val vis = result.maxVisibleBooks

                // Assert 1: cols * tileW + (cols - 1) * gap <= contentW (no width overflow)
                val widthUsed = tileW * cols + gap * (cols - 1)
                assertTrue(
                    "Width overflow at size ${w}x${h}, count=$count: used=$widthUsed > contentW=$contentW (cols=$cols, tileW=$tileW)",
                    widthUsed.value <= contentW.value + 0.001f,
                )

                // Assert 2: rows * tileH + (rows - 1) * gap <= contentH (no height overflow)
                val heightUsed = tileH * rows + gap * (rows - 1)
                assertTrue(
                    "Height overflow at size ${w}x${h}, count=$count: used=$heightUsed > contentH=$contentH (rows=$rows, tileH=$tileH)",
                    heightUsed.value <= contentH.value + 0.001f,
                )

                // Assert 3: tileW >= 56dp OR the count is reduced to what fits
                val fitsMinTileWidth = tileW >= 56.dp
                val countReduced = vis < count
                val singleTileNarrowBox = (cols == 1 && contentW < 56.dp)
                assertTrue(
                    "Tile width must be >= 56dp OR count reduced to what fits at size ${w}x${h}, count=$count: tileW=$tileW, vis=$vis",
                    fitsMinTileWidth || countReduced || singleTileNarrowBox,
                )
            }
        }
    }

    @Test
    fun testMutationDroppingWidthCapFailsConstraint() {
        // Mutation check: If the solver drops the width cap and only considers height-limited tileHeight:
        // For box 140x110 (contentW=124dp, contentH=94dp) with 3 books:
        val contentW = 140.dp - DownloadedBooksGridCalculator.HORIZONTAL_PADDING
        val contentH = 110.dp - DownloadedBooksGridCalculator.VERTICAL_PADDING
        val gap = DownloadedBooksGridCalculator.GAP

        // Height-limited tile height without width cap
        val unconstrainedTileH = contentH
        val unconstrainedTileW = (unconstrainedTileH.value / DownloadedBooksGridCalculator.ASPECT_RATIO).dp

        // If 2 columns were chosen without width capping:
        val mutatedCols = 2
        val mutatedWidthUsed = unconstrainedTileW * mutatedCols + gap * (mutatedCols - 1)
        // Verify this mutation overflows width
        assertTrue(
            "Dropping width cap must cause width overflow",
            mutatedWidthUsed > contentW,
        )

        // Verify that the actual solver DOES enforce width capping and avoids overflow:
        val actualResult = DownloadedBooksGridCalculator.compute(
            width = 140.dp,
            height = 110.dp,
            bookCount = 3,
            isLarge = false,
        )
        val actualWidthUsed = actualResult.tileWidth * actualResult.columns + gap * (actualResult.columns - 1)
        assertTrue(
            "Actual solver with width cap must fit within contentW (used=$actualWidthUsed, contentW=$contentW)",
            actualWidthUsed.value <= contentW.value + 0.001f,
        )
    }
}
