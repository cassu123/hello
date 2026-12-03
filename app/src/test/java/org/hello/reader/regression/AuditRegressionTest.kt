package org.hello.reader.regression

import org.hello.reader.core.data.findCoverHref
import org.hello.reader.core.engine.smil.AudioTrackItem
import org.hello.reader.core.engine.smil.BookChapters
import org.hello.reader.core.engine.smil.EpubOverlayExtractor
import org.hello.reader.core.engine.smil.isChapterHeadingText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** The confirmed findings of the audit of the 1.7.0 fixes. */
class AuditRegressionTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test(timeout = 5_000)
    fun `cover lookup can't hang or throw`() {
        assertNull(findCoverHref("<item ".repeat(200_000)))
        assertNull(findCoverHref("""<meta name="cover" content="[x"/>"""))
    }

    @Test
    fun `cover is still found all three ways`() {
        assertEquals("a.jpg", findCoverHref("""<item href="a.jpg" id="i" properties="cover-image"/>"""))
        assertEquals("b.jpg", findCoverHref("""<meta content="pic" name="cover"/><item id="pic" href="b.jpg"/>"""))
        assertEquals("c.jpg", findCoverHref("""<item id="cover" href="c.jpg"/>"""))
    }

    @Test
    fun `sentences after a chapter label are not headings`() {
        val sentences = listOf(
            "Prologue. He never meant to stay.",
            "Chapter 1. She closed the door and walked away.",
            "Part one — he had no idea what waited.",
        )
        assertEquals(emptyList<String>(), sentences.filter(::isChapterHeadingText))
        val titles = listOf("Chapter 1.", "Chapter 1. The Door", "Chapter 1. The Door.", "Chapter 2: Who Is Alice?", "Epilogue - Five Years Later", "I")
        assertEquals(emptyList<String>(), titles.filterNot(::isChapterHeadingText))
    }

    @Test
    fun `a note from another document is shown once`() {
        val book = TestBooks.epub(
            tmp.newFile(),
            listOf("a.xhtml", "n.xhtml"),
            mapOf(
                "O/a.xhtml" to TestBooks.xhtml("""<p>See<a epub:type="noteref" href="#fn1">1</a>.</p>"""),
                "O/n.xhtml" to TestBooks.xhtml("""<aside epub:type="footnote" id="fn1"><p>The note.</p></aside><p>After.</p>"""),
            ),
        )
        val shown = EpubOverlayExtractor.extract(book)!!.sentences
        assertEquals(listOf("See1.", "After."), shown.map { it.text })
        assertEquals("The note.", shown[0].footnoteText)
    }

    @Test
    fun `the word a is not a note`() {
        val page = TestBooks.xhtml("""<p>See <a href="#note-author">a</a> word.</p><p id="note-author">Preface</p>""")
        val book = TestBooks.epub(tmp.newFile(), listOf("a.xhtml"), mapOf("O/a.xhtml" to page))
        assertNull(EpubOverlayExtractor.extract(book)!!.sentences[0].footnoteText)
    }

    @Test
    fun `a one-file audiobook is named by the book`() {
        val track = AudioTrackItem(File("local_aac21f53a3d5.m4b"), "a", 0L, 1_000L)
        assertEquals("River Journey", BookChapters.buildFromTracks(listOf(track), "River Journey")[0]?.title)
    }
}
