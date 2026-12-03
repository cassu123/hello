package org.hello.reader.regression

import org.hello.reader.core.engine.BookContentLoader
import org.hello.reader.core.model.Book
import org.hello.reader.core.model.BookMediaType
import org.hello.reader.core.model.SyncCheckpoint
import org.hello.reader.regression.TestBooks.png
import org.hello.reader.regression.TestBooks.smil
import org.hello.reader.regression.TestBooks.xhtml
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** B2: a position on something without narration never turns into 0:00. */
class NarrationPositionRegressionTest {

    @get:Rule
    val tmp = SettledTemporaryFolder()

    @Test
    fun `B2 a saved position on a picture resumes at the next narrated sentence`() {
        val epub = TestBooks.epub(
            tmp.newFile("b.epub"),
            listOf("T/one.xhtml"),
            mapOf(
                "O/T/one.xhtml" to xhtml("""<p id="s1">First</p><p id="s2">Second</p><img src="m.png"/><p id="s3">Third</p>"""),
                "O/T/m.png" to png(600, 800),
                "O/S/one.smil" to smil("../T/one.xhtml#s1" to 0, "../T/one.xhtml#s2" to 10, "../T/one.xhtml#s3" to 20),
            ),
        )
        val book = Book(
            id = "b", serverId = "s", title = "T", authors = emptyList(),
            mediaType = BookMediaType.READALOUD, localFilePath = epub.path,
        )
        val content = checkNotNull(BookContentLoader.loadBookContent(book, epub.path, null, tmp.newFolder()))
        val picture = content.sentences.single { it.hasImage }
        val checkpoint = SyncCheckpoint(
            bookId = "b", serverId = "s", userId = "u", readingCfi = picture.textHref, chapterIndex = 0,
            chapterTitle = null, audioPositionMs = 0L, totalDurationMs = 30_000L, progressPercent = 0f,
            activeSentenceId = picture.elementId, updatedAt = 1L, isDirty = false,
        )
        assertEquals(20_000L, BookContentLoader.resolveCheckpointAudioPosition(checkpoint, content))
    }
}
