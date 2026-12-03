package org.hello.reader.feature.reader

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import java.util.ArrayDeque
import java.util.IdentityHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.hello.reader.core.engine.smil.isChapterHeadingText

/**
 * Detects whether a line break at index [end] within [text] splits a word in half.
 *
 * True when:
 * - Both characters at [end - 1] and [end] are letters or digits, or
 * - The character at [end - 1] is a soft hyphen (U+00AD).
 *
 * Blank lines and whitespace-ending lines are not flagged.
 */
fun isMidWordBreak(text: String, end: Int): Boolean {
    if (end <= 0 || end >= text.length) return false
    val charBefore = text[end - 1]
    if (charBefore == '\u00AD') return true
    val charAfter = text[end]
    return charBefore.isLetterOrDigit() && charAfter.isLetterOrDigit()
}

/**
 * Shared helper for detecting chapter headings.
 * Evaluates heading criteria identically for whole-paragraph measurement and fragment rendering,
 * without conditioning on textOffset so continuation fragments match their measured layout.
 */
internal fun isChapterHeading(sentence: ReaderSentenceItem): Boolean {
    return sentence.isChapterStart && (
        (sentence.chapterTitle != null && sentence.text.trim().equals(sentence.chapterTitle.trim(), ignoreCase = true)) ||
        isChapterHeadingText(sentence.text)
    )
}

/**
 * Returns the effective [TextStyle] for [sentence], applying bold and 1.15x font size for chapter headings.
 */
internal fun effectiveReaderTextStyle(sentence: ReaderSentenceItem, baseStyle: TextStyle): TextStyle {
    return if (isChapterHeading(sentence)) {
        baseStyle.copy(
            fontWeight = FontWeight.Bold,
            fontSize = baseStyle.fontSize * 1.15f,
        )
    } else {
        baseStyle
    }
}

/** One measured line of a paragraph: its character span, rendered height in px, and mid-word flag. */
data class MeasuredLine(
    val start: Int,
    val end: Int,
    val height: Float,
    val endsMidWord: Boolean = false,
)

/** A contiguous run of one paragraph's lines (and/or inline/full-page image) that sits on a single page. */
data class PageFragment(val sentence: ReaderSentenceItem, val start: Int, val end: Int) {
    val text: String
        get() = if (start >= end || sentence.text.isEmpty()) "" else sentence.text.substring(start, end)
    val isParagraphStart: Boolean get() = start == 0
    val hasImage: Boolean get() = isParagraphStart && sentence.hasImage

    /** A paragraph's footnote button follows its last line, so only the fragment with that line has it. */
    val showsFootnote: Boolean get() = !sentence.footnoteText.isNullOrBlank() && end >= sentence.text.trimEnd().length
}

data class ReaderPage(val fragments: List<PageFragment>) {
    /** True when this page shows any part of [elementId]; used to follow narration across pages. */
    fun contains(elementId: String): Boolean = fragments.any { it.sentence.elementId == elementId }

    val isFullPageImagePage: Boolean
        get() = fragments.size == 1 && fragments[0].sentence.fillsPage

    val hasImages: Boolean
        get() = fragments.any { it.hasImage }
}

/** Two-page book spread for dual-page view on foldables and tablets. Left page is always even-aligned. */
data class ReaderSpread(
    val spreadIndex: Int,
    val leftPage: ReaderPage,
    val rightPage: ReaderPage? = null,
) {
    val leftPageIndex: Int get() = spreadIndex * 2
    val rightPageIndex: Int? get() = if (rightPage != null) spreadIndex * 2 + 1 else null

    fun contains(elementId: String): Boolean =
        leftPage.contains(elementId) || rightPage?.contains(elementId) == true
}

/**
 * Precomputed index mapping element IDs to their page locations and character spans.
 *
 * Built once per pagination result in O(total fragments) so that hot-path lookups
 * during audio playback (tick ~200ms) are O(1) for unsplit elements and O(k) for
 * elements split across k pages, avoiding a full O(total pages) scan on every tick.
 */
class NarrationPageIndex(pages: List<ReaderPage>) {

    data class Span(val pageIndex: Int, val charCount: Int)

    private val elementSpans: Map<String, List<Span>>

    init {
        val map = mutableMapOf<String, MutableList<Span>>()
        for ((pageIndex, page) in pages.withIndex()) {
            for (fragment in page.fragments) {
                val elementId = fragment.sentence.elementId
                val charCount = fragment.end - fragment.start
                map.getOrPut(elementId) { mutableListOf() }.add(Span(pageIndex, charCount))
            }
        }
        elementSpans = map
    }

    /** Index of the first page showing [elementId], or null if it isn't on any page. */
    fun pageOf(elementId: String?): Int? {
        if (elementId == null) return null
        return elementSpans[elementId]?.firstOrNull()?.pageIndex
    }

    /**
     * Index of the page showing the narration character at [progress] (0..1) within [elementId].
     *
     * For an unsplit element, returns the same page as [pageOf].
     * For an element split across multiple pages, resolves which page holds the character
     * at [progress] * totalCharacters.
     * Returns null if [elementId] is null or not found on any page.
     */
    fun pageForNarration(elementId: String?, progress: Float): Int? {
        if (elementId == null) return null
        val spans = elementSpans[elementId] ?: return null
        if (spans.isEmpty()) return null
        if (spans.size == 1) return spans[0].pageIndex

        val totalChars = spans.sumOf { it.charCount }
        if (totalChars <= 0) return spans[0].pageIndex

        val clampedProgress = progress.coerceIn(0f, 1f)
        val targetChar = (clampedProgress * totalChars).toInt().coerceIn(0, totalChars - 1)

        var accumulated = 0
        for (span in spans) {
            accumulated += span.charCount
            if (targetChar < accumulated) {
                return span.pageIndex
            }
        }
        return spans.last().pageIndex
    }
}

/**
 * Greedy line-level pagination: paragraphs flow onto a page line by line, and a
 * paragraph taller than the remaining space is split at a line boundary, so no
 * line is ever clipped and pages never start with blank space.
 *
 * [measure] lays a paragraph out at the page's text width and reports its
 * lines; it is a parameter so this stays pure and JVM-testable.
 */
object ReaderPaginator {

    /** Reserved height in pixels per rendered block on a page to avoid rounding-induced vertical clipping. */
    const val PER_BLOCK_HEIGHT_RESERVE_PX = 1f

    private data class PlacedLine(
        val sentence: ReaderSentenceItem,
        val line: MeasuredLine,
        val gap: Float,
    )

    /**
     * Measures layout lines for [sentences] in parallel across up to [maxWorkers] coroutines on [Dispatchers.Default].
     *
     * [measureChunk] is invoked per worker coroutine with a slice of sentences and returns
     * the measured lines for each sentence in that chunk in the same order.
     */
    suspend fun measureSentencesParallel(
        sentences: List<ReaderSentenceItem>,
        maxWorkers: Int = minOf(4, Runtime.getRuntime().availableProcessors()).coerceAtLeast(1),
        measureChunk: (sentences: List<ReaderSentenceItem>) -> List<List<MeasuredLine>>,
    ): List<List<MeasuredLine>> {
        if (sentences.isEmpty()) return emptyList()
        val workerCount = maxWorkers.coerceIn(1, sentences.size)
        if (workerCount == 1) {
            return measureChunk(sentences)
        }
        val chunkSize = (sentences.size + workerCount - 1) / workerCount
        val chunks = sentences.chunked(chunkSize)
        return coroutineScope {
            chunks.map { chunk ->
                async(Dispatchers.Default) {
                    measureChunk(chunk)
                }
            }.awaitAll().flatten()
        }
    }

    /**
     * Parallel pagination pipeline:
     * 1. Filters out blank sentences before measuring so blank sentences never trigger measuring
     *    and never shift indices.
     * 2. Measures layout lines for non-blank sentences in parallel across up to [maxWorkers] coroutines on [Dispatchers.Default].
     * 3. Indexes measured lines by sentence object identity ([java.util.IdentityHashMap]).
     * 4. Runs sequential greedy pagination ([paginate]) looking lines up by sentence identity.
     */
    suspend fun paginateParallel(
        sentences: List<ReaderSentenceItem>,
        pageHeightPx: Float,
        paragraphSpacingPx: Float,
        maxWorkers: Int = minOf(4, Runtime.getRuntime().availableProcessors()).coerceAtLeast(1),
        measureChunk: (sentences: List<ReaderSentenceItem>) -> List<List<MeasuredLine>>,
    ): List<ReaderPage> {
        if (pageHeightPx <= 0f || sentences.isEmpty()) return emptyList()
        val nonBlank = sentences.filter { it.hasContent }
        if (nonBlank.isEmpty()) return emptyList()

        val measured = measureSentencesParallel(nonBlank, maxWorkers, measureChunk)
        val measuredMap = java.util.IdentityHashMap<ReaderSentenceItem, List<MeasuredLine>>(nonBlank.size)
        for (i in nonBlank.indices) {
            measuredMap[nonBlank[i]] = measured[i]
        }

        return paginate(sentences, pageHeightPx, paragraphSpacingPx) { sentence ->
            measuredMap[sentence] ?: emptyList()
        }
    }

    fun paginate(
        sentences: List<ReaderSentenceItem>,
        pageHeight: Float,
        paragraphSpacing: Float,
        measure: (ReaderSentenceItem) -> List<MeasuredLine>,
    ): List<ReaderPage> {
        require(pageHeight > 0f) { "pageHeight must be positive" }
        val pages = mutableListOf<ReaderPage>()
        val linesOnPage = mutableListOf<PlacedLine>()
        var used = 0f
        var currentBlockCount = 0

        fun flushPage() {
            if (linesOnPage.isEmpty()) return
            val fragments = mutableListOf<PageFragment>()
            var currentSentence = linesOnPage.first().sentence
            var fragmentStart = linesOnPage.first().line.start
            var fragmentEnd = linesOnPage.first().line.end

            for (i in 1 until linesOnPage.size) {
                val placed = linesOnPage[i]
                if (placed.sentence === currentSentence) {
                    fragmentEnd = placed.line.end
                } else {
                    fragments += PageFragment(currentSentence, fragmentStart, fragmentEnd)
                    currentSentence = placed.sentence
                    fragmentStart = placed.line.start
                    fragmentEnd = placed.line.end
                }
            }
            fragments += PageFragment(currentSentence, fragmentStart, fragmentEnd)
            pages += ReaderPage(fragments)
            linesOnPage.clear()
            used = 0f
            currentBlockCount = 0
        }

        val pendingLines = ArrayDeque<Pair<ReaderSentenceItem, MeasuredLine>>()
        var previousHref: String? = null

        for (sentence in sentences) {
            if (!sentence.hasContent) continue

            if (sentence.fillsPage) {
                if (linesOnPage.isNotEmpty() || pendingLines.isNotEmpty()) {
                    flushPage()
                }
                val measured = measure(sentence).filter { it.end > it.start || it.height > 0f }
                if (measured.isNotEmpty()) {
                    for (line in measured) {
                        linesOnPage += PlacedLine(sentence, line, 0f)
                    }
                } else {
                    linesOnPage += PlacedLine(sentence, MeasuredLine(0, sentence.text.length, pageHeight), 0f)
                }
                flushPage()
                previousHref = sentence.textHref
                continue
            }

            val isNewDocument = previousHref != null && sentence.textHref != previousHref
            val isNewChapter = isNewDocument || (previousHref != null && sentence.isChapterStart)
            previousHref = sentence.textHref

            if (isNewChapter && (linesOnPage.isNotEmpty() || pendingLines.isNotEmpty())) {
                val hasBodyText = linesOnPage.any { placed ->
                    (!placed.sentence.isChapterStart && !isChapterHeadingText(placed.sentence.text)) || placed.sentence.hasImage
                }
                if (hasBodyText || isNewDocument) {
                    flushPage()
                }
            }

            val measured = measure(sentence).filter { it.end > it.start || (sentence.hasImage && it.height > 0f) }
            for (line in measured) {
                pendingLines.add(sentence to line)
            }

            while (pendingLines.isNotEmpty()) {
                val (itemSentence, line) = pendingLines.removeFirst()

                val isNewBlock = linesOnPage.isEmpty() || linesOnPage.last().sentence !== itemSentence
                val gap = if (linesOnPage.isEmpty()) 0f else if (isNewBlock) paragraphSpacing else 0f
                val needed = gap + line.height
                val nextBlockCount = if (isNewBlock) currentBlockCount + 1 else currentBlockCount
                val reserve = nextBlockCount * PER_BLOCK_HEIGHT_RESERVE_PX

                if (used + needed + reserve > pageHeight && linesOnPage.isNotEmpty()) {
                    // Line does not fit on current page. Push line back onto pending queue for next page.
                    pendingLines.addFirst(itemSentence to line)

                    // If the page's last line ends mid-word, move it to next page too (repeating for mid-word chain),
                    // unless doing so would leave the page completely empty.
                    while (linesOnPage.size > 1 && linesOnPage.last().line.endsMidWord) {
                        val moved = linesOnPage.removeAt(linesOnPage.lastIndex)
                        used -= (moved.gap + moved.line.height)
                        pendingLines.addFirst(moved.sentence to moved.line)
                    }

                    flushPage()
                } else {
                    linesOnPage += PlacedLine(itemSentence, line, gap)
                    used += needed
                    currentBlockCount = nextBlockCount
                }
            }
        }

        flushPage()
        return pages
    }

    /** Index of the page showing [elementId], or null if it isn't on any page. */
    fun pageOf(pages: List<ReaderPage>, elementId: String?): Int? =
        NarrationPageIndex(pages).pageOf(elementId)

    /**
     * Index of the page showing the narration character at [progress] (0..1) within [elementId].
     *
     * For an unsplit element, returns the same page as [pageOf].
     * For an element split across multiple pages, collects its fragments in page order and resolves
     * which page holds the character at [progress] * totalCharacters.
     * Returns null if [elementId] is null or not found on any page.
     */
    fun pageForNarration(pages: List<ReaderPage>, elementId: String?, progress: Float): Int? =
        NarrationPageIndex(pages).pageForNarration(elementId, progress)

    /** Number of spreads for the given page count: always ceil(pageCount / 2). */
    fun spreadCount(pageCount: Int): Int = if (pageCount <= 0) 0 else (pageCount + 1) / 2

    /** Spread index showing [elementId], or null if not found. */
    fun spreadOf(pages: List<ReaderPage>, elementId: String?): Int? {
        val pageIndex = pageOf(pages, elementId) ?: return null
        return pageIndex / 2
    }

    /** Groups pages into two-page spreads: left page is always even-aligned (`spreadIndex * 2`). */
    fun buildSpreads(pages: List<ReaderPage>): List<ReaderSpread> {
        if (pages.isEmpty()) return emptyList()
        val count = spreadCount(pages.size)
        return (0 until count).map { spreadIndex ->
            ReaderSpread(
                spreadIndex = spreadIndex,
                leftPage = pages[spreadIndex * 2],
                rightPage = pages.getOrNull(spreadIndex * 2 + 1),
            )
        }
    }
}
