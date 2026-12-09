package org.hello.reader.feature.reader

import kotlinx.serialization.json.Json
import org.hello.reader.core.engine.reader.ReaderMode
import org.hello.reader.core.engine.smil.BookChapters
import org.hello.reader.core.engine.smil.ChapterParagraph
import org.hello.reader.core.model.Book
import org.hello.reader.core.model.BookMediaType
import org.hello.reader.core.model.ReaderSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AudioProgressBarTest {

    @Test
    fun chapterRemainingMsSkipsUntimedInterludeChapter() {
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

        assertEquals(60_000L, chapterRemainingMs(chapters, mode))
        assertNull(chapterRemainingMs(chapters, ReaderMode.Idle))
    }

    @Test
    fun legacyAudioProgressScopeSettingDecodesCleanly() {
        val json = Json { ignoreUnknownKeys = true }
        val decoded = json.decodeFromString(ReaderSettings.serializer(), """{"audioProgressScope":"CHAPTER"}""")
        assertEquals(ReaderSettings(), decoded)
    }
}
