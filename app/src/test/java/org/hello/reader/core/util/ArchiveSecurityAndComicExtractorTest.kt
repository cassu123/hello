package org.hello.reader.core.util

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.hello.reader.core.engine.BookContentCache
import org.hello.reader.core.engine.smil.ComicAndPdfExtractor
import org.hello.reader.core.engine.smil.EpubSentenceSegment
import org.hello.reader.core.engine.smil.ExtractedEpubContent
import org.hello.reader.core.engine.smil.MarginCropBounds
import org.hello.reader.regression.SettledTemporaryFolder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ArchiveSecurityAndComicExtractorTest {

    @get:Rule
    val tmp = SettledTemporaryFolder()

    @Test
    fun `copyBounded and readBytesBounded enforce byte limits`() {
        val payload = ByteArray(128) { 0x42 }
        val okOut = ByteArrayOutputStream()
        val copied = ArchiveSecurity.copyBounded(ByteArrayInputStream(payload), okOut, 128L)
        assertEquals(128L, copied)
        assertEquals(128, okOut.size())

        val tooLarge = ByteArray(129) { 0x42 }
        assertThrows(IOException::class.java) {
            ArchiveSecurity.copyBounded(ByteArrayInputStream(tooLarge), ByteArrayOutputStream(), 128L)
        }
        assertThrows(IOException::class.java) {
            ArchiveSecurity.readBytesBounded(ByteArrayInputStream(tooLarge), 128L)
        }
    }

    @Test
    fun `isSafeRelativeArchiveHref allows internal paths and blocks traversal or schemes`() {
        assertTrue(ArchiveSecurity.isSafeRelativeArchiveHref("Images/page1.png"))
        assertTrue(ArchiveSecurity.isSafeRelativeArchiveHref("../Images/page1.png", baseEntryPath = "OEBPS/Text/ch1.xhtml"))
        assertTrue(ArchiveSecurity.isSafeRelativeArchiveHref("Images/cover+art.jpg", baseEntryPath = "OEBPS/ch1.xhtml"))

        assertFalse(ArchiveSecurity.isSafeRelativeArchiveHref(""))
        assertFalse(ArchiveSecurity.isSafeRelativeArchiveHref("../secret.png"))
        assertFalse(ArchiveSecurity.isSafeRelativeArchiveHref("../../etc/passwd", baseEntryPath = "OEBPS/ch1.xhtml"))
        assertFalse(ArchiveSecurity.isSafeRelativeArchiveHref("%2e%2e/%2e%2e/etc/passwd", baseEntryPath = "OEBPS/ch1.xhtml"))
        assertFalse(ArchiveSecurity.isSafeRelativeArchiveHref("https://evil.example/img.png"))
        assertFalse(ArchiveSecurity.isSafeRelativeArchiveHref("http://127.0.0.1/internal.png"))
        assertFalse(ArchiveSecurity.isSafeRelativeArchiveHref("file:///etc/passwd"))
        assertFalse(ArchiveSecurity.isSafeRelativeArchiveHref("content://media/external/images/1"))
        assertFalse(ArchiveSecurity.isSafeRelativeArchiveHref("javascript:alert(1)"))
        assertFalse(ArchiveSecurity.isSafeRelativeArchiveHref("data:image/png;base64,AAAA"))
        assertFalse(ArchiveSecurity.isSafeRelativeArchiveHref("//cdn.example.com/a.png"))
        assertFalse(ArchiveSecurity.isSafeRelativeArchiveHref("Images/bad\u0000.png"))
    }

    @Test
    fun `isSafeImageDimensions rejects zero, extreme axis, and pixel floods`() {
        assertTrue(ArchiveSecurity.isSafeImageDimensions(800, 1200))
        assertTrue(ArchiveSecurity.isSafeImageDimensions(ArchiveSecurity.MAX_IMAGE_DIMENSION_PX, 2_000))

        assertFalse(ArchiveSecurity.isSafeImageDimensions(0, 100))
        assertFalse(ArchiveSecurity.isSafeImageDimensions(100, -5))
        assertFalse(ArchiveSecurity.isSafeImageDimensions(ArchiveSecurity.MAX_IMAGE_DIMENSION_PX + 1, 100))
        // 10,000 x 10,000 = 100M pixels > MAX_IMAGE_TOTAL_PIXELS (36M)
        assertFalse(ArchiveSecurity.isSafeImageDimensions(10_000, 10_000))
    }

    @Test
    fun `hasPdfMagicHeader validates PDF signature within header window`() {
        val validPdf = tmp.newFile("valid.pdf").apply {
            writeBytes("%PDF-1.7\n1 0 obj\n<<>>\nendobj\n".toByteArray(Charsets.US_ASCII))
        }
        val offsetPdf = tmp.newFile("offset.pdf").apply {
            writeBytes(("    \n%PDF-1.4\n").toByteArray(Charsets.US_ASCII))
        }
        val fakePdf = tmp.newFile("fake.pdf").apply {
            writeBytes(pngHeaderBytes(100, 100))
        }
        val tinyPdf = tmp.newFile("tiny.pdf").apply {
            writeBytes(byteArrayOf('%'.code.toByte(), 'P'.code.toByte()))
        }

        assertTrue(ArchiveSecurity.hasPdfMagicHeader(validPdf))
        assertTrue(ArchiveSecurity.hasPdfMagicHeader(offsetPdf))
        assertFalse(ArchiveSecurity.hasPdfMagicHeader(fakePdf))
        assertFalse(ArchiveSecurity.hasPdfMagicHeader(tinyPdf))
    }

    @Test
    fun `computeAutoCropBounds crops uniform margins and keeps full bleed`() {
        val lightWithMargins = ComicAndPdfExtractor.computeAutoCropBounds(
            width = 100,
            height = 100,
            pixelBrightnessAt = { x, y ->
                if (x in 10 until 90 && y in 12 until 88) 40 else 255
            },
        )
        assertEquals(MarginCropBounds(10, 12, 90, 88), lightWithMargins)

        val darkWithMargins = ComicAndPdfExtractor.computeAutoCropBounds(
            width = 100,
            height = 100,
            pixelBrightnessAt = { x, y ->
                if (x in 8 until 92 && y in 6 until 94) 210 else 5
            },
        )
        assertEquals(MarginCropBounds(8, 6, 92, 94), darkWithMargins)

        val fullBleed = ComicAndPdfExtractor.computeAutoCropBounds(
            width = 100,
            height = 100,
            pixelBrightnessAt = { x, y -> ((x * 7 + y * 13) % 180) + 30 },
        )
        assertEquals(MarginCropBounds(0, 0, 100, 100), fullBleed)
    }

    @Test
    fun `parseComicInfoXml extracts title, manga RTL flag, and bookmarks`() {
        val xml = """
            <ComicInfo>
              <Title>Akira Vol. 1</Title>
              <Manga>YesAndRightToLeft</Manga>
              <Pages>
                <Page Image="0" Type="FrontCover" />
                <Page Image="4" Bookmark="Act II" />
              </Pages>
            </ComicInfo>
        """.trimIndent()

        val meta = ComicAndPdfExtractor.parseComicInfoXml(xml)
        assertEquals("Akira Vol. 1", meta.title)
        assertTrue(meta.isRtl)
        assertEquals(mapOf(0 to "Cover", 4 to "Act II"), meta.pageBookmarks)
    }

    @Test
    fun `extractCbz sorts pages naturally, filters metadata junk, and skips oversized pixels`() {
        val cbz = tmp.newFile("comic.cbz")
        val cacheDir = tmp.newFolder("cbz_cache")
        val comicInfo = """
            <ComicInfo>
              <Title>Space Opera</Title>
              <Manga>YesAndRightToLeft</Manga>
              <Pages>
                <Page Image="0" Type="FrontCover" />
                <Page Image="1" Bookmark="Chapter 2" />
              </Pages>
            </ComicInfo>
        """.trimIndent()

        ZipOutputStream(cbz.outputStream()).use { zip ->
            val entries = mapOf(
                "ComicInfo.xml" to comicInfo.toByteArray(Charsets.UTF_8),
                "__MACOSX/._page1.png" to pngHeaderBytes(800, 1200),
                "page10.png" to pngHeaderBytes(900, 1400),
                "page1.png" to pngHeaderBytes(800, 1200),
                "page2.png" to pngHeaderBytes(850, 1300),
                "z_bomb.png" to pngHeaderBytes(20_000, 20_000),
            )
            entries.forEach { (name, bytes) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }

        val extracted = ComicAndPdfExtractor.extractCbz(cbz, cacheDir = cacheDir)
        assertNotNull(extracted)
        checkNotNull(extracted)
        assertTrue(extracted.isFixedLayoutOrComic)
        assertEquals("rtl", extracted.pageProgressionDirection)
        // The oversized page keeps its place with a warning instead of disappearing.
        assertEquals(4, extracted.sentences.size)
        assertEquals(listOf(800, 850, 900, null), extracted.sentences.map { it.imageWidth })
        assertEquals("\u26A0 z_bomb.png", extracted.sentences[3].text)
        assertEquals("Space Opera", extracted.sentences[0].chapterTitle)
        assertEquals("Chapter 2", extracted.sentences[1].chapterTitle)
        assertNull(extracted.sentences[2].chapterTitle)
        extracted.sentences.take(3).forEach { seg ->
            val f: File = checkNotNull(seg.imageFile)
            assertTrue(f.isFile)
            assertTrue(f.canonicalPath.startsWith(cacheDir.canonicalPath))
        }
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

    @Test
    fun `H3 BookContentCache preserves lazy PDF pages and evicts epub_images by LRU and source deletion`() {
        val cacheDir = tmp.newFolder("h3_cache")
        val filesDir = tmp.newFolder("h3_files")
        val sourcePdf = File(filesDir, "books/novel.pdf").apply {
            parentFile?.mkdirs()
            writeBytes("%PDF-1.4\n".toByteArray())
        }
        val imagesRoot = File(cacheDir, "epub_images").apply { mkdirs() }
        val bookDir = File(imagesRoot, "deadbeef").apply { mkdirs() }
        File(bookDir, ".pdf_source").writeText(sourcePdf.canonicalPath)
        val page1 = File(bookDir, "pdf_page_0001.png").apply { writeBytes(pngHeaderBytes(720, 1080)) }
        val page2Lazy = File(bookDir, "pdf_page_0002.png") // not yet rendered on disk

        val content = ExtractedEpubContent(
            smilNodes = emptyList(),
            sentences = listOf(
                EpubSentenceSegment("pdf_1", "pdf_page_1", "", "", 0L, 5000L, true, "novel", imageFile = page1, imageWidth = 720, imageHeight = 1080, isFullPageImage = true),
                EpubSentenceSegment("pdf_2", "pdf_page_2", "", "", 5000L, 10000L, false, null, imageFile = page2Lazy, imageWidth = 720, imageHeight = 1080, isFullPageImage = true),
            ),
            extractedAudioFile = null,
            tocTitles = mapOf("pdf_page_1" to "novel"),
            isFixedLayoutOrComic = true,
            pageProgressionDirection = "ltr",
        )
        BookContentCache.save(cacheDir, sourcePdf, content, null)
        val loaded = BookContentCache.load(cacheDir, sourcePdf, null)
        assertNotNull("Lazy PDF pages must keep BookContentCache hits before page 2 is rendered", loaded)
        assertEquals(2, loaded!!.sentences.size)

        // Record & evict epub_images directories by LRU cap
        val oldestDir = File(imagesRoot, "oldest").apply { mkdirs() }
        File(oldestDir, "p.png").writeBytes(byteArrayOf(1))
        oldestDir.setLastModified(1_000L)
        val middleDir = File(imagesRoot, "middle").apply { mkdirs(); setLastModified(2_000L) }
        BookContentCache.recordAndEvictImageCacheDir(imagesRoot, bookDir, sourcePdf, maxDirs = 2)
        assertFalse("Oldest epub_images dir must be evicted over cap", oldestDir.exists())
        assertTrue(middleDir.exists())
        assertTrue(bookDir.exists())

        // Deleting a book's source path removes its epub_images folder
        BookContentCache.evictForSourcePaths(listOf(sourcePdf.absolutePath), cacheDir, filesDir)
        assertFalse("Evicting deleted book must remove its epub_images dir", bookDir.exists())
        assertNull("Evicted epub_images folder must invalidate content cache", BookContentCache.load(cacheDir, sourcePdf, null))
    }
}
