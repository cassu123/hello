package org.hello.reader.feature.library

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.hello.reader.core.data.LocalBookImporter
import org.hello.reader.core.data.UnsupportedBookFormatException
import org.hello.reader.core.data.isReadableEpub
import org.hello.reader.core.model.Book
import org.hello.reader.core.error.AppError
import org.hello.reader.core.model.BookMediaType
import org.hello.reader.core.util.BookContentException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@OptIn(ExperimentalCoroutinesApi::class)
class BookImportControllerTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `a locked, oversized or unsaveable book says why`() = runTest {
        val failures = mapOf(
            "locked" to BookContentException(BookContentException.Reason.PASSWORD_PROTECTED),
            "huge" to BookContentException(BookContentException.Reason.TOO_MANY_FILES),
            "full" to java.io.IOException("write failed: ENOSPC (No space left on device)"),
        )
        val appScope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val controller = BookImportController<String>(appScope) { Result.failure(failures.getValue(it)) }
        val events = mutableListOf<ImportEvent>()
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { controller.events.toList(events) }
        for (name in failures.keys) {
            controller.import(name)
            controller.inProgress.first { it == 0 }
        }
        val expected = listOf(AppError.Content.PasswordProtected, AppError.Content.TooManyFiles, AppError.Storage.DiskFull)
        assertEquals(expected, events.map { (it as ImportEvent.Failed).error })
        collector.cancel()
    }

    private val book = Book(id = "local_1", serverId = "local", title = "Dune", authors = listOf("Frank Herbert"), mediaType = BookMediaType.EBOOK_ONLY)

    @Test
    fun `reports progress and success, and keeps running when the starter goes away`() = runTest {
        val gate = CompletableDeferred<Result<Book>>()
        val appScope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val controller = BookImportController<String>(appScope) { gate.await() }
        val events = mutableListOf<ImportEvent>()
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { controller.events.toList(events) }

        controller.import("content://dune.epub")
        assertEquals(1, controller.inProgress.value)

        gate.complete(Result.success(book))
        controller.inProgress.first { it == 0 }
        assertEquals(listOf<ImportEvent>(ImportEvent.Imported(book)), events)
        collector.cancel()
    }

    @Test
    fun `unsupported files get a specific message, other failures a generic one`() = runTest {
        val appScope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val controller = BookImportController<String>(appScope) { name ->
            if (name.endsWith(".docx")) Result.failure(UnsupportedBookFormatException(name)) else Result.failure(java.io.IOException("disk full"))
        }
        val events = mutableListOf<ImportEvent>()
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { controller.events.toList(events) }

        controller.import("notes.docx")
        controller.import("broken.epub")

        val failures = events.map { it as ImportEvent.Failed }
        assertEquals("notes.docx", failures[0].unsupportedFileName)
        assertEquals(null, failures[1].unsupportedFileName)
        assertEquals(0, controller.inProgress.value)
        collector.cancel()
    }

    @Test
    fun `mime types map to supported extensions for providers without file names`() {
        assertEquals("epub", LocalBookImporter.extensionForMimeType("application/epub+zip"))
        assertEquals("pdf", LocalBookImporter.extensionForMimeType("application/pdf"))
        assertEquals("cbz", LocalBookImporter.extensionForMimeType("application/vnd.comicbook+zip"))
        assertEquals("cbz", LocalBookImporter.extensionForMimeType("application/x-cbz"))
        assertEquals("zip", LocalBookImporter.extensionForMimeType("application/zip"))
        assertEquals("m4b", LocalBookImporter.extensionForMimeType("audio/mp4"))
        assertEquals("mp3", LocalBookImporter.extensionForMimeType("AUDIO/MPEG"))
        assertNull(LocalBookImporter.extensionForMimeType("text/plain"))
        assertNull(LocalBookImporter.extensionForMimeType(null))
    }

    @Test
    fun `H6 audiobook zip containing metadata_opf is not misdetected as readable EPUB`() {
        val audioZip = File(tmp.root, "audiobook.zip")
        ZipOutputStream(audioZip.outputStream()).use { zip ->
            fun put(name: String, bytes: ByteArray) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
            put("01.mp3", ByteArray(16))
            put("02.mp3", ByteArray(16))
            put("cover.jpg", ByteArray(16))
            put("metadata.opf", "<package/>".toByteArray())
        }
        assertFalse("Audiobook zip with metadata.opf must not be treated as EPUB", isReadableEpub(audioZip))

        val validEpub = File(tmp.root, "book.epub")
        ZipOutputStream(validEpub.outputStream()).use { zip ->
            fun put(name: String, content: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray())
                zip.closeEntry()
            }
            put("META-INF/container.xml", """<container><rootfiles><rootfile full-path="O/c.opf"/></rootfiles></container>""")
            put("O/c.opf", "<package/>")
            put("O/ch1.xhtml", "<html><body><p>Hello</p></body></html>")
        }
        assertTrue("Valid EPUB with OPF and XHTML must still pass isReadableEpub", isReadableEpub(validEpub))

        val readaloudEpub = File(tmp.root, "readaloud.epub")
        ZipOutputStream(readaloudEpub.outputStream()).use { zip ->
            fun put(name: String, content: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray())
                zip.closeEntry()
            }
            put("META-INF/container.xml", """<container><rootfiles><rootfile full-path="O/c.opf"/></rootfiles></container>""")
            put("O/c.opf", "<package/>")
            put("O/ch1.xhtml", "<html><body><p>Hello</p></body></html>")
            put("O/ch1.smil", "<smil/>")
            put("O/audio.mp3", "FAKE")
        }
        assertTrue("Readaloud EPUB with audio, OPF, XHTML, and SMIL must pass isReadableEpub", isReadableEpub(readaloudEpub))
    }

    @Test
    fun `H6 isReadableEpub decides by container or OPF spine across all five shapes`() {
        fun makeZip(name: String, vararg entries: Pair<String, ByteArray>): File =
            File(tmp.root, name).also { file ->
                ZipOutputStream(file.outputStream()).use { z ->
                    for ((path, body) in entries) {
                        z.putNextEntry(ZipEntry(path))
                        z.write(body)
                        z.closeEntry()
                    }
                }
            }

        // 1. Real EPUB with audio and .xht / .xml content documents
        val epubXht = makeZip(
            "audio_xht.epub",
            "META-INF/container.xml" to """<container><rootfiles><rootfile full-path="O/c.opf"/></rootfiles></container>""".toByteArray(),
            "O/c.opf" to """<package><manifest><item id="c1" href="ch1.xht" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="c1"/></spine></package>""".toByteArray(),
            "O/ch1.xht" to "<html/>".toByteArray(),
            "O/audio.mp3" to ByteArray(8),
        )
        assertTrue("EPUB with audio and .xht document must be accepted", isReadableEpub(epubXht))

        val epubXml = makeZip(
            "audio_xml.epub",
            "O/c.opf" to """<package><manifest><item id="c1" href="ch1.xml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="c1"/></spine></package>""".toByteArray(),
            "O/ch1.xml" to "<html/>".toByteArray(),
            "O/audio.mp3" to ByteArray(8),
        )
        assertTrue("Containerless EPUB with audio and OPF spine resolving to .xml document must be accepted", isReadableEpub(epubXml))

        // 2. Audiobook zip + metadata.opf
        val audioWithOpf = makeZip(
            "audio_meta.zip",
            "01.mp3" to ByteArray(8),
            "metadata.opf" to "<package><metadata/></package>".toByteArray(),
        )
        assertFalse("Audiobook zip + metadata.opf must not be classified as EPUB", isReadableEpub(audioWithOpf))

        // 3. Audiobook zip + metadata.opf + readme.html
        val audioWithReadme = makeZip(
            "audio_readme.zip",
            "01.mp3" to ByteArray(8),
            "metadata.opf" to "<package><metadata/></package>".toByteArray(),
            "readme.html" to "<html><body>Liner notes</body></html>".toByteArray(),
        )
        assertFalse("Audiobook zip + metadata.opf + readme.html must not be classified as EPUB", isReadableEpub(audioWithReadme))

        // 4. Comic zip + metadata.opf
        val comicWithOpf = makeZip(
            "comic_meta.zip",
            "01.png" to ByteArray(16),
            "metadata.opf" to "<package><metadata/></package>".toByteArray(),
        )
        assertFalse("Comic zip + metadata.opf must not be classified as EPUB", isReadableEpub(comicWithOpf))

        // 5. Containerless EPUB whose OPF spine resolves to real documents
        val containerlessEpub = makeZip(
            "containerless.epub",
            "book.opf" to """<package><manifest><item id="c1" href="text/ch1.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="c1"/></spine></package>""".toByteArray(),
            "text/ch1.xhtml" to "<html><body><p>Chapter 1</p></body></html>".toByteArray(),
        )
        assertTrue("Containerless EPUB with OPF spine resolving to real document must be accepted", isReadableEpub(containerlessEpub))
    }

}
