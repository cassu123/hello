package org.hello.reader.regression

import org.hello.reader.core.engine.smil.ComicAndPdfExtractor
import org.hello.reader.core.engine.smil.EpubOverlayExtractor
import org.hello.reader.core.engine.smil.SmilParser
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** B9: each of these took minutes to hours with the backtracking regexes. */
class HostileMarkupTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val n = 50_000

    private fun hostile() = listOf(
        "<p>".repeat(n), "<p".repeat(n), "<".repeat(n * 2), "<!--".repeat(n), "<script>".repeat(n), "<head>".repeat(n),
        "<a href='x'>".repeat(n), "<div>".repeat(n) + "words", "<b>".repeat(n) + "</i>".repeat(n), "a".repeat(n * 10),
        "<p " + "a".repeat(n * 10) + ">x</p>", "<p a" + " ".repeat(n * 4) + ">x</p>", "<blockquote>".repeat(n),
        "<nav epub:type='toc'>".repeat(n), "%41".repeat(n), "&#".repeat(n),
    )

    @Test(timeout = 90_000)
    fun `hostile chapters`() {
        for (body in hostile()) {
            EpubOverlayExtractor.extract(TestBooks.epub(tmp.newFile(), listOf("one.xhtml"), mapOf("O/one.xhtml" to body)))
        }
    }

    @Test(timeout = 90_000)
    fun `hostile readaloud chapters`() {
        for (body in hostile()) {
            val entries = mapOf("O/T/one.xhtml" to body, "O/S/one.smil" to TestBooks.smil("../T/one.xhtml#s1" to 0), "O/a.mp3" to "x")
            EpubOverlayExtractor.extract(TestBooks.epub(tmp.newFile(), listOf("T/one.xhtml"), entries))
        }
    }

    @Test(timeout = 60_000)
    fun `hostile package, contents and SMIL`() {
        val parts = listOf(
            "<item ".repeat(n), "<itemref ".repeat(n), "<meta ".repeat(n), "<rootfile ".repeat(n),
            "<navLabel>".repeat(n), "<nav>".repeat(n), "<nav epub:type='toc'>" + "<a href='x'>".repeat(n) + "</nav>",
        )
        for (part in parts) {
            val book = TestBooks.zip(
                tmp.newFile(),
                mapOf(
                    "META-INF/container.xml" to """<container><rootfile full-path="c.opf"/>$part</container>""",
                    "c.opf" to part,
                    "toc.ncx" to part,
                    "nav.xhtml" to part,
                ),
            )
            EpubOverlayExtractor.extract(book)
        }
        SmilParser.parse("<par>".repeat(n))
        SmilParser.parse("<par " + "a".repeat(n * 10) + "></par>")
    }

    @Test(timeout = 20_000)
    fun `hostile comic metadata`() {
        ComicAndPdfExtractor.parseComicInfoXml("<Title>".repeat(30_000))
        ComicAndPdfExtractor.parseComicInfoXml("<Page ".repeat(40_000))
    }

    @Test(timeout = 10_000)
    fun `H5 many ids before many images in readaloud stays linear`() {
        val k = 8_000
        val file = tmp.newFile("cost_many_ids_images.epub")
        java.util.zip.ZipOutputStream(file.outputStream()).use { z ->
            fun put(name: String, bytes: ByteArray) {
                z.putNextEntry(java.util.zip.ZipEntry(name))
                z.write(bytes)
                z.closeEntry()
            }
            put("META-INF/container.xml", """<container><rootfiles><rootfile full-path="O/c.opf"/></rootfiles></container>""".toByteArray())
            put("O/c.opf", """<package><manifest><item id="c1" href="c1.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="c1"/></spine></package>""".toByteArray())
            val body = (0 until k * 10).joinToString("") { "<b id=\"x$it\"></b>" } +
                "<img src=\"p.png\"/>".repeat(k) +
                "<p id=\"d1p1\">One.</p>"
            put("O/c1.xhtml", "<html><body>$body</body></html>".toByteArray())
            put("O/c1.smil", """<smil><body><par><text src="c1.xhtml#d1p1"/><audio src="a.mp3" clipBegin="0s" clipEnd="1s"/></par></body></smil>""".toByteArray())
            put("O/p.png", byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 13, 73, 72, 68, 82, 0, 0, 1, 44, 0, 0, 0, 120, 8, 2, 0, 0, 0))
            put("O/a.mp3", "a".toByteArray())
        }
        val extracted = EpubOverlayExtractor.extract(file, audioOutputDir = tmp.newFolder("cost_audio"))
        org.junit.Assert.assertNotNull(extracted)
        org.junit.Assert.assertEquals(k + 1, extracted!!.sentences.size)
    }
}
