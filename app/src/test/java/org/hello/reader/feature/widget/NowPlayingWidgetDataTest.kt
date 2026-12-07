package org.hello.reader.feature.widget

import org.hello.reader.core.engine.audio.NowPlaying
import org.hello.reader.core.model.Book
import org.hello.reader.core.model.BookMediaType
import org.hello.reader.core.model.DownloadStatus
import org.hello.reader.core.model.PlaybackSkipLengths
import org.hello.reader.core.model.ReaderSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NowPlayingWidgetDataTest {

    private fun book(id: String, title: String) = Book(
        id = id, serverId = "s1", userId = "u1", title = title,
        authors = listOf("Mary Shelley", "Co Author"), narrators = emptyList(), tags = emptyList(),
        coverUrl = null, description = null, mediaType = BookMediaType.READALOUD,
        durationSeconds = 0L, totalChapters = 1, downloadStatus = DownloadStatus.DOWNLOADED,
        downloadProgress = 1f, localFilePath = null, localAudioPath = null, sha256Checksum = null,
        createdAt = 0L, lastOpenedAt = 0L,
    )

    private fun fallback(hasAudio: Boolean, empty: Boolean = false) = ContinueReadingWidgetData(
        bookId = "fb", title = "Fallback Book", author = "Author F", coverBitmap = null,
        progressPercent = 42f, hasAudio = hasAudio, isPlaying = false, isEInk = false, isEmpty = empty,
    )

    @Test
    fun `live session wins over fallback`() {
        val live = NowPlaying(book("b1", "Frankenstein"), "Chapter 3", 2_500L, 10_000L, true, 1.5f)
        val d = NowPlayingWidgetData.from(live, fallback(hasAudio = true), null)
        assertEquals("b1", d.bookId)
        assertEquals("Frankenstein", d.title)
        assertEquals("Mary Shelley, Co Author", d.author)
        assertEquals("Chapter 3", d.chapter)
        assertEquals(0.25f, d.progress, 0.0001f)
        assertEquals(1.5f, d.speed)
        assertTrue(d.isPlaying)
        assertFalse(d.isEmpty)
        assertEquals(15, d.skipLengths.backSeconds)
        assertEquals(30, d.skipLengths.forwardSeconds)
    }

    @Test
    fun `blank chapter becomes null`() {
        val live = NowPlaying(book("b1", "T"), "  ", 0L, 0L, false, 1f)
        assertNull(NowPlayingWidgetData.from(live, fallback(true), null).chapter)
    }

    @Test
    fun `no live session uses audio fallback paused with percent converted`() {
        val d = NowPlayingWidgetData.from(null, fallback(hasAudio = true), null)
        assertEquals("fb", d.bookId)
        assertEquals(0.42f, d.progress, 0.0001f)
        assertFalse(d.isPlaying)
        assertFalse(d.isEmpty)
    }

    @Test
    fun `live and fallback widget data include configured skip lengths`() {
        val lengths = PlaybackSkipLengths.from(ReaderSettings(skipBackSeconds = 45, skipForwardSeconds = 120))
        val live = NowPlaying(book("b1", "Frankenstein"), "Chapter 3", 2_500L, 10_000L, true, 1.5f)

        for (playback in listOf(live, null)) {
            val data = NowPlayingWidgetData.from(playback, fallback(hasAudio = true), null, lengths)
            assertEquals(45, data.skipLengths.backSeconds)
            assertEquals(120, data.skipLengths.forwardSeconds)
        }
    }

    @Test
    fun `no live session and ebook-only fallback is empty`() {
        assertTrue(NowPlayingWidgetData.from(null, fallback(hasAudio = false), null).isEmpty)
        assertTrue(NowPlayingWidgetData.from(null, fallback(hasAudio = true, empty = true), null).isEmpty)
    }

    @Test
    fun `chapter that is just the book id is hidden`() {
        assertNull(NowPlayingWidgetData.cleanChapter("local b18e6d5fa7bb", "local_b18e6d5fa7bb"))
        assertNull(NowPlayingWidgetData.cleanChapter("local_b18e6d5fa7bb", "local_b18e6d5fa7bb"))
        assertEquals("Chapter Two: The Creature", NowPlayingWidgetData.cleanChapter(" Chapter Two: The Creature ", "local_b18e6d5fa7bb"))
    }

    @Test
    fun `speed formatting`() {
        assertEquals("1×", NowPlayingWidgetData.formatSpeed(1f))
        assertEquals("1.5×", NowPlayingWidgetData.formatSpeed(1.5f))
        assertEquals("1.25×", NowPlayingWidgetData.formatSpeed(1.25f))
        assertEquals("2×", NowPlayingWidgetData.formatSpeed(2.0f))
    }
}
