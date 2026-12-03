package org.hello.reader.regression

import org.hello.reader.core.engine.BookContentCache
import org.hello.reader.core.engine.BookContentLoader
import org.hello.reader.core.engine.smil.EpubOverlayExtractor
import org.hello.reader.core.model.AnnotationType
import org.hello.reader.core.model.Book
import org.hello.reader.core.model.BookAnnotation
import org.hello.reader.core.model.BookMediaType
import org.hello.reader.feature.reader.AnnotationAnchors
import org.hello.reader.feature.reader.ReaderSentenceItem
import org.hello.reader.regression.TestBooks.xhtml
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/** B1: highlights saved by 1.6 land on the same words. Saved ids and offsets are literals from 1.6's parser. */
class SavedPlaceRegressionTest {

    @get:Rule
    val tmp = SettledTemporaryFolder()

    private fun load(body: String, vararg more: Pair<String, Any>): List<ReaderSentenceItem> {
        val epub = TestBooks.epub(tmp.newFile("book${System.nanoTime()}.epub"), listOf("one.xhtml"), mapOf("O/one.xhtml" to xhtml(body)) + more)
        val book = Book(id = "b", serverId = "s", title = "T", authors = emptyList(), mediaType = BookMediaType.EBOOK_ONLY)
        return checkNotNull(BookContentLoader.loadBookContent(book, epub.path, null, tmp.newFolder())).sentences
    }

    private fun highlight(id: String, selected: String, start: Int) = BookAnnotation(
        id = "a", bookId = "b", serverId = "s", userId = "u", type = AnnotationType.HIGHLIGHT,
        selectedText = selected, textHref = "O/one.xhtml", elementId = id,
        startOffset = start, endOffset = start + selected.length,
    )

    /** The words colored, and how many characters are before them in their paragraph. */
    private fun List<ReaderSentenceItem>.painted(saved: BookAnnotation): Pair<String, Int> {
        val placed = AnnotationAnchors(this).place(saved)
        val text = first { it.elementId == placed.elementId }.text
        return text.substring(placed.startOffset, placed.endOffset) to placed.startOffset
    }

    @Test
    fun `offsets after inline tags`() {
        val book = load("<p>A <em>very</em>, very old house.</p>")
        // 1.6: "A very , very old house."
        assertEquals("old house" to 13, book.painted(highlight("p_1", "old house", 14)))
    }

    @Test
    fun `offsets after an entity 1 dot 6 left undecoded`() {
        val book = load("<p>Wait&mdash;listen to the sea.</p>")
        // 1.6: "Wait&mdash;listen to the sea."
        assertEquals("the sea" to 15, book.painted(highlight("p_1", "the sea", 21)))
    }

    @Test
    fun `a repeated word keeps its occurrence`() {
        val book = load("<p><b>a</b>,<b>a</b>,<b>a</b>,<b>a</b>, a and a</p>")
        // 1.6: "a , a , a , a , a and a"
        assertEquals("a" to 4, book.painted(highlight("p_1", "a", 8)))
    }

    @Test
    fun `selected text saved with an undecoded entity`() {
        val book = load("<p>Wait&mdash;listen.</p>")
        assertEquals("Wait—listen" to 0, book.painted(highlight("p_1", "Wait&mdash;listen", 0)))
    }

    @Test
    fun `paragraphs merged into a table row`() {
        val book = load("<table><tr><td><p>left cell</p></td><td><p>right cell</p></td></tr></table>")
        assertEquals("right" to 12, book.painted(highlight("p_2", "right", 0)))
    }

    @Test
    fun `a quote split into paragraphs`() {
        val book = load("<blockquote><p>First line.</p><p>Second line.</p></blockquote>")
        // 1.6 showed one paragraph: "First line. Second line."
        assertEquals("Second" to 0, book.painted(highlight("p_1", "Second", 12)))
    }

    @Test
    fun `a quote whose own words follow its paragraph`() {
        val book = load("<blockquote><p>Still waters.</p><footer>Anon</footer></blockquote>")
        assertEquals("waters" to 6, book.painted(highlight("p_1", "waters", 6)))
        assertEquals("Anon" to 0, book.painted(highlight("p_1", "Anon", 14)))
    }

    @Test
    fun `words that moved into a footnote are never colored somewhere else`() {
        val book = load(
            """<p>The sea<a epub:type="noteref" href="#n1">1</a></p><aside epub:type="footnote" id="n1"><p>sea</p></aside><p>The sea again.</p>""",
        )
        val placed = AnnotationAnchors(book).place(highlight("p_2", "sea", 0))
        assertEquals("p_1", placed.elementId) // the paragraph with the note's button
        assertEquals(0, placed.endOffset - placed.startOffset)
    }

    @Test
    fun `words no longer in the book are not painted over others`() {
        val book = load("<p>Entirely new words.</p>")
        val placed = AnnotationAnchors(book).place(highlight("p_1", "old words here", 2))
        assertEquals(0, placed.endOffset - placed.startOffset)
        assertEquals("old words here", placed.selectedText)
    }

    @Test
    fun `a bookmark follows its paragraph into a table row`() {
        val book = load("<table><tr><td><p>left</p></td><td><p>right</p></td></tr></table>")
        val bookmark = highlight("p_2", "x", 0).copy(type = AnnotationType.BOOKMARK, selectedText = null)
        assertEquals("p_1", AnnotationAnchors(book).place(bookmark).elementId)
    }

    @Test
    fun `saved places survive the content cache`() {
        val epub = TestBooks.epub(
            tmp.newFile("cached.epub"),
            listOf("one.xhtml"),
            mapOf(
                "O/one.xhtml" to xhtml(
                    """<table><tr><td><p>left</p></td><td><p>right</p></td></tr></table><p>A<a epub:type="noteref" href="#n">1</a></p><aside epub:type="footnote" id="n"><p>note</p></aside>""",
                ),
            ),
        )
        val fresh = checkNotNull(EpubOverlayExtractor.extract(epub, cacheDir = tmp.newFolder()))
        val out = ByteArrayOutputStream()
        BookContentCache.serialize(fresh, out)
        val cached = checkNotNull(BookContentCache.deserialize(ByteArrayInputStream(out.toByteArray())))
        assertEquals(fresh.sentences.map { it.aliases }, cached.sentences.map { it.aliases })
        assertEquals(fresh.sentences.map { it.savedTexts }, cached.sentences.map { it.savedTexts })
        assertEquals(fresh.sentences.map { it.noteIds }, cached.sentences.map { it.noteIds })
    }
}
