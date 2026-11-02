package org.hello.reader.feature.reader

import androidx.compose.ui.unit.sp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderPaginatorTest {

    private fun sentence(id: String, lineCount: Int) =
        ReaderSentenceItem(id, "ch.xhtml", "x".repeat(lineCount * 10), 0L, 0L)

    /** Every line is 10 chars and 20px tall. */
    private val measure: (ReaderSentenceItem) -> List<MeasuredLine> = { s ->
        (0 until s.text.length / 10).map { MeasuredLine(it * 10, it * 10 + 10, 20f) }
    }

    private fun shape(pages: List<ReaderPage>) =
        pages.map { page -> page.fragments.map { "${it.sentence.elementId}:${it.start}-${it.end}" } }

    @Test
    fun `paragraphs that fit share a page with spacing between them`() {
        // 2 lines (40) + spacing 10 + 2 lines (40) = 90 <= 100
        val pages = ReaderPaginator.paginate(listOf(sentence("a", 2), sentence("b", 2)), 100f, 10f, measure)
        assertEquals(listOf(listOf("a:0-20", "b:0-20")), shape(pages))
    }

    @Test
    fun `a paragraph is split at a line boundary when it overflows`() {
        // a: 3 lines (60). b: spacing 10 + 1 line = 90, + 1 more line = 110 > 100 -> split.
        val pages = ReaderPaginator.paginate(listOf(sentence("a", 3), sentence("b", 3)), 100f, 10f, measure)
        assertEquals(listOf(listOf("a:0-30", "b:0-10"), listOf("b:10-30")), shape(pages))
        assertEquals(true, pages[0].fragments[1].isParagraphStart)
        assertEquals(false, pages[1].fragments[0].isParagraphStart)
    }

    @Test
    fun `a paragraph taller than several pages spans them without empty pages`() {
        val pages = ReaderPaginator.paginate(listOf(sentence("long", 12)), 105f, 10f, measure)
        // 5 lines of 20px per 100px page (+ 1px reserve <= 105px).
        assertEquals(listOf(listOf("long:0-50"), listOf("long:50-100"), listOf("long:100-120")), shape(pages))
    }

    @Test
    fun `spacing never pushes a lone paragraph start onto an otherwise empty page`() {
        // a fills 100px (+ 1px reserve <= 105px). b must start at the top of page 2 with no leading gap counted.
        val pages = ReaderPaginator.paginate(listOf(sentence("a", 5), sentence("b", 5)), 105f, 10f, measure)
        assertEquals(listOf(listOf("a:0-50"), listOf("b:0-50")), shape(pages))
    }

    @Test
    fun `a single line taller than the page still gets its own page`() {
        val pages = ReaderPaginator.paginate(listOf(sentence("a", 1)), 10f, 0f, measure)
        assertEquals(listOf(listOf("a:0-10")), shape(pages))
    }

    @Test
    fun `empty input and empty paragraphs produce no pages`() {
        assertEquals(emptyList<ReaderPage>(), ReaderPaginator.paginate(emptyList(), 100f, 0f, measure))
        assertEquals(emptyList<ReaderPage>(), ReaderPaginator.paginate(listOf(sentence("e", 0)), 100f, 0f, measure))
    }

    @Test
    fun `pageOf finds the page showing a sentence`() {
        val pages = ReaderPaginator.paginate(listOf(sentence("a", 5), sentence("b", 5)), 100f, 10f, measure)
        assertEquals(1, ReaderPaginator.pageOf(pages, "b"))
        assertNull(ReaderPaginator.pageOf(pages, "zzz"))
        assertNull(ReaderPaginator.pageOf(pages, null))
    }

    @Test
    fun `a chapter boundary breaks onto a fresh page even if there is room remaining`() {
        val ch1 = ReaderSentenceItem("c1", "chapter1.xhtml", "x".repeat(20), 0L, 0L)
        val ch2 = ReaderSentenceItem("c2", "chapter2.xhtml", "y".repeat(20), 0L, 0L)
        val pages = ReaderPaginator.paginate(listOf(ch1, ch2), 100f, 10f, measure)
        assertEquals(listOf(listOf("c1:0-20"), listOf("c2:0-20")), shape(pages))
    }

    @Test
    fun `consecutive chapter headings share the chapter page rather than orphaning the first heading`() {
        val partHeader = ReaderSentenceItem("h1", "ch.xhtml", "Part One  ", 0L, 0L, isChapterStart = true)
        val chapterHeader = ReaderSentenceItem("h2", "ch.xhtml", "Chapter 1 ", 0L, 0L, isChapterStart = true)
        val bodyText = ReaderSentenceItem("p1", "ch.xhtml", "Body paragraph text.", 0L, 0L, isChapterStart = false)
        val pages = ReaderPaginator.paginate(listOf(partHeader, chapterHeader, bodyText), 105f, 10f, measure)
        assertEquals(1, pages.size)
        assertEquals(listOf("h1:0-10", "h2:0-10", "p1:0-20"), shape(pages)[0])
    }

    @Test
    fun `spreadCount correctly calculates ceil half page count`() {
        assertEquals(0, ReaderPaginator.spreadCount(0))
        assertEquals(1, ReaderPaginator.spreadCount(1))
        assertEquals(1, ReaderPaginator.spreadCount(2))
        assertEquals(2, ReaderPaginator.spreadCount(3))
        assertEquals(2, ReaderPaginator.spreadCount(4))
        assertEquals(3, ReaderPaginator.spreadCount(5))
    }

    @Test
    fun `buildSpreads ensures left page is always even-aligned and pairs right page`() {
        val s1 = sentence("s1", 5)
        val s2 = sentence("s2", 5)
        val s3 = sentence("s3", 5)
        val s4 = sentence("s4", 5)
        val s5 = sentence("s5", 5)
        // Each sentence fills one page (5 lines of 20px + 1px reserve <= 105px)
        val pages = ReaderPaginator.paginate(listOf(s1, s2, s3, s4, s5), 105f, 0f, measure)
        assertEquals(5, pages.size)

        val spreads = ReaderPaginator.buildSpreads(pages)
        assertEquals(3, spreads.size)

        // Spread 0: pages 0 and 1
        assertEquals(0, spreads[0].spreadIndex)
        assertEquals(0, spreads[0].leftPageIndex)
        assertEquals(1, spreads[0].rightPageIndex)
        assertEquals(pages[0], spreads[0].leftPage)
        assertEquals(pages[1], spreads[0].rightPage)
        assertEquals(true, spreads[0].contains("s1"))
        assertEquals(true, spreads[0].contains("s2"))
        assertEquals(false, spreads[0].contains("s3"))

        // Spread 1: pages 2 and 3
        assertEquals(1, spreads[1].spreadIndex)
        assertEquals(2, spreads[1].leftPageIndex)
        assertEquals(3, spreads[1].rightPageIndex)
        assertEquals(pages[2], spreads[1].leftPage)
        assertEquals(pages[3], spreads[1].rightPage)
        assertEquals(true, spreads[1].contains("s3"))
        assertEquals(true, spreads[1].contains("s4"))

        // Spread 2: page 4 (odd total, right page is null)
        assertEquals(2, spreads[2].spreadIndex)
        assertEquals(4, spreads[2].leftPageIndex)
        assertNull(spreads[2].rightPageIndex)
        assertEquals(pages[4], spreads[2].leftPage)
        assertNull(spreads[2].rightPage)
        assertEquals(true, spreads[2].contains("s5"))

        // Test spreadOf helper
        assertEquals(0, ReaderPaginator.spreadOf(pages, "s1"))
        assertEquals(0, ReaderPaginator.spreadOf(pages, "s2"))
        assertEquals(1, ReaderPaginator.spreadOf(pages, "s3"))
        assertEquals(1, ReaderPaginator.spreadOf(pages, "s4"))
        assertEquals(2, ReaderPaginator.spreadOf(pages, "s5"))
        assertNull(ReaderPaginator.spreadOf(pages, "nonexistent"))
    }

    @Test
    fun `anchor element is preserved across width changes and maps to correct spread`() {
        val s1 = sentence("para1", 4)
        val s2 = sentence("para2", 4)
        val s3 = sentence("para3", 4)
        val sentences = listOf(s1, s2, s3)

        // Narrow width (single page): each 4-line sentence takes its own page (4 * 20 + 1px reserve <= 85px)
        val narrowPages = ReaderPaginator.paginate(sentences, 85f, 10f, measure)
        assertEquals(3, narrowPages.size)

        // User is reading sentence para2 (currently page 1)
        val anchorId = "para2"
        val narrowPage = ReaderPaginator.pageOf(narrowPages, anchorId)
        assertEquals(1, narrowPage)

        // User unfolds Pixel Fold to wide landscape / dual-page spread: taller / wider layout
        // At 200px page height, all paragraphs fit into fewer pages
        val widePages = ReaderPaginator.paginate(sentences, 200f, 10f, measure)
        val widePage = ReaderPaginator.pageOf(widePages, anchorId)
        assertEquals(0, widePage) // para2 is on wide page 0

        val spreadIndex = ReaderPaginator.spreadOf(widePages, anchorId)
        assertEquals(0, spreadIndex) // Spread 0 displays wide page 0, preserving reading spot
    }

    @Test
    fun `paginated content height never exceeds pageHeight so bottom line is not clipped`() {
        val s = sentence("s", 15) // 15 lines of 20px = 300px total
        val pageHeight = 105f // Exactly 5 lines = 100px <= 105px, 6 lines = 120px > 105px
        val pages = ReaderPaginator.paginate(listOf(s), pageHeight, 0f, measure)
        assertEquals(3, pages.size)
        for (page in pages) {
            val totalHeight = page.fragments.sumOf { frag ->
                (frag.start until frag.end step 10).count() * 20
            }
            assertTrue("Total height $totalHeight must be <= pageHeight $pageHeight", totalHeight <= pageHeight)
        }
    }

    @Test
    fun `blank or whitespace-only sentences are ignored and do not produce pages or extra spacing`() {
        val blankSentence = ReaderSentenceItem("blank", "ch.xhtml", "   \n\t  ", 0L, 0L)
        val pages = ReaderPaginator.paginate(listOf(blankSentence), 100f, 10f, measure)
        assertEquals(emptyList<ReaderPage>(), pages)

        val mixedPages = ReaderPaginator.paginate(
            listOf(sentence("a", 2), blankSentence, sentence("b", 2)),
            100f,
            10f,
            measure,
        )
        assertEquals(listOf(listOf("a:0-20", "b:0-20")), shape(mixedPages))
    }

    @Test
    fun `pageForNarration returns same page as pageOf for unsplit element across progress`() {
        val pages = ReaderPaginator.paginate(listOf(sentence("a", 2), sentence("b", 2)), 100f, 10f, measure)
        assertEquals(0, ReaderPaginator.pageOf(pages, "a"))
        assertEquals(0, ReaderPaginator.pageForNarration(pages, "a", 0f))
        assertEquals(0, ReaderPaginator.pageForNarration(pages, "a", 0.5f))
        assertEquals(0, ReaderPaginator.pageForNarration(pages, "a", 1f))
    }

    @Test
    fun `pageForNarration resolves two-page split at boundaries and progress extremes`() {
        val pages = ReaderPaginator.paginate(listOf(sentence("a", 3), sentence("b", 3)), 100f, 10f, measure)
        assertEquals(listOf(listOf("a:0-30", "b:0-10"), listOf("b:10-30")), shape(pages))

        // Progress 0: first fragment on page 0
        assertEquals(0, ReaderPaginator.pageForNarration(pages, "b", 0f))

        // Just before boundary: 9 chars out of 30 => progress 0.30f
        assertEquals(0, ReaderPaginator.pageForNarration(pages, "b", 0.30f))

        // At / just after boundary: 10 chars out of 30 => progress 0.34f
        assertEquals(1, ReaderPaginator.pageForNarration(pages, "b", 0.34f))

        // Progress 1.0: end of element on page 1
        assertEquals(1, ReaderPaginator.pageForNarration(pages, "b", 1f))
    }

    @Test
    fun `pageForNarration resolves three-page split at progress 0, boundaries, and 1`() {
        val pages = ReaderPaginator.paginate(listOf(sentence("long", 12)), 105f, 10f, measure)
        assertEquals(listOf(listOf("long:0-50"), listOf("long:50-100"), listOf("long:100-120")), shape(pages))

        // Progress 0
        assertEquals(0, ReaderPaginator.pageForNarration(pages, "long", 0f))

        // Just before boundary 1 (49 chars out of 120 => 0.40f)
        assertEquals(0, ReaderPaginator.pageForNarration(pages, "long", 0.40f))

        // Just after boundary 1 (51 chars out of 120 => 0.43f)
        assertEquals(1, ReaderPaginator.pageForNarration(pages, "long", 0.43f))

        // Just before boundary 2 (99 chars out of 120 => 0.82f)
        assertEquals(1, ReaderPaginator.pageForNarration(pages, "long", 0.82f))

        // Just after boundary 2 (101 chars out of 120 => 0.85f)
        assertEquals(2, ReaderPaginator.pageForNarration(pages, "long", 0.85f))

        // Progress 1.0
        assertEquals(2, ReaderPaginator.pageForNarration(pages, "long", 1f))
    }

    @Test
    fun `pageForNarration clamps out-of-range progress`() {
        val pages = ReaderPaginator.paginate(listOf(sentence("a", 3), sentence("b", 3)), 100f, 10f, measure)
        assertEquals(0, ReaderPaginator.pageForNarration(pages, "b", -0.5f))
        assertEquals(1, ReaderPaginator.pageForNarration(pages, "b", 1.5f))
    }

    @Test
    fun `pageForNarration handles zero-length clip progress`() {
        val pages = ReaderPaginator.paginate(listOf(sentence("a", 3), sentence("b", 3)), 100f, 10f, measure)
        assertEquals(0, ReaderPaginator.pageForNarration(pages, "b", 0f))
    }

    @Test
    fun `pageForNarration returns null for null or unknown element`() {
        val pages = ReaderPaginator.paginate(listOf(sentence("a", 2)), 100f, 10f, measure)
        assertNull(ReaderPaginator.pageForNarration(pages, null, 0.5f))
        assertNull(ReaderPaginator.pageForNarration(pages, "unknown", 0.5f))
    }

    @Test
    fun `pageForNarration maps to dual-page spreads without intra-spread turn`() {
        val pages = ReaderPaginator.paginate(listOf(sentence("long", 12)), 105f, 10f, measure)
        fun spreadOf(progress: Float): Int? =
            ReaderPaginator.pageForNarration(pages, "long", progress)?.let { it / 2 }

        // Page 0 (spread 0)
        assertEquals(0, spreadOf(0.1f))
        // Page 1 (still spread 0, intra-spread move does not advance spread)
        assertEquals(0, spreadOf(0.6f))
        // Page 2 (spread 1)
        assertEquals(1, spreadOf(0.9f))
        // Unknown
        assertNull(ReaderPaginator.pageForNarration(pages, "unknown", 0.5f))
    }

    @Test
    fun `isMidWordBreak detects mid-word character boundaries and soft hyphens`() {
        // Between letters
        assertTrue(isMidWordBreak("hello world", 3)) // 'l' and 'l'
        // Between digits
        assertTrue(isMidWordBreak("page 1234 done", 7)) // '2' and '3'
        // Soft hyphen before break
        assertTrue(isMidWordBreak("re\u00ADmarkable", 3)) // '\u00AD' and 'm'
        assertTrue(isMidWordBreak("pre\u00AD test", 4))

        // Whitespace before or after break is not mid-word
        assertFalse(isMidWordBreak("hello world", 5)) // 'o' and ' '
        assertFalse(isMidWordBreak("hello world", 6)) // ' ' and 'w'

        // Punctuation is not mid-word
        assertFalse(isMidWordBreak("Hello, world!", 6)) // ',' and ' '
        assertFalse(isMidWordBreak("Hello. World", 6)) // '.' and ' '

        // Boundaries at 0 or >= length
        assertFalse(isMidWordBreak("word", 0))
        assertFalse(isMidWordBreak("word", -1))
        assertFalse(isMidWordBreak("word", 4))
        assertFalse(isMidWordBreak("word", 10))
        assertFalse(isMidWordBreak("", 0))
    }

    @Test
    fun `mid-word line moves to next page when page breaks`() {
        val s = ReaderSentenceItem("s", "ch.xhtml", "unbreakablewordextended", 0L, 0L)
        val customMeasure: (ReaderSentenceItem) -> List<MeasuredLine> = {
            listOf(
                MeasuredLine(0, 10, 20f, endsMidWord = false),
                MeasuredLine(10, 20, 20f, endsMidWord = true),
                MeasuredLine(20, s.text.length, 20f, endsMidWord = false),
            )
        }
        val pages = ReaderPaginator.paginate(listOf(s), 45f, 0f, customMeasure)
        assertEquals(listOf(listOf("s:0-10"), listOf("s:10-23")), shape(pages))
    }

    @Test
    fun `chain of mid-word lines moves to next page`() {
        val s = ReaderSentenceItem("s", "ch.xhtml", "a".repeat(40), 0L, 0L)
        val customMeasure: (ReaderSentenceItem) -> List<MeasuredLine> = {
            listOf(
                MeasuredLine(0, 10, 20f, endsMidWord = false),
                MeasuredLine(10, 20, 20f, endsMidWord = true),
                MeasuredLine(20, 30, 20f, endsMidWord = true),
                MeasuredLine(30, 40, 20f, endsMidWord = false),
            )
        }
        val pages = ReaderPaginator.paginate(listOf(s), 65f, 0f, customMeasure)
        assertEquals(listOf(listOf("s:0-10"), listOf("s:10-40")), shape(pages))
    }

    @Test
    fun `single-line page keeps the split without leaving page empty`() {
        val s = ReaderSentenceItem("s", "ch.xhtml", "a".repeat(20), 0L, 0L)
        val customMeasure: (ReaderSentenceItem) -> List<MeasuredLine> = {
            listOf(
                MeasuredLine(0, 10, 20f, endsMidWord = true),
                MeasuredLine(10, 20, 20f, endsMidWord = false),
            )
        }
        val pages = ReaderPaginator.paginate(listOf(s), 25f, 0f, customMeasure)
        assertEquals(listOf(listOf("s:0-10"), listOf("s:10-20")), shape(pages))
        assertTrue(pages[0].fragments.isNotEmpty())
    }

    @Test
    fun `text on all pages concatenated equals original for every case`() {
        val s1 = ReaderSentenceItem("s1", "ch.xhtml", "The quick brown fox jumps over the lazy dog.", 0L, 0L)
        val s2 = ReaderSentenceItem("s2", "ch.xhtml", "Sphinx of black quartz, judge my vow.", 0L, 0L)
        val customMeasure: (ReaderSentenceItem) -> List<MeasuredLine> = { item ->
            listOf(
                MeasuredLine(0, 15, 20f, endsMidWord = true),
                MeasuredLine(15, 25, 20f, endsMidWord = false),
                MeasuredLine(25, item.text.length, 20f, endsMidWord = false),
            )
        }
        val pages = ReaderPaginator.paginate(listOf(s1, s2), 45f, 10f, customMeasure)

        for (sentence in listOf(s1, s2)) {
            val fragments = pages.flatMap { it.fragments }.filter { it.sentence.elementId == sentence.elementId }
            val reconstructed = fragments.joinToString("") { frag ->
                frag.sentence.text.substring(frag.start, frag.end)
            }
            assertEquals(sentence.text, reconstructed)
        }
    }

    @Test
    fun `per-block reserve changes the break where expected`() {
        val s = sentence("s", 5) // 5 lines * 20px = 100px
        // At 100.5f, 100px content + 1px reserve = 101px > 100.5f, so 5th line is pushed to page 2
        val pagesWithBreak = ReaderPaginator.paginate(listOf(s), 100.5f, 0f, measure)
        assertEquals(2, pagesWithBreak.size)
        assertEquals(listOf("s:0-40"), shape(pagesWithBreak)[0])
        assertEquals(listOf("s:40-50"), shape(pagesWithBreak)[1])

        // At 101.5f, 100px content + 1px reserve = 101px <= 101.5f, so all 5 lines fit on page 1
        val pagesWithoutBreak = ReaderPaginator.paginate(listOf(s), 101.5f, 0f, measure)
        assertEquals(1, pagesWithoutBreak.size)
        assertEquals(listOf("s:0-50"), shape(pagesWithoutBreak)[0])
    }

    @Test
    fun `shared heading function detects headings and applies style to all fragments`() {
        val h1 = ReaderSentenceItem("h1", "ch.xhtml", "Chapter 1: The Beginning", 0L, 0L, isChapterStart = true)
        val h2 = ReaderSentenceItem("h2", "ch.xhtml", "Special Title", 0L, 0L, isChapterStart = true, chapterTitle = "Special Title")
        val body = ReaderSentenceItem("p1", "ch.xhtml", "Regular body sentence.", 0L, 0L, isChapterStart = false)

        assertTrue(isChapterHeading(h1))
        assertTrue(isChapterHeading(h2))
        assertFalse(isChapterHeading(body))

        val baseStyle = androidx.compose.ui.text.TextStyle(fontSize = 16.sp)
        val headingStyle = effectiveReaderTextStyle(h1, baseStyle)
        assertEquals(androidx.compose.ui.text.font.FontWeight.Bold, headingStyle.fontWeight)
        assertEquals(16.sp * 1.15f, headingStyle.fontSize)

        val regularStyle = effectiveReaderTextStyle(body, baseStyle)
        assertEquals(baseStyle, regularStyle)
    }
}
