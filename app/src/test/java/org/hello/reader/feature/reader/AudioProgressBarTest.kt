package org.hello.reader.feature.reader

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.hello.reader.core.engine.reader.ReaderMode
import org.hello.reader.core.engine.smil.BookChapters
import org.hello.reader.core.engine.smil.ChapterParagraph
import org.hello.reader.core.model.AudioProgressScope
import org.hello.reader.core.model.Book
import org.hello.reader.core.model.BookMediaType
import org.hello.reader.core.model.ReaderSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioProgressBarTest {

    private fun baseControls(
        positionMs: Long = 150_000L,
        durationMs: Long = 600_000L,
        chapterStartMs: Long? = 120_000L,
        chapterEndMs: Long? = 300_000L,
        scope: AudioProgressScope = AudioProgressScope.BOOK,
    ) = AudioControls(
        isPlaying = true,
        positionMs = positionMs,
        durationMs = durationMs,
        speed = 1.0f,
        sleepRemainingMs = null,
        skipBackSeconds = 15,
        skipForwardSeconds = 30,
        onTogglePlayPause = {},
        onSeekTo = {},
        onSkipBy = {},
        onSpeedChange = {},
        onStartSleepTimer = {},
        onCancelSleepTimer = {},
        chapterTicks = listOf(0.2f, 0.5f),
        chapterRemainingMs = chapterEndMs?.let { (it - positionMs).coerceAtLeast(0L) },
        chapterStartMs = chapterStartMs,
        chapterEndMs = chapterEndMs,
        audioProgressScope = scope,
    )

    @Test
    fun bookScopeShowsFullBookRangeAndTicks() {
        val display = baseControls(scope = AudioProgressScope.BOOK).audioBarDisplay()

        assertEquals(AudioProgressScope.BOOK, display.effectiveScope)
        assertTrue(display.canToggleScope)
        assertEquals(0L, display.rangeStartMs)
        assertEquals(150_000L, display.elapsedMs)
        assertEquals(600_000L, display.durationMs)
        assertEquals(450_000L, display.remainingMs)
        assertEquals(150_000L, display.centerTimeLeftMs) // 300_000 - 150_000 (other scope: chapter left)
        assertEquals(listOf(0.2f, 0.5f), display.ticks)
    }

    @Test
    fun chapterScopeShowsChapterWindowWithoutBookTicks() {
        val display = baseControls(scope = AudioProgressScope.CHAPTER).audioBarDisplay()

        assertEquals(AudioProgressScope.CHAPTER, display.effectiveScope)
        assertTrue(display.canToggleScope)
        assertEquals(120_000L, display.rangeStartMs)
        assertEquals(30_000L, display.elapsedMs)
        assertEquals(180_000L, display.durationMs)
        assertEquals(150_000L, display.remainingMs)
        assertEquals(450_000L, display.centerTimeLeftMs) // 600_000 - 150_000 (other scope: book left)
        assertTrue(display.ticks.isEmpty())
    }

    @Test
    fun chapterScopeFallsBackToBookWhenChapterTimingUnavailable() {
        val display = baseControls(
            chapterStartMs = null,
            chapterEndMs = null,
            scope = AudioProgressScope.CHAPTER,
        ).audioBarDisplay()

        assertEquals(AudioProgressScope.BOOK, display.effectiveScope)
        assertFalse(display.canToggleScope)
        assertEquals(0L, display.rangeStartMs)
        assertEquals(150_000L, display.elapsedMs)
        assertEquals(600_000L, display.durationMs)
        assertEquals(450_000L, display.remainingMs)
        assertNull(display.centerTimeLeftMs)
    }

    @Test
    fun chapterAudioBoundsSkipsUntimedInterludeChapter() {
        val chapters = BookChapters.build(
            paragraphs = listOf(
                ChapterParagraph("p1", "c1.xhtml", "Chapter 1", 0L, 60_000L, isChapterStart = true, chapterTitle = "Ch 1"),
                ChapterParagraph("p2", "interlude.xhtml", "Art", 0L, 0L, isChapterStart = true, chapterTitle = "Art"),
                ChapterParagraph("p3", "c2.xhtml", "Chapter 2", 80_000L, 140_000L, isChapterStart = true, chapterTitle = "Ch 2"),
            ),
            tocTitles = mapOf("c1.xhtml" to "Ch 1", "interlude.xhtml" to "Art", "c2.xhtml" to "Ch 2"),
            timed = true,
        )
        val book = Book(id = "b1", serverId = "s1", title = "Test", authors = emptyList(), mediaType = BookMediaType.AUDIO_ONLY)
        val mode = ReaderMode.ListeningOnly(
            book = book,
            chapterIndex = 0,
            chapterTitle = "Ch 1",
            audioPositionMs = 20_000L,
            totalDurationMs = 140_000L,
            isPlaying = false,
            playbackSpeed = 1.0f,
            progressPercent = 14f,
        )

        assertEquals(0L..80_000L, chapterAudioBounds(chapters, mode))
        assertEquals(60_000L, chapterRemainingMs(chapters, mode))
        assertNull(chapterAudioBounds(chapters, ReaderMode.Idle))
    }

    @Test
    fun readerSettingsSerializesAudioProgressScope() {
        val settings = ReaderSettings(audioProgressScope = AudioProgressScope.CHAPTER)
        val json = Json.encodeToString(settings)
        val decoded = Json.decodeFromString<ReaderSettings>(json)
        assertEquals(AudioProgressScope.CHAPTER, decoded.audioProgressScope)
        assertEquals(AudioProgressScope.BOOK, Json.decodeFromString(ReaderSettings.serializer(), "{}").audioProgressScope)
    }
}
