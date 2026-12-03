package org.hello.reader.regression

import org.hello.reader.core.engine.reader.ReaderMode
import org.hello.reader.core.engine.smil.ComicAndPdfExtractor
import org.hello.reader.core.engine.smil.EpubImageDimensionParser
import org.hello.reader.core.engine.smil.EpubOverlayExtractor
import org.hello.reader.core.engine.smil.EpubSentenceSegment
import org.hello.reader.core.util.ArchiveSecurity
import org.hello.reader.regression.TestBooks.png
import org.hello.reader.regression.TestBooks.smil
import org.hello.reader.regression.TestBooks.xhtml
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

/** Blockers B1..B9 from the 1.7.0 review. Expected values are what 1.6.0 produced. */
class Release170RegressionTest {

    @get:Rule
    val tmp = SettledTemporaryFolder()

    private fun extract(spine: List<String>, vararg entries: Pair<String, Any>): List<EpubSentenceSegment> {
        val book = TestBooks.epub(tmp.newFile(), spine, linkedMapOf(*entries))
        return checkNotNull(EpubOverlayExtractor.extract(book, cacheDir = tmp.newFolder())).sentences
    }

    private fun List<EpubSentenceSegment>.idOf(text: String) = first { it.text == text }.elementId

    // B1

    @Test
    fun `B1 a cover image does not renumber paragraphs`() {
        val s = extract(
            listOf("cover.xhtml", "one.xhtml"),
            "O/cover.xhtml" to xhtml("""<img src="c.png"/>"""),
            "O/c.png" to png(600, 800),
            "O/one.xhtml" to xhtml("<p>Alpha</p><p>Bravo</p><p>Charlie</p>"),
        )
        assertEquals(listOf("p_1", "p_2", "p_3"), listOf("Alpha", "Bravo", "Charlie").map { s.idOf(it) })
        assertTrue(s.first().imageFile != null)
    }

    @Test
    fun `B1 lists and tables do not renumber the paragraphs after them`() {
        val s = extract(
            listOf("one.xhtml"),
            "O/one.xhtml" to xhtml("<p>Alpha</p><ul><li>item</li></ul><p>Bravo</p><table><tr><td>cell</td></tr></table><h5>minor</h5><p>Charlie</p>"),
        )
        assertEquals(listOf("p_1", "p_2", "p_3"), listOf("Alpha", "Bravo", "Charlie").map { s.idOf(it) })
        assertTrue(s.map { it.text }.containsAll(listOf("item", "cell", "minor")))
        assertEquals(s.size, s.map { it.elementId }.toSet().size)
    }

    // B3

    @Test
    fun `B3 ordinary file names in a comic are all kept`() {
        val names = listOf("p1.png", "p2 100%.png", "#3.png", "Part:4.png", "Prologue: five.png", "?6.png")
        val cbz = TestBooks.zip(tmp.newFile("c.cbz"), names.associateWith { png(800, 1200) })
        assertEquals(6, checkNotNull(ComicAndPdfExtractor.extractCbz(cbz, tmp.newFolder())).sentences.size)
    }

    @Test
    fun `B3 a percent sign in an EPUB image href still loads`() {
        val s = extract(
            listOf("one.xhtml"),
            "O/one.xhtml" to xhtml("""<p>Alpha</p><img src="100%25.png"/><img src="50%.png"/>"""),
            "O/100%.png" to png(300, 300),
            "O/50%.png" to png(300, 300),
        )
        assertEquals(2, s.count { it.imageFile != null })
    }

    // B4

    @Test
    fun `B4 a spine that differs only in case keeps every chapter`() {
        val s = extract(
            listOf("one.xhtml", "Two.xhtml"),
            "O/one.xhtml" to xhtml("<p>Alpha</p>"),
            "O/two.xhtml" to xhtml("<p>Bravo</p>"),
        )
        assertEquals(listOf("p_1" to "Alpha", "p_2" to "Bravo"), s.map { it.elementId to it.text })
    }

    @Test
    fun `B4 a loose SMIL text path keeps narration`() {
        val s = extract(
            listOf("Text/one.xhtml"),
            "O/Text/one.xhtml" to xhtml("""<p id="s1">Alpha</p>"""),
            "O/Smil/one.smil" to smil("one.xhtml#s1" to 0),
            "O/a.mp3" to "x",
        )
        assertEquals(listOf("s1" to "Alpha"), s.map { it.elementId to it.text })
        assertEquals(10_000L, s[0].clipEndMs)
    }

    // B5

    @Test
    fun `B5 narrated text with a large picture is not a picture-only page`() {
        val s = extract(
            listOf("T/one.xhtml"),
            "O/T/one.xhtml" to xhtml("""<p id="s1">The fox ran <img src="fox.png"/> home.</p>"""),
            "O/T/fox.png" to png(600, 800),
            "O/S/one.smil" to smil("../T/one.xhtml#s1" to 0),
            "O/a.mp3" to "x",
        )
        val narrated = s.single { it.elementId == "s1" }
        assertEquals("The fox ran home.", narrated.text)
        assertFalse(narrated.isFullPageImage)
    }

    // B7

    @Test
    fun `B7 a comic over 512 MB keeps its last pages`() {
        val page = png(800, 1200).copyOf(31 * 1024 * 1024)
        // Incompressible enough not to look like a zip bomb: every fourth KB is noise.
        val random = java.util.Random(7)
        val noise = ByteArray(1024)
        for (at in 4096 until page.size - 1024 step 4096) {
            random.nextBytes(noise)
            noise.copyInto(page, at)
        }
        val cbz = TestBooks.zip(tmp.newFile("long.cbz"), (1..18).associate { "p%02d.png".format(it) to page })
        assertEquals(18, checkNotNull(ComicAndPdfExtractor.extractCbz(cbz, tmp.newFolder())).sentences.size)
    }

    // B8

    @Test
    fun `B8 auto-crop never cuts a small mark in the margin`() {
        val bounds = ComicAndPdfExtractor.computeAutoCropBounds(1440, 1863, { x, y ->
            val body = x in 250..1200 && y in 300..1600
            val note = x in 100..190 && y in 905..925
            val speck = x == 1300 && y == 1701
            if (body || note || speck) 0 else 255
        })
        assertTrue(bounds.left <= 100)
        assertTrue(bounds.right > 1300)
        assertTrue(bounds.bottom > 1701)
    }

    @Test
    fun `B8 pale ink is content`() {
        val bounds = ComicAndPdfExtractor.computeAutoCropBounds(400, 400, { x, y ->
            if (x in 100..300 && y in 100..300) 0 else if (x == 20 && y == 200) 243 else 255
        })
        assertTrue(bounds.left <= 20)
    }

    // B9

    @Test(timeout = 5_000)
    fun `B9 a malformed SVG is parsed in linear time`() {
        EpubImageDimensionParser.parse("a".repeat(1_000_000).toByteArray(), "x.svg")
        EpubImageDimensionParser.parse(("<svg " + "a".repeat(1_000_000) + ">").toByteArray(), "x.svg")
        EpubImageDimensionParser.parse("<svg ".repeat(200_000).toByteArray(), "x.svg")
    }

    @Test(timeout = 10_000)
    fun `B9 malformed book markup is parsed in linear time`() {
        val n = 60_000
        listOf("<p>".repeat(n), "<!--".repeat(n), "<script>".repeat(n), "<a".repeat(n), "<img " + "a".repeat(n * 4) + ">").forEach { body ->
            EpubOverlayExtractor.extractReadableBlocks(body)
        }
    }
}
