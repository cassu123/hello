package org.hello.reader.feature.reader

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.hello.reader.core.model.ReaderSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Android instrumentation test verifying that in paginated mode, rendered fragments match
 * measured paragraph layouts without line drift or page overflow at large font sizes.
 */
@RunWith(AndroidJUnit4::class)
class ReaderFragmentLayoutTest {

    private val sampleParagraphs = listOf(
        "Call me Ishmael. Some years ago—never mind how long precisely—having little or no money in my purse, and nothing particular to interest me on shore, I thought I would sail about a little and see the watery part of the world.",
        "It is a way I have of driving off the spleen and regulating the circulation. Whenever I find myself growing grim about the mouth; whenever it is a damp, drizzly November in my soul; whenever I find myself involuntarily pausing before coffin warehouses, and bringing up the rear of every funeral I meet.",
        "And especially whenever my hypos get such an upper hand of me, that it requires a strong moral principle to prevent me from deliberately stepping into the street, and methodically knocking people's hats off—then, I account it high time to get to sea as soon as I can.",
        "This is my substitute for pistol and ball. With a philosophical flourish Cato throws himself upon his sword; I quietly take to the ship. There is nothing surprising in this. If they but knew it, almost all men in their degree, some time or other, cherish very nearly the same feelings towards the ocean with me.",
    )

    @Test
    fun testFragmentLayoutMatchesMeasurementAtLargeFontJustified() {
        verifyFragmentLayout(isJustified = true)
    }

    @Test
    fun testFragmentLayoutMatchesMeasurementAtLargeFontNonJustified() {
        verifyFragmentLayout(isJustified = false)
    }

    private fun verifyFragmentLayout(isJustified: Boolean) {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val density = Density(context)
        val resolver = createFontFamilyResolver(context)
        val measurer = TextMeasurer(resolver, density, LayoutDirection.Ltr)

        // Large font size (200% scale = 36sp) on a narrow column (320px)
        val settings = ReaderSettings(
            fontScalePercent = 200,
            textJustified = isJustified,
            lineHeightMultiplier = 1.5f,
        )
        val baseStyle = readerTextStyle(settings, Color.Black, FontFamily.Default)
        val textWidthPx = 320
        val pageHeightPx = 650f
        val paragraphSpacingPx = 20f

        val sentences = sampleParagraphs.mapIndexed { index, text ->
            ReaderSentenceItem(
                elementId = "p_$index",
                textHref = "chapter1.xhtml",
                text = text,
                clipBeginMs = 0L,
                clipEndMs = 0L,
                isChapterStart = (index == 0),
                chapterTitle = if (index == 0) "Moby Dick" else null,
            )
        }

        // Measure sentences with real TextMeasurer
        val sentenceLineMap = mutableMapOf<ReaderSentenceItem, List<MeasuredLine>>()
        for (sentence in sentences) {
            val style = effectiveReaderTextStyle(sentence, baseStyle)
            val layout = measurer.measure(
                text = AnnotatedString(sentence.text),
                style = style,
                constraints = Constraints(maxWidth = textWidthPx),
            )
            val lines = (0 until layout.lineCount).map { line ->
                val start = layout.getLineStart(line)
                val end = layout.getLineEnd(line)
                MeasuredLine(
                    start = start,
                    end = end,
                    height = layout.getLineBottom(line) - layout.getLineTop(line),
                    endsMidWord = isMidWordBreak(sentence.text, end),
                )
            }
            sentenceLineMap[sentence] = lines
        }

        val pages = ReaderPaginator.paginate(
            sentences = sentences,
            pageHeight = pageHeightPx,
            paragraphSpacing = paragraphSpacingPx,
            measure = { sentenceLineMap[it] ?: emptyList() },
        )

        assertTrue("Expected pagination to produce multiple pages", pages.size > 1)

        // Verify each page:
        // 1. Re-measure every fragment individually using TextMeasurer
        // 2. Line count of the fragment when measured alone must match the measured line count
        // 3. Drawn height of each page must fit within pageHeightPx
        for ((pageIndex, page) in pages.withIndex()) {
            var drawnPageHeight = 0f

            for ((fragmentIndex, fragment) in page.fragments.withIndex()) {
                val fragmentStyle = effectiveReaderTextStyle(fragment.sentence, baseStyle)
                val fragmentLayout = measurer.measure(
                    text = AnnotatedString(fragment.text),
                    style = fragmentStyle,
                    constraints = Constraints(maxWidth = textWidthPx),
                )

                // Count lines in the sentence that correspond to this fragment
                val fullSentenceLines = sentenceLineMap[fragment.sentence] ?: emptyList()
                val expectedLines = fullSentenceLines.filter { it.start >= fragment.start && it.end <= fragment.end }

                assertEquals(
                    "Page $pageIndex fragment $fragmentIndex line count must match measured slice line count",
                    expectedLines.size,
                    fragmentLayout.lineCount,
                )

                val fragmentHeight = fragmentLayout.size.height.toFloat()
                val gap = if (fragmentIndex == 0) 0f else paragraphSpacingPx
                drawnPageHeight += gap + fragmentHeight
            }

            assertTrue(
                "Page $pageIndex drawn height ($drawnPageHeight px) must fit within pageHeight ($pageHeightPx px)",
                drawnPageHeight <= pageHeightPx,
            )
        }
    }
}
