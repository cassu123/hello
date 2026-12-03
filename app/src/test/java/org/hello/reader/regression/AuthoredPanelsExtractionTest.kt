package org.hello.reader.regression

import java.io.File
import org.hello.reader.core.engine.smil.AuthoredPanel
import org.hello.reader.core.engine.smil.AuthoredPanels
import org.hello.reader.core.engine.smil.ComicAndPdfExtractor
import org.hello.reader.core.engine.smil.EpubOverlayExtractor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Step 7 end to end: extraction writes the book's own panels next to each page image. */
class AuthoredPanelsExtractionTest {

    @get:Rule
    val tmp = TemporaryFolder(File(System.getProperty("user.home"), ".cache/hello-review/test-tmp").apply { mkdirs() })

    @Test
    fun aCbzWithAcbfFramesGetsSideFilesForFramedPagesOnly() {
        val acbf = """<ACBF><body>
            <page><image href="p1.png"/><frame points="0,0 400,0 400,600 0,600"/><frame points="400,0 800,0 800,600 400,600"/></page>
            <page><image href="p2.png"/></page>
        </body></ACBF>"""
        val cbz = TestBooks.zip(
            tmp.newFile("c.cbz"),
            linkedMapOf("p1.png" to TestBooks.png(800, 1200), "p2.png" to TestBooks.png(800, 1200), "comic.acbf" to acbf),
        )
        val pages = checkNotNull(ComicAndPdfExtractor.extractCbz(cbz, tmp.newFolder())).sentences.mapNotNull { it.imageFile }
        assertEquals(2, pages.size)
        // 800×1200: (0,0,400,600) → (0, 0, 0.5, 0.5); (400,0,800,600) → (0.5, 0, 1, 0.5).
        assertEquals(
            listOf(AuthoredPanel(0f, 0f, 0.5f, 0.5f), AuthoredPanel(0.5f, 0f, 1f, 0.5f)),
            AuthoredPanels.readSidecar(pages[0]),
        )
        assertNull(AuthoredPanels.readSidecar(pages[1]))
    }

    @Test
    fun aFixedLayoutEpubWithRegionBasedNavigationGetsSideFiles() {
        val page = { img: String -> """<html><head><meta name="viewport" content="width=800,height=1200"/></head><body><img src="$img"/></body></html>""" }
        val nav = """<html><body>
            <nav epub:type="toc"><ol><li><a href="p1.xhtml">One</a></li><li><a href="p2.xhtml">Two</a></li></ol></nav>
            <nav epub:type="region-based"><ol>
              <li><a href="p1.xhtml#xywh=percent:0,0,100,50">top</a></li>
              <li><a href="p1.xhtml#xywh=percent:0,50,100,50">bottom</a></li>
            </ol></nav></body></html>"""
        val opf = """<package><metadata><meta property="rendition:layout">pre-paginated</meta></metadata><manifest>
            <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
            <item id="p1" href="p1.xhtml" media-type="application/xhtml+xml"/>
            <item id="p2" href="p2.xhtml" media-type="application/xhtml+xml"/>
            <item id="i1" href="i1.png" media-type="image/png"/>
            <item id="i2" href="i2.png" media-type="image/png"/>
            </manifest><spine><itemref idref="p1"/><itemref idref="p2"/></spine></package>"""
        val epub = TestBooks.zip(
            tmp.newFile("b.epub"),
            linkedMapOf(
                "META-INF/container.xml" to """<container><rootfiles><rootfile full-path="O/c.opf"/></rootfiles></container>""",
                "O/c.opf" to opf,
                "O/nav.xhtml" to nav,
                "O/p1.xhtml" to page("i1.png"),
                "O/p2.xhtml" to page("i2.png"),
                "O/i1.png" to TestBooks.png(800, 1200),
                "O/i2.png" to TestBooks.png(800, 1200),
            ),
        )
        val content = checkNotNull(EpubOverlayExtractor.extract(epub, tmp.newFolder()))
        val pages = content.sentences.filter { it.isFullPageImage }.mapNotNull { it.imageFile }
        assertEquals("pages: ${content.sentences.map { "${it.textHref} full=${it.isFullPageImage} img=${it.imageFile?.name}" }}", 2, pages.size)
        assertEquals(
            listOf(AuthoredPanel(0f, 0f, 1f, 0.5f), AuthoredPanel(0f, 0.5f, 1f, 1f)),
            AuthoredPanels.readSidecar(pages[0]),
        )
        assertNull(AuthoredPanels.readSidecar(pages[1]))
    }
}
