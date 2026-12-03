package org.hello.reader.regression

import org.hello.reader.core.database.entity.BookEntity
import org.hello.reader.core.engine.smil.BookChapters
import org.hello.reader.core.engine.smil.ChapterParagraph
import org.hello.reader.core.engine.smil.ComicAndPdfExtractor
import org.hello.reader.core.engine.smil.EpubOverlayExtractor
import org.hello.reader.core.engine.smil.isChapterHeadingText
import org.hello.reader.core.model.Book
import org.hello.reader.core.model.BookMediaType
import org.hello.reader.core.model.LocalLibrary
import org.hello.reader.regression.TestBooks.xhtml
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import java.io.IOException

/** The Medium findings of the 1.7.0 review. */
class MediumRegressionTest {

    @get:Rule
    val tmp = SettledTemporaryFolder()

    @Test
    fun `M1 words and sentences are not chapter headings`() {
        val wrong = listOf(
            "MILD", "MIX", "CIVIL", "DID", "LILI", "DC", "L", "IIII",
            "Part one of the plan failed.", "Book two seats for me.", "Part mix, part match.",
            "Chapter I am reading is long.", "Letter one was never sent.", "Part One, then.",
            "Prologue to the war was short.", "Epilogue was all that remained.",
        ).filter(::isChapterHeadingText)
        assertEquals(emptyList<String>(), wrong)
    }

    @Test
    fun `M1 real headings are still headings`() {
        val missed = listOf(
            "I", "IV", "XIV.", "XLII", "LIV", "CXX", "CHAPTER ONE", "Chapter 12.", "Chapter Twenty-One", "Chapter Twenty One",
            "Chapter One Hundred and Five", "Chapter 1 The Beginning", "Chapter 3 – Storm", "CHAPTER IV THE STORM",
            "Part ii", "Part One", "Book II: Return", "Chapter 1. The Door", "Prologue", "Epilogue — After", "Chapter 1, in which Pooh eats",
        ).filterNot(::isChapterHeadingText)
        assertEquals(emptyList<String>(), missed)
    }

    private fun chaptersOf(navPoints: String, body: String): List<String?> {
        val file = TestBooks.zip(
            tmp.newFile(),
            mapOf(
                "META-INF/container.xml" to """<container><rootfiles><rootfile full-path="O/c.opf"/></rootfiles></container>""",
                "O/c.opf" to """<package><manifest><item id="a" href="a.xhtml" media-type="application/xhtml+xml"/>""" +
                    """<item id="n" href="nav.xhtml" properties="nav" media-type="application/xhtml+xml"/></manifest>""" +
                    """<spine><itemref idref="a"/></spine></package>""",
                "O/nav.xhtml" to xhtml("""<nav epub:type="toc"><ol>$navPoints</ol></nav>"""),
                "O/a.xhtml" to xhtml(body),
            ),
        )
        val book = EpubOverlayExtractor.extract(file)!!
        val paragraphs = book.sentences.map {
            ChapterParagraph(it.elementId, it.textHref, it.text, it.clipBeginMs, it.clipEndMs, it.isChapterStart, it.chapterTitle)
        }
        return BookChapters.build(paragraphs, book.tocTitles).chapters.map { it.title }
    }

    @Test
    fun `M1 a book's own contents decide its chapters, not guesses`() {
        val titles = chaptersOf(
            """<li><a href="a.xhtml#c1">Arrival</a></li><li><a href="a.xhtml#c2">Departure</a></li>""",
            """<h2 id="c1">Arrival</h2><p>Text.</p><p>II</p><p>More text.</p><h2 id="c2">Departure</h2><p>End.</p>""",
        )
        assertEquals(listOf("Arrival", "Departure"), titles)
    }

    @Test
    fun `M1 without contents, plain chapter lines still make chapters`() {
        val titles = chaptersOf("", "<p>Chapter One</p><p>Text.</p><p>Chapter Two</p><p>End.</p>")
        assertEquals(listOf("Chapter One", "Chapter Two"), titles)
    }

    @Test
    fun `M3 placeholders saved by 1_7_0 are not authors`() {
        fun shown(serverId: String, author: String) = BookEntity.fromDomain(
            Book(id = "b", serverId = serverId, title = "T", authors = listOf(author), mediaType = BookMediaType.EBOOK_ONLY),
            LocalLibrary.USER_ID,
        ).toDomain().authors
        assertEquals(emptyList<String>(), shown(LocalLibrary.SERVER_ID, "Comic Archive"))
        assertEquals(emptyList<String>(), shown(LocalLibrary.SERVER_ID, "PDF Document"))
        assertEquals(listOf("Ada"), shown(LocalLibrary.SERVER_ID, "Ada"))
        assertEquals(listOf("PDF Document"), shown("server", "PDF Document"))
    }

    private fun noteLabel(link: String, id: String): String? = EpubOverlayExtractor.extract(
        TestBooks.epub(
            tmp.newFile(),
            listOf("a.xhtml"),
            mapOf("O/a.xhtml" to xhtml("<p>Words $link here.</p><p id=\"$id\">What the link points to.</p>")),
        ),
    )!!.sentences.first().footnoteLabel

    @Test
    fun `M5 ordinary links are not footnotes`() {
        val wrong = listOf(
            "notebook" to "the notebook", "notes" to "Notes", "note-on-the-text" to "A Note on the Text",
            "fnord" to "fnord", "noteworthy" to "read on", "fnref3" to "3", "footnote-2-backlink" to "2",
        ).filter { (id, label) -> noteLabel("<a href=\"#$id\">$label</a>", id) != null }
        assertEquals(emptyList<Pair<String, String>>(), wrong)
    }

    @Test
    fun `M5 real footnote links still open`() {
        val missed = listOf(
            "fn1" to "1", "fn:2" to "[2]", "note-12" to "<sup>12</sup>", "footnote-ch1-3" to "3", "note_a" to "a",
            "endnote4" to "see note 4", "rearnote1" to "*", "fnstar" to "†",
        ).filter { (id, label) -> noteLabel("<a href=\"#$id\">$label</a>", id) == null }
        assertEquals(emptyList<Pair<String, String>>(), missed)
        assertEquals("the story", noteLabel("<a epub:type=\"noteref\" href=\"#x\">the story</a>", "x"))
    }

    @Test
    fun `M7 a book over the file limit says so`() {
        val entries = (0..100_000).associate { "f/$it.txt" to "" }
        val file = TestBooks.zip(tmp.newFile(), entries)
        assertThrows(IOException::class.java) { EpubOverlayExtractor.extract(file) }
        assertThrows(IOException::class.java) { ComicAndPdfExtractor.extractCbz(file) }
    }
}
