package org.hello.reader.regression

import org.hello.reader.core.engine.BookContentLoader
import org.hello.reader.core.model.Book
import org.hello.reader.core.model.BookMediaType
import org.hello.reader.core.model.LocalLibrary
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.io.File

/** A book with no contents of its own is titled by the book, never by the file Hello stored it as. */
class ChapterTitleRegressionTest {

    @get:Rule
    val tmp = SettledTemporaryFolder()

    private fun chapterTitles(vararg pages: Pair<String, Any>): List<String?> {
        val file = TestBooks.zip(File(tmp.root, "local_aac21f53a3d5.cbz"), linkedMapOf(*pages))
        val book = Book(
            id = "local_aac21f53a3d5",
            serverId = LocalLibrary.SERVER_ID,
            title = "River Comic",
            authors = emptyList(),
            mediaType = BookMediaType.EBOOK_ONLY,
            localFilePath = file.path,
        )
        val content = checkNotNull(BookContentLoader.loadBookContent(book, cacheDir = tmp.newFolder()))
        return content.chapters.chapters.map { it.title }
    }

    @Test
    fun `M8 a comic without ComicInfo is titled by the book`() {
        assertEquals(listOf("River Comic"), chapterTitles("p1.png" to TestBooks.png(800, 1200), "p2.png" to TestBooks.png(800, 1200)))
    }

    @Test
    fun `M8 a comic whose first page is broken is titled by the book`() {
        assertEquals(listOf("River Comic"), chapterTitles("p1.png" to "not a picture", "p2.png" to TestBooks.png(800, 1200)))
    }

    @Test
    fun `M8 a comic's own title still wins`() {
        val info = "<ComicInfo><Title>Issue One</Title></ComicInfo>"
        assertEquals(listOf("Issue One"), chapterTitles("ComicInfo.xml" to info, "p1.png" to TestBooks.png(800, 1200)))
    }
}
