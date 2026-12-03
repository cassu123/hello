package org.hello.reader.core.engine.smil

import java.io.File
import org.hello.reader.feature.reader.ComicPanelDetector
import org.hello.reader.feature.reader.NormalizedPanelRect
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Part A (Step 7): panels a book ships itself. */
class AuthoredPanelsTest {

    @Test
    fun acbfFramesBecomeNormalizedBoxesInTheBooksOrder() {
        val acbf = """
            <ACBF xmlns="http://www.acbf.info/xml/acbf/1.1"><body>
              <page><image href="pages\p01.jpg"/>
                <frame points="0,0 500,0 500,400 0,400"/>
                <frame points="520,0 1000,0 1000,800 600,800"/>
              </page>
              <page><image href="p02.jpg"/></page>
            </body></ACBF>
        """.trimIndent()
        val frames = AuthoredPanels.parseAcbfFrames(acbf)
        assertEquals(setOf("pages/p01.jpg"), frames.keys) // p02 has no frames
        // 1000×1600 image: (0,0,500,400) → (0, 0, 0.5, 0.25); the slanted one's box is
        // (520,0)–(1000,800) → (0.52, 0, 1, 0.5).
        val panels = AuthoredPanels.normalize(frames.getValue("pages/p01.jpg"), 1000, 1600)
        assertEquals(listOf(AuthoredPanel(0f, 0f, 0.5f, 0.25f), AuthoredPanel(0.52f, 0f, 1f, 0.5f)), panels)
    }

    @Test
    fun badPolygonsAreDropped() {
        assertNull(AuthoredPanels.polygonBounds("0,0 10,10")) // two points
        assertNull(AuthoredPanels.polygonBounds("0,0 10,NaN 5,5"))
        assertNull(AuthoredPanels.polygonBounds("0,0 -10,10 5,5"))
        assertNull(AuthoredPanels.polygonBounds((0..300).joinToString(" ") { "$it,$it" })) // too many points
        // The cap is 256 points: the 256th is still read, one more rejects the polygon.
        val at256 = AuthoredPanels.polygonBounds((0 until 256).joinToString(" ") { "$it,${it * 2}" })
        assertArrayEquals(floatArrayOf(0f, 0f, 255f, 510f), at256, 0f)
        assertNull(AuthoredPanels.polygonBounds((0 until 257).joinToString(" ") { "$it,${it * 2}" }))
        assertNull(AuthoredPanels.polygonBounds("5,5 5,5 5,5")) // no area
    }

    @Test
    fun regionBasedNavigationGivesEachPageItsRegionsInOrder() {
        val nav = """
            <nav epub:type="toc"><ol><li><a href="p1.xhtml">One</a></li></ol></nav>
            <nav epub:type="region-based"><ol>
              <li><a href="p1.xhtml#xywh=percent:0,0,100,40">a</a></li>
              <li><a href="p1.xhtml#xywh=percent:0,42,50,58">b</a></li>
              <li><a href="p2.xhtml#xywh=percent:10,10,30,30">c</a></li>
              <li><a href="p2.xhtml#xywh=10,10,30,30">pixels without a page size are skipped</a></li>
            </ol></nav>
        """.trimIndent()
        val regions = AuthoredPanels.parseRegionNav(nav, { "OEBPS/$it" })
        assertEquals(listOf("OEBPS/p1.xhtml", "OEBPS/p2.xhtml"), regions.keys.toList())
        assertEquals(
            listOf(AuthoredPanel(0f, 0f, 1f, 0.4f), AuthoredPanel(0f, 0.42f, 0.5f, 1f)),
            regions.getValue("OEBPS/p1.xhtml"),
        )
        assertEquals(1, regions.getValue("OEBPS/p2.xhtml").size)
        // Pixel fragments work when the page size is known: 10,10,30,30 on 100×200.
        assertEquals(AuthoredPanel(0.1f, 0.05f, 0.4f, 0.2f), AuthoredPanels.parseXywh("xywh=pixel:10,10,30,30") { 100 to 200 })
    }

    @Test
    fun theDetectorUsesTheBooksOwnPanelsWithoutDetecting() {
        val dir = File(System.getProperty("user.home"), ".cache/hello-review/test-tmp/authored-${System.nanoTime()}").apply { mkdirs() }
        try {
            // Not a real image: detection would fail, so panels can only come from the side file.
            val page = File(dir, "page.png").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val panels = listOf(AuthoredPanel(0.5f, 0f, 1f, 0.5f), AuthoredPanel(0f, 0f, 0.5f, 0.5f))
            AuthoredPanels.writeSidecar(page, panels)
            assertEquals(panels, AuthoredPanels.readSidecar(page))
            ComicPanelDetector.clearCache()
            assertEquals(
                listOf(NormalizedPanelRect(0.5f, 0f, 1f, 0.5f), NormalizedPanelRect(0f, 0f, 0.5f, 0.5f)),
                ComicPanelDetector.detectPanelsFromFile(page, isRtl = false),
            )
            // No panels: the side file goes away.
            AuthoredPanels.writeSidecar(page, emptyList())
            assertTrue(!AuthoredPanels.sidecarFor(page).exists())
            // A tampered side file is ignored.
            AuthoredPanels.sidecarFor(page).writeText("hello-panels v1\n0 0 2 2\n")
            assertNull(AuthoredPanels.readSidecar(page))
        } finally {
            ComicPanelDetector.clearCache()
            dir.deleteRecursively()
        }
    }
}
