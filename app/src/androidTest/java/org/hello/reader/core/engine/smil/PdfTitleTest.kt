package org.hello.reader.core.engine.smil

import android.graphics.pdf.PdfDocument
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.hello.reader.core.engine.BookContentLoader
import org.hello.reader.core.model.Book
import org.hello.reader.core.model.BookMediaType
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** M8: a PDF's chapter is named by the book, not by the file Hello stored it as. */
@RunWith(AndroidJUnit4::class)
class PdfTitleTest {

    @Test
    fun pdfChapterIsNamedByTheBook() {
        val dir = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val file = File(dir, "local_aac21f53a3d5.pdf")
        val document = PdfDocument()
        repeat(2) { document.finishPage(document.startPage(PdfDocument.PageInfo.Builder(120, 160, it + 1).create())) }
        file.outputStream().use(document::writeTo)
        document.close()
        val book = Book(
            id = "local_aac21f53a3d5",
            serverId = "local",
            title = "Tide Tables",
            authors = emptyList(),
            mediaType = BookMediaType.EBOOK_ONLY,
            localFilePath = file.path,
        )
        val cache = File(dir, "title-cache").apply {
            deleteRecursively()
            mkdirs()
        }
        val content = checkNotNull(BookContentLoader.loadBookContent(book, cacheDir = cache))
        assertEquals(listOf("Tide Tables"), content.chapters.chapters.map { it.title })
    }
}
