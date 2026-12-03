package org.hello.reader.core.engine

import org.hello.reader.core.engine.reader.ReaderMode
import org.hello.reader.core.engine.reader.ReaderStateMachine
import org.hello.reader.core.engine.smil.BookChapters
import org.hello.reader.core.engine.smil.ChapterParagraph
import org.hello.reader.core.engine.smil.EpubImageDimensionParser
import org.hello.reader.core.engine.smil.EpubOverlayExtractor
import org.hello.reader.core.model.Book
import org.hello.reader.core.model.BookMediaType
import org.hello.reader.core.util.ArchiveSecurity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Spine order and table-of-contents titles from the OPF, EPUB 3 nav and EPUB 2 NCX. */
class EpubNavigationTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun epub(vararg entries: Pair<String, String>): File {
        val file = tmp.newFile("book.epub")
        ZipOutputStream(file.outputStream()).use { zip ->
            entries.forEach { (name, body) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(body.trimIndent().toByteArray())
                zip.closeEntry()
            }
        }
        return file
    }

    private val container = "META-INF/container.xml" to """
        <container><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>
    """

    private fun chapter(heading: String, body: String) = """
        <html xmlns="http://www.w3.org/1999/xhtml"><body><h1>$heading</h1><p>$body</p></body></html>
    """

    @Test
    fun `e-book paragraphs follow the spine, not file names, and titles come from the nav document`() {
        val file = epub(
            container,
            "OEBPS/content.opf" to """
                <package><manifest>
                  <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
                  <item id="c2" href="Text/chapter%202.xhtml" media-type="application/xhtml+xml"/>
                  <item id="c10" href="Text/chapter10.xhtml" media-type="application/xhtml+xml"/>
                </manifest><spine><itemref idref="c2"/><itemref idref="c10"/></spine></package>
            """,
            "OEBPS/nav.xhtml" to """
                <html xmlns:epub="http://www.idpf.org/2007/ops"><body>
                  <nav epub:type="landmarks"><ol><li><a href="Text/chapter10.xhtml">Wrong list</a></li></ol></nav>
                  <nav epub:type="toc"><ol>
                    <li><a href="Text/chapter%202.xhtml#start">Second <em>Chapter</em></a></li>
                    <li><a href="Text/chapter10.xhtml">Tenth Chapter</a></li>
                  </ol></nav>
                </body></html>
            """,
            "OEBPS/Text/chapter10.xhtml" to chapter("Ten", "Later text."),
            "OEBPS/Text/chapter 2.xhtml" to chapter("Two", "Earlier text."),
        )

        val extracted = EpubOverlayExtractor.extract(file)!!
        assertEquals(listOf("Two", "Earlier text.", "Ten", "Later text."), extracted.sentences.map { it.text })
        assertEquals(
            mapOf("OEBPS/Text/chapter 2.xhtml" to "Second Chapter", "OEBPS/Text/chapter10.xhtml" to "Tenth Chapter"),
            extracted.tocTitles,
        )
    }

    @Test
    fun `EPUB 2 books take their titles from the NCX`() {
        val file = epub(
            container,
            "OEBPS/content.opf" to """
                <package><manifest>
                  <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
                  <item id="a" href="a.xhtml" media-type="application/xhtml+xml"/>
                </manifest><spine toc="ncx"><itemref idref="a"/></spine></package>
            """,
            "OEBPS/toc.ncx" to """
                <ncx><navMap>
                  <navPoint id="p1" playOrder="1">
                    <navLabel><text>Opening</text></navLabel>
                    <content src="a.xhtml#top"/>
                  </navPoint>
                </navMap></ncx>
            """,
            "OEBPS/a.xhtml" to chapter("A", "Body."),
        )

        val extracted = EpubOverlayExtractor.extract(file)!!
        assertEquals(mapOf("OEBPS/a.xhtml" to "Opening"), extracted.tocTitles)
    }

    @Test
    fun `single xhtml file with multiple chapters recognizes chapter starts and titles`() {
        val file = epub(
            container,
            "OEBPS/content.opf" to """
                <package><manifest>
                  <item id="c1" href="Text/book.xhtml" media-type="application/xhtml+xml"/>
                </manifest><spine><itemref idref="c1"/></spine></package>
            """,
            "OEBPS/nav.xhtml" to """
                <html xmlns:epub="http://www.idpf.org/2007/ops"><body>
                  <nav epub:type="toc"><ol>
                    <li><a href="Text/book.xhtml#ch1">Chapter One</a></li>
                    <li><a href="Text/book.xhtml#ch2">Chapter Two</a></li>
                  </ol></nav>
                </body></html>
            """,
            "OEBPS/Text/book.xhtml" to """
                <html><body>
                  <h1 id="ch1">Chapter One</h1>
                  <p>First paragraph of chapter one.</p>
                  <h1 id="ch2">Chapter Two</h1>
                  <p>First paragraph of chapter two.</p>
                </body></html>
            """,
        )

        val extracted = EpubOverlayExtractor.extract(file)!!
        assertEquals(listOf("p_1", "p_2", "p_3", "p_4"), extracted.sentences.map { it.elementId })
        val chapterStarts = extracted.sentences.filter { it.isChapterStart }
        assertEquals(2, chapterStarts.size)
        assertEquals("Chapter One", chapterStarts[0].chapterTitle)
        assertEquals("Chapter Two", chapterStarts[1].chapterTitle)
    }

    @Test
    fun `duplicate html ids across files still produce unique sequential paragraph ids`() {
        val file = epub(
            container,
            "OEBPS/content.opf" to """
                <package><manifest>
                  <item id="c1" href="Text/ch1.xhtml" media-type="application/xhtml+xml"/>
                  <item id="c2" href="Text/ch2.xhtml" media-type="application/xhtml+xml"/>
                </manifest><spine><itemref idref="c1"/><itemref idref="c2"/></spine></package>
            """,
            "OEBPS/Text/ch1.xhtml" to """
                <html><body>
                  <p id="p1">First paragraph in file 1.</p>
                  <p id="p2">Second paragraph in file 1.</p>
                </body></html>
            """,
            "OEBPS/Text/ch2.xhtml" to """
                <html><body>
                  <p id="p1">First paragraph in file 2, repeating id p1.</p>
                  <p id="p2">Second paragraph in file 2, repeating id p2.</p>
                </body></html>
            """,
        )

        val extracted = EpubOverlayExtractor.extract(file)!!
        val ids = extracted.sentences.map { it.elementId }
        assertEquals(listOf("p_1", "p_2", "p_3", "p_4"), ids)
        assertEquals(4, ids.toSet().size)
    }

    @Test
    fun `reading position and chapter changes are recorded in reading mode`() {
        val machine = ReaderStateMachine(clock = { 0L })
        machine.openBook(
            Book(id = "b", serverId = "s", title = "T", authors = emptyList(), mediaType = BookMediaType.EBOOK_ONLY),
        )
        machine.onReadingPositionChanged("p_7", 42f)
        machine.onChapterChanged(3, "Four")

        val mode = machine.state.value as ReaderMode.ReadingOnly
        assertEquals("p_7", mode.activeSentenceId)
        assertEquals(42f, mode.progressPercent)
        assertEquals(3, mode.chapterIndex)
        assertEquals("Four", mode.chapterTitle)
        assertEquals("p_7", machine.toSyncCheckpoint("s", "u")!!.activeSentenceId)
    }

    @Test
    fun `multi-file readalouds extract all audio tracks and map per-chapter relative clip timings to a continuous timeline`() {
        val audioDir = tmp.newFolder("audio-out")
        val file = epub(
            container,
            "OEBPS/content.opf" to """
                <package><manifest>
                  <item id="c1" href="Text/ch1.xhtml" media-type="application/xhtml+xml" media-overlay="s1"/>
                  <item id="c2" href="Text/ch2.xhtml" media-type="application/xhtml+xml" media-overlay="s2"/>
                  <item id="s1" href="Smil/ch1.smil" media-type="application/smil+xml"/>
                  <item id="s2" href="Smil/ch2.smil" media-type="application/smil+xml"/>
                  <item id="a1" href="Audio/ch1.mp3" media-type="audio/mpeg"/>
                  <item id="a2" href="Audio/ch2.mp3" media-type="audio/mpeg"/>
                </manifest><spine><itemref idref="c1"/><itemref idref="c2"/></spine></package>
            """,
            "OEBPS/Smil/ch1.smil" to """
                <smil><body>
                  <par><text src="../Text/ch1.xhtml#p1"/><audio src="../Audio/ch1.mp3" clipBegin="0s" clipEnd="10s"/></par>
                  <par><text src="../Text/ch1.xhtml#p2"/><audio src="../Audio/ch1.mp3" clipBegin="10s" clipEnd="25s"/></par>
                </body></smil>
            """,
            "OEBPS/Smil/ch2.smil" to """
                <smil><body>
                  <par><text src="../Text/ch2.xhtml#p3"/><audio src="../Audio/ch2.mp3" clipBegin="0s" clipEnd="15s"/></par>
                  <par><text src="../Text/ch2.xhtml#p4"/><audio src="../Audio/ch2.mp3" clipBegin="15s" clipEnd="30s"/></par>
                </body></smil>
            """,
            "OEBPS/Text/ch1.xhtml" to """<html><body><p id="p1">Chapter 1 start.</p><p id="p2">Chapter 1 end.</p></body></html>""",
            "OEBPS/Text/ch2.xhtml" to """<html><body><p id="p3">Chapter 2 start.</p><p id="p4">Chapter 2 end.</p></body></html>""",
            "OEBPS/Audio/ch1.mp3" to "AUDIO_CH1_DATA",
            "OEBPS/Audio/ch2.mp3" to "AUDIO_CH2_DATA",
        )

        val extracted = EpubOverlayExtractor.extract(file, audioOutputDir = audioDir)!!
        assertEquals(2, extracted.audioTracks.size)
        assertEquals(0L, extracted.audioTracks[0].startOffsetMs)
        assertEquals(25_000L, extracted.audioTracks[0].durationMs)
        assertEquals(25_000L, extracted.audioTracks[1].startOffsetMs)
        assertEquals(30_000L, extracted.audioTracks[1].durationMs)

        // Chapter 1 nodes are 0..10s and 10..25s
        assertEquals(0L, extracted.smilNodes[0].clipBeginMs)
        assertEquals(10_000L, extracted.smilNodes[0].clipEndMs)
        assertEquals(10_000L, extracted.smilNodes[1].clipBeginMs)
        assertEquals(25_000L, extracted.smilNodes[1].clipEndMs)

        // Chapter 2 nodes restart at 0 in their file, but are mapped to 25s..40s and 40s..55s!
        assertEquals(25_000L, extracted.smilNodes[2].clipBeginMs)
        assertEquals(40_000L, extracted.smilNodes[2].clipEndMs)
        assertEquals(40_000L, extracted.smilNodes[3].clipBeginMs)
        assertEquals(55_000L, extracted.smilNodes[3].clipEndMs)

        // Sentences also reflect the continuous timeline
        assertEquals(25_000L, extracted.sentences[2].clipBeginMs)
        assertEquals(40_000L, extracted.sentences[2].clipEndMs)
    }

    @Test
    fun `e-book with audio file containing space in name extracts audio successfully`() {
        val audioDir = tmp.newFolder("audio_spaces")
        val file = epub(
            container,
            "OEBPS/content.opf" to """
                <package><manifest>
                  <item id="c1" href="Text/ch1.xhtml" media-type="application/xhtml+xml" media-overlay="smil1"/>
                  <item id="smil1" href="Media/ch1.smil" media-type="application/smil+xml"/>
                  <item id="a1" href="Audio/chapter%20one.mp3" media-type="audio/mpeg"/>
                </manifest><spine><itemref idref="c1"/></spine></package>
            """,
            "OEBPS/Media/ch1.smil" to """
                <smil xmlns="http://www.w3.org/ns/SMIL" version="3.0"><body>
                  <par><text src="../Text/ch1.xhtml#p1"/><audio src="../Audio/chapter one.mp3" clipBegin="0s" clipEnd="10s"/></par>
                </body></smil>
            """,
            "OEBPS/Text/ch1.xhtml" to """<html><body><p id="p1">Chapter 1 content.</p></body></html>""",
            "OEBPS/Audio/chapter one.mp3" to "AUDIO_DATA_WITH_SPACES",
        )

        val extracted = EpubOverlayExtractor.extract(file, audioOutputDir = audioDir)!!
        assertEquals(1, extracted.audioTracks.size)
        val extractedAudioFile = extracted.audioTracks[0].file
        org.junit.Assert.assertNotNull(extractedAudioFile)
        assertTrue(extractedAudioFile!!.exists())
        assertEquals("audio_0_chapter one.mp3", extractedAudioFile.name)
    }

    private fun pngHeaderBytes(width: Int, height: Int): ByteArray = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
        0x00, 0x00, 0x00, 0x0D,
        'I'.code.toByte(), 'H'.code.toByte(), 'D'.code.toByte(), 'R'.code.toByte(),
        ((width ushr 24) and 0xFF).toByte(),
        ((width ushr 16) and 0xFF).toByte(),
        ((width ushr 8) and 0xFF).toByte(),
        (width and 0xFF).toByte(),
        ((height ushr 24) and 0xFF).toByte(),
        ((height ushr 16) and 0xFF).toByte(),
        ((height ushr 8) and 0xFF).toByte(),
        (height and 0xFF).toByte(),
    )

    private fun jpegHeaderBytes(width: Int, height: Int): ByteArray = byteArrayOf(
        0xFF.toByte(), 0xD8.toByte(),
        0xFF.toByte(), 0xE0.toByte(), 0x00, 0x04, 0x00, 0x00,
        0xFF.toByte(), 0xC0.toByte(), 0x00, 0x0B, 0x08,
        ((height ushr 8) and 0xFF).toByte(), (height and 0xFF).toByte(),
        ((width ushr 8) and 0xFF).toByte(), (width and 0xFF).toByte(),
        0x03, 0x01, 0x11, 0x00,
    )

    private fun webpVp8xBytes(width: Int, height: Int): ByteArray {
        val w = width - 1
        val h = height - 1
        return byteArrayOf(
            'R'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), 'F'.code.toByte(),
            0x1A, 0x00, 0x00, 0x00,
            'W'.code.toByte(), 'E'.code.toByte(), 'B'.code.toByte(), 'P'.code.toByte(),
            'V'.code.toByte(), 'P'.code.toByte(), '8'.code.toByte(), 'X'.code.toByte(),
            0x0A, 0x00, 0x00, 0x00,
            0x00, 0x00, 0x00, 0x00,
            (w and 0xFF).toByte(), ((w ushr 8) and 0xFF).toByte(), ((w ushr 16) and 0xFF).toByte(),
            (h and 0xFF).toByte(), ((h ushr 8) and 0xFF).toByte(), ((h ushr 16) and 0xFF).toByte(),
        )
    }

    private fun epubBinary(entries: Map<String, ByteArray>): File {
        val file = tmp.newFile("comic-multi-${System.nanoTime()}.epub")
        ZipOutputStream(file.outputStream()).use { zip ->
            entries.forEach { (name, bytes) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return file
    }

    @Test
    fun `EpubImageDimensionParser parses PNG, JPEG, GIF, BMP, WebP, and SVG dimensions`() {
        val png = EpubImageDimensionParser.parse(pngHeaderBytes(800, 1200), "page1.png")
        assertEquals(EpubImageDimensionParser.ImageDimensions(800, 1200), png)

        val jpeg = EpubImageDimensionParser.parse(jpegHeaderBytes(1000, 1500), "page2.jpg")
        assertEquals(EpubImageDimensionParser.ImageDimensions(1000, 1500), jpeg)

        val webp = EpubImageDimensionParser.parse(webpVp8xBytes(1200, 1800), "page3.webp")
        assertEquals(EpubImageDimensionParser.ImageDimensions(1200, 1800), webp)

        val gif = byteArrayOf('G'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), '8'.code.toByte(), '9'.code.toByte(), 'a'.code.toByte(), 0x40, 0x01, 0xF0.toByte(), 0x00)
        assertEquals(EpubImageDimensionParser.ImageDimensions(320, 240), EpubImageDimensionParser.parse(gif, "anim.gif"))

        val svgAbsolute = """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 900 1400" width="900" height="1400"/>"""
        assertEquals(EpubImageDimensionParser.ImageDimensions(900, 1400, hasIntrinsicSize = true), EpubImageDimensionParser.parseSvgAttributes(svgAbsolute))

        val svgPercent = """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 900 1400" width="100%" height="100%"/>"""
        val percentDims = EpubImageDimensionParser.parseSvgAttributes(svgPercent)!!
        assertFalse(percentDims.hasIntrinsicSize)
        assertEquals(1400f / 900f, percentDims.height.toFloat() / percentDims.width.toFloat(), 0.01f)
    }

    @Test
    fun `comic book EPUB 3 extracts SVG-wrapped, img, and direct-image spine pages with RTL direction`() {
        val file = epubBinary(
            mapOf(
                "META-INF/container.xml" to """<container><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""".toByteArray(),
                "OEBPS/content.opf" to """
                    <package xmlns:rendition="http://www.idpf.org/vocab/rendition/#">
                      <metadata>
                        <meta property="rendition:layout">pre-paginated</meta>
                      </metadata>
                      <manifest>
                        <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
                        <item id="p1" href="Text/page1.xhtml" media-type="application/xhtml+xml"/>
                        <item id="p2" href="Text/page2.xhtml" media-type="application/xhtml+xml"/>
                        <item id="p3" href="Images/p3.webp" media-type="image/webp"/>
                        <item id="img1" href="Images/p1.png" media-type="image/png"/>
                        <item id="img2" href="Images/p2.jpg" media-type="image/jpeg"/>
                      </manifest>
                      <spine page-progression-direction="rtl">
                        <itemref idref="p1"/>
                        <itemref idref="p2"/>
                        <itemref idref="p3"/>
                      </spine>
                    </package>
                """.trimIndent().toByteArray(),
                "OEBPS/nav.xhtml" to """
                    <html><body>
                      <nav role="doc-toc"><ol>
                        <li><a href="Text/page1.xhtml">Issue 1</a></li>
                        <li><a href="Images/p3.webp">Splash Page</a></li>
                      </ol></nav>
                    </body></html>
                """.trimIndent().toByteArray(),
                "OEBPS/Text/page1.xhtml" to """
                    <html><body>
                      <svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" viewBox="0 0 800 1200" width="100%" height="100%">
                        <image width="800" height="1200" xlink:href="../Images/p1.png"/>
                      </svg>
                    </body></html>
                """.trimIndent().toByteArray(),
                "OEBPS/Text/page2.xhtml" to """<html><body><div><img src="../Images/p2.jpg" alt="Panel Two"/></div></body></html>""".toByteArray(),
                "OEBPS/Images/p1.png" to pngHeaderBytes(800, 1200),
                "OEBPS/Images/p2.jpg" to jpegHeaderBytes(1000, 1500),
                "OEBPS/Images/p3.webp" to webpVp8xBytes(1200, 1800),
            ),
        )

        val extracted = EpubOverlayExtractor.extract(file)
        assertNotNull(extracted)
        extracted!!
        assertTrue(extracted.isFixedLayoutOrComic)
        assertEquals("rtl", extracted.pageProgressionDirection)
        assertEquals(3, extracted.sentences.size)

        assertTrue(extracted.sentences.all { it.isFullPageImage })
        assertTrue(extracted.sentences.all { it.imageFile?.isFile == true })
        assertEquals(800, extracted.sentences[0].imageWidth)
        assertEquals(1200, extracted.sentences[0].imageHeight)
        assertEquals(1000, extracted.sentences[1].imageWidth)
        assertEquals(1500, extracted.sentences[1].imageHeight)
        assertEquals("Panel Two", extracted.sentences[1].imageAlt)
        assertEquals(1200, extracted.sentences[2].imageWidth)
        assertEquals(1800, extracted.sentences[2].imageHeight)
        assertEquals("Splash Page", extracted.sentences[2].chapterTitle)
    }

    @Test
    fun `multi-content EPUB 3 supports multiple works, inline and full-page images, and intra-file chapters`() {
        val file = epubBinary(
            mapOf(
                "META-INF/container.xml" to """
                    <container><rootfiles>
                      <rootfile full-path="Work1/content.opf" media-type="application/oebps-package+xml"/>
                      <rootfile full-path="Work2/comic.opf" media-type="application/oebps-package+xml"/>
                    </rootfiles></container>
                """.trimIndent().toByteArray(),
                "Work1/content.opf" to """
                    <package><manifest>
                      <item id="nav1" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
                      <item id="anthology" href="anthology.xhtml" media-type="application/xhtml+xml"/>
                      <item id="ill" href="fig.png" media-type="image/png"/>
                    </manifest><spine><itemref idref="anthology"/></spine></package>
                """.trimIndent().toByteArray(),
                "Work2/comic.opf" to """
                    <package><manifest>
                      <item id="nav2" href="nav2.xhtml" media-type="application/xhtml+xml" properties="nav"/>
                      <item id="cpage" href="comic.xhtml" media-type="application/xhtml+xml" properties="rendition:layout-pre-paginated"/>
                      <item id="cimg" href="panel.jpg" media-type="image/jpeg"/>
                    </manifest><spine><itemref idref="cpage"/></spine></package>
                """.trimIndent().toByteArray(),
                "Work1/nav.xhtml" to """
                    <html><body>
                      <nav epub:type="toc">
                        <nav aria-label="inner"><ol><li><a href="anthology.xhtml#s1">Story One</a></li></ol></nav>
                        <ol><li><a href="anthology.xhtml#s2">Story Two</a></li></ol>
                      </nav>
                    </body></html>
                """.trimIndent().toByteArray(),
                "Work2/nav2.xhtml" to """<html><body><nav role="doc-toc"><ol><li><a href="comic.xhtml">Bonus Comic</a></li></ol></nav></body></html>""".toByteArray(),
                "Work1/anthology.xhtml" to """
                    <html><body>
                      <h1 id="s1">Story One</h1>
                      <p>Opening paragraph.</p>
                      <figure><img src="fig.png" alt="Small diagram"/><figcaption>Diagram caption</figcaption></figure>
                      <h1 id="s2">Story Two</h1>
                      <div>Standalone leaf div text.</div>
                    </body></html>
                """.trimIndent().toByteArray(),
                "Work2/comic.xhtml" to """<html><body><img src="panel.jpg" alt="Comic Splash"/></body></html>""".toByteArray(),
                "Work1/fig.png" to pngHeaderBytes(300, 200),
                "Work2/panel.jpg" to jpegHeaderBytes(900, 1300),
            ),
        )

        val extracted = EpubOverlayExtractor.extract(file)!!
        val imgSegments = extracted.sentences.filter { it.imageFile != null }
        assertEquals(2, imgSegments.size)
        // Small inline diagram inside text document is NOT full-page
        assertFalse(imgSegments[0].isFullPageImage)
        assertEquals(300, imgSegments[0].imageWidth)
        // Pre-paginated comic spine item IS full-page
        assertTrue(imgSegments[1].isFullPageImage)
        assertEquals(900, imgSegments[1].imageWidth)
        assertTrue(extracted.sentences.any { it.text == "Standalone leaf div text." })
        assertTrue(extracted.sentences.any { it.text == "Diagram caption" })

        val chapters = BookChapters.build(
            paragraphs = extracted.sentences.map {
                ChapterParagraph(it.elementId, it.textHref, it.text, it.clipBeginMs, it.clipEndMs, it.isChapterStart, it.chapterTitle)
            },
            tocTitles = extracted.tocTitles,
            timed = false,
        )
        assertEquals(listOf("Story One", "Story Two", "Bonus Comic"), chapters.chapters.map { it.title })
    }

    @Test
    fun `hybrid EPUB 3 merges SMIL audio chapters, unattached illustrations, and non-SMIL comic pages`() {
        val audioDir = tmp.newFolder("hybrid-audio")
        val file = epubBinary(
            mapOf(
                "META-INF/container.xml" to """<container><rootfiles><rootfile full-path="OEBPS/content.opf"/></rootfiles></container>""".toByteArray(),
                "OEBPS/content.opf" to """
                    <package><manifest>
                      <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
                      <item id="cov" href="Text/cover.xhtml" media-type="application/xhtml+xml"/>
                      <item id="ch1" href="Text/ch1.xhtml" media-type="application/xhtml+xml" media-overlay="sm1"/>
                      <item id="bonus" href="Text/bonus.xhtml" media-type="application/xhtml+xml"/>
                      <item id="sm1" href="Smil/ch1.smil" media-type="application/smil+xml"/>
                      <item id="a1" href="Audio/ch1.mp3" media-type="audio/mpeg"/>
                      <item id="icov" href="Images/cover.png" media-type="image/png"/>
                      <item id="iplate" href="Images/plate.png" media-type="image/png"/>
                      <item id="ibonus" href="Images/bonus.jpg" media-type="image/jpeg"/>
                    </manifest><spine>
                      <itemref idref="cov"/>
                      <itemref idref="ch1"/>
                      <itemref idref="bonus"/>
                    </spine></package>
                """.trimIndent().toByteArray(),
                "OEBPS/nav.xhtml" to """
                    <html><body><nav epub:type="toc"><ol>
                      <li><a href="Text/cover.xhtml">Cover</a></li>
                      <li><a href="Text/ch1.xhtml">Narrated Chapter</a></li>
                      <li><a href="Text/bonus.xhtml">Comic Bonus</a></li>
                    </ol></nav></body></html>
                """.trimIndent().toByteArray(),
                "OEBPS/Text/cover.xhtml" to """<html><body><img src="../Images/cover.png"/></body></html>""".toByteArray(),
                "OEBPS/Text/ch1.xhtml" to """
                    <html><body>
                      <p><span id="s1">First spoken sentence.</span></p>
                      <figure><img src="../Images/plate.png" alt="Mid-chapter illustration"/></figure>
                      <p><span id="s2">Second spoken sentence.</span></p>
                    </body></html>
                """.trimIndent().toByteArray(),
                "OEBPS/Text/bonus.xhtml" to """<html><body><svg viewBox="0 0 800 1200"><image xlink:href="../Images/bonus.jpg"/></svg></body></html>""".toByteArray(),
                "OEBPS/Smil/ch1.smil" to """
                    <smil><body>
                      <par><text src="../Text/ch1.xhtml#s1"/><audio src="../Audio/ch1.mp3" clipBegin="0s" clipEnd="5s"/></par>
                      <par><text src="../Text/ch1.xhtml#s2"/><audio src="../Audio/ch1.mp3" clipBegin="5s" clipEnd="12s"/></par>
                    </body></smil>
                """.trimIndent().toByteArray(),
                "OEBPS/Audio/ch1.mp3" to "AUDIO_DATA".toByteArray(),
                "OEBPS/Images/cover.png" to pngHeaderBytes(800, 1200),
                "OEBPS/Images/plate.png" to pngHeaderBytes(350, 250),
                "OEBPS/Images/bonus.jpg" to jpegHeaderBytes(800, 1200),
            ),
        )

        val extracted = EpubOverlayExtractor.extract(file, audioOutputDir = audioDir)!!
        assertEquals(5, extracted.sentences.size)
        // Order: cover image -> s1 -> unattached plate -> s2 -> bonus comic
        assertTrue(extracted.sentences[0].isFullPageImage)
        assertEquals("First spoken sentence.", extracted.sentences[1].text)
        assertNotNull(extracted.sentences[2].imageFile)
        assertFalse(extracted.sentences[2].isFullPageImage)
        assertEquals("Second spoken sentence.", extracted.sentences[3].text)
        assertTrue(extracted.sentences[4].isFullPageImage)

        val chapters = BookChapters.build(
            paragraphs = extracted.sentences.map {
                ChapterParagraph(it.elementId, it.textHref, it.text, it.clipBeginMs, it.clipEndMs, it.isChapterStart, it.chapterTitle)
            },
            tocTitles = extracted.tocTitles,
            timed = true,
        )
        assertEquals(listOf("Cover", "Narrated Chapter", "Comic Bonus"), chapters.chapters.map { it.title })
        assertTrue(chapters.hasTiming)
        assertEquals(1, chapters.indexAt(3_000L))
        assertEquals(0L, chapters[1]?.startMs)
        assertEquals(12_000L, chapters[1]?.endMs)
    }

    @Test
    fun `extract parses HTML tables and EPUB 3 footnotes while suppressing aside body`() {
        val audioDir = tmp.newFolder("footnote_table_out")
        val file = epubBinary(
            mapOf(
                "META-INF/container.xml" to """
                    <container version="1.0"><rootfiles><rootfile full-path="OEBPS/content.opf"/></rootfiles></container>
                """.trimIndent().toByteArray(),
                "OEBPS/content.opf" to """
                    <package><manifest>
                      <item id="ch1" href="Text/ch1.xhtml" media-type="application/xhtml+xml"/>
                    </manifest><spine>
                      <itemref idref="ch1"/>
                    </spine></package>
                """.trimIndent().toByteArray(),
                "OEBPS/Text/ch1.xhtml" to """
                    <html xmlns:epub="http://www.idpf.org/2007/ops"><body>
                      <h1>Chapter One</h1>
                      <p id="p1">First documented fact<a epub:type="noteref" href="#fn1">1</a> in prose.</p>
                      <table>
                        <tr><th>Name</th><th>Score</th></tr>
                        <tr><td>Ada</td><td>100</td></tr>
                      </table>
                      <aside id="fn1" epub:type="footnote"><p>Detailed citation for fact one.</p></aside>
                    </body></html>
                """.trimIndent().toByteArray(),
            ),
        )

        val extracted = EpubOverlayExtractor.extract(file, audioOutputDir = audioDir)!!
        val texts = extracted.sentences.map { it.text }
        assertTrue(texts.any { it.contains("Name | Score") })
        assertTrue(texts.any { it.contains("Ada | 100") })
        assertFalse(texts.any { it.contains("Detailed citation for fact one.") })

        val annotated = extracted.sentences.first { it.text.contains("First documented fact") }
        assertEquals("1", annotated.footnoteLabel)
        assertEquals("Detailed citation for fact one.", annotated.footnoteText)
    }

    @Test
    fun `extract blocks external and traversal image sources while allowing safe relative images`() {
        val audioDir = tmp.newFolder("safe_images_out")
        val file = epubBinary(
            mapOf(
                "META-INF/container.xml" to """
                    <container version="1.0"><rootfiles><rootfile full-path="OEBPS/content.opf"/></rootfiles></container>
                """.trimIndent().toByteArray(),
                "OEBPS/content.opf" to """
                    <package><manifest>
                      <item id="ch1" href="Text/ch1.xhtml" media-type="application/xhtml+xml"/>
                      <item id="safe" href="Images/safe.png" media-type="image/png"/>
                    </manifest><spine>
                      <itemref idref="ch1"/>
                    </spine></package>
                """.trimIndent().toByteArray(),
                "OEBPS/Text/ch1.xhtml" to """
                    <html><body>
                      <p>Intro text.</p>
                      <img src="https://evil.example/tracker.png" alt="tracker"/>
                      <img src="file:///etc/passwd" alt="local"/>
                      <img src="../../outside.png" alt="traversal"/>
                      <img src="../Images/safe.png" alt="Safe panel"/>
                    </body></html>
                """.trimIndent().toByteArray(),
                "OEBPS/Images/safe.png" to pngHeaderBytes(600, 900),
            ),
        )

        val extracted = EpubOverlayExtractor.extract(file, audioOutputDir = audioDir)!!
        val imageSegments = extracted.sentences.filter { it.imageFile != null }
        assertEquals(1, imageSegments.size)
        assertEquals("Safe panel", imageSegments.first().imageAlt)
    }

    @Test
    fun `H9 parse checks binary image headers before svg extension or embedded svg attributes`() {
        val pngBytes = pngHeaderBytes(20_000, 20_000) + "<svg width='10' height='10'/>".toByteArray()
        val pngNoTag = pngHeaderBytes(20_000, 20_000) + " width='10' height='10'".toByteArray()
        val jpgBytes = jpegHeaderBytes(20_000, 20_000) + "<svg width='10' height='10'/>".toByteArray()

        val pngAsPng = EpubImageDimensionParser.parse(pngBytes, "a.png")
        val pngAsSvg = EpubImageDimensionParser.parse(pngBytes, "a.svg")
        val pngNoTagAsSvg = EpubImageDimensionParser.parse(pngNoTag, "a.svg")
        val jpgAsSvg = EpubImageDimensionParser.parse(jpgBytes, "b.SVG")

        assertEquals(EpubImageDimensionParser.ImageDimensions(20_000, 20_000), pngAsPng)
        assertEquals("20000x20000 PNG named .svg must not spoof 10x10 SVG dims", pngAsPng, pngAsSvg)
        assertEquals("20000x20000 PNG named .svg without <svg> must still return PNG dims", pngAsPng, pngNoTagAsSvg)
        assertEquals(EpubImageDimensionParser.ImageDimensions(20_000, 20_000), jpgAsSvg)
        assertFalse(ArchiveSecurity.isSafeImageDimensions(pngAsSvg!!.width, pngAsSvg.height))
    }

    @Test
    fun `H5 unattached image with its own id stays in chapter order after preceding narrated sentence`() {
        val file = epubBinary(
            mapOf(
                "META-INF/container.xml" to """<container><rootfiles><rootfile full-path="O/c.opf"/></rootfiles></container>""".toByteArray(),
                "O/c.opf" to """
                    <package><manifest>
                      <item id="d" href="T/one.xhtml" media-type="application/xhtml+xml" media-overlay="s"/>
                      <item id="s" href="S/one.smil" media-type="application/smil+xml"/>
                      <item id="m" href="T/m.png" media-type="image/png"/>
                      <item id="a" href="a.mp3" media-type="audio/mpeg"/>
                    </manifest><spine><itemref idref="d"/></spine></package>
                """.trimIndent().toByteArray(),
                "O/T/one.xhtml" to """
                    <html><body>
                      <p id="s1">First</p>
                      <p id="s2">Second</p>
                      <figure id="fig"><img id="map" src="m.png" alt="Map"/></figure>
                      <p id="s3">Third</p>
                    </body></html>
                """.trimIndent().toByteArray(),
                "O/S/one.smil" to """
                    <smil><body>
                      <par><text src="../T/one.xhtml#s1"/><audio src="../a.mp3" clipBegin="0s" clipEnd="5s"/></par>
                      <par><text src="../T/one.xhtml#s2"/><audio src="../a.mp3" clipBegin="5s" clipEnd="10s"/></par>
                      <par><text src="../T/one.xhtml#s3"/><audio src="../a.mp3" clipBegin="10s" clipEnd="15s"/></par>
                    </body></smil>
                """.trimIndent().toByteArray(),
                "O/T/m.png" to pngHeaderBytes(600, 800),
                "O/a.mp3" to "AUDIO".toByteArray(),
            ),
        )

        val extracted = EpubOverlayExtractor.extract(file, audioOutputDir = tmp.newFolder("h5_audio"))!!
        // Must preserve: s1 ("First") -> s2 ("Second") -> map image -> s3 ("Third"), NOT jump map image to index 0
        assertEquals(4, extracted.sentences.size)
        assertEquals("First", extracted.sentences[0].text)
        assertEquals("Second", extracted.sentences[1].text)
        assertEquals("Map", extracted.sentences[2].imageAlt)
        assertEquals("Third", extracted.sentences[3].text)
    }

    @Test
    fun `H8 multi-chapter extraction avoids quadratic slowdown and preserves footnotes`() {
        val body = (1..400).joinToString("") { """<p id="p$it">Sentence $it word word word.</p>""" }
        val entries = LinkedHashMap<String, String>()
        entries["META-INF/container.xml"] = """<container><rootfiles><rootfile full-path="O/c.opf"/></rootfiles></container>"""
        val manifest = (1..8).joinToString("") { """<item id="i$it" href="c$it.xhtml" media-type="application/xhtml+xml"/>""" }
        val spine = (1..8).joinToString("") { """<itemref idref="i$it"/>""" }
        entries["O/c.opf"] = "<package><manifest>$manifest</manifest><spine>$spine</spine></package>"
        for (c in 1..8) {
            val extra = if (c == 1) """<p id="fnref">Note ref<a epub:type="noteref" href="#fn1">1</a>.</p><aside id="fn1" epub:type="footnote"><p>Footnote body</p></aside>""" else ""
            entries["O/c$c.xhtml"] = "<html><body>$body$extra</body></html>"
        }
        val file = epub(*entries.entries.map { it.key to it.value }.toTypedArray())

        val start = System.nanoTime()
        val extracted = EpubOverlayExtractor.extract(file)!!
        val elapsedMs = (System.nanoTime() - start) / 1_000_000L

        assertEquals("1", extracted.sentences.first { it.text.startsWith("Note ref") }.footnoteLabel)
        assertEquals("Footnote body", extracted.sentences.first { it.text.startsWith("Note ref") }.footnoteText)
        assertTrue("Expected extraction under 3000ms, took ${elapsedMs}ms", elapsedMs < 3000L)
    }
}
