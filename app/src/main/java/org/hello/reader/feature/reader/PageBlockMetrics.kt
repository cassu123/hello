package org.hello.reader.feature.reader

import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.ceil

/*
 * Heights of what a page holds besides lines of text. Pagination measures with these and the page
 * draws with them: anything drawn at another height pushes the last lines off the page.
 */

internal val FootnoteChipTextSize = 11.sp
internal val FootnoteChipLineHeight = 16.sp
internal val FootnoteChipGap = 4.dp
internal val FootnoteChipPadding = 4.dp

/** The footnote button with the gap above it. */
internal fun footnoteChipHeightPx(density: Density): Float = with(density) {
    ceil(FootnoteChipLineHeight.toPx() + FootnoteChipPadding.toPx() * 2) + ceil(FootnoteChipGap.toPx())
}

/** How tall an image may be among text. Sharing a paragraph with words leaves room for them. */
internal fun inlineImageMaxHeightPx(sentence: ReaderSentenceItem, pageMaxPx: Float): Float =
    if (sentence.text.isBlank()) pageMaxPx else pageMaxPx * 0.7f

/** An inline image's height at [widthPx], treating book image pixels as dp at [density]. */
internal fun inlineImageHeightPx(
    sentence: ReaderSentenceItem,
    widthPx: Float,
    maxPx: Float?,
    unknownSizePx: Float,
    density: Float = 1f,
): Float {
    val w = sentence.imageWidth
    val h = sentence.imageHeight
    val natural = if (w != null && h != null && w > 0 && h > 0 && widthPx > 0f) {
        minOf(widthPx, w * density.coerceAtLeast(1f)) * (h.toFloat() / w)
    } else {
        unknownSizePx
    }
    return ceil(maxPx?.let { minOf(natural, it) } ?: natural).coerceAtLeast(1f)
}
