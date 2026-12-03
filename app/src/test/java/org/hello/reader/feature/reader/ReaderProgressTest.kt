package org.hello.reader.feature.reader

import kotlinx.serialization.json.Json
import org.hello.reader.core.engine.reader.ReaderMode
import org.hello.reader.core.engine.reader.SyncedPlaybackState
import org.hello.reader.core.engine.smil.BookChapters
import org.hello.reader.core.engine.smil.ChapterParagraph
import org.hello.reader.core.engine.smil.HighlightEvent
import org.hello.reader.core.model.Book
import org.hello.reader.core.model.BookMediaType
import org.hello.reader.core.model.ReaderProgressDisplay
import org.hello.reader.core.model.ReaderSettings
import org.hello.reader.core.model.ReadingLayoutMode
import org.hello.reader.ui.components.Labels
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

internal object FakeProgressLabels : Labels {
    override fun timeLeft(ms: Long) = "${ms}ms left"
    override fun timeLeftInChapter(ms: Long) = "${ms}ms in chapter"
    override fun timeLeftInBook(ms: Long) = "${ms}ms in book"
    override fun percentOfChapter(percent: String) = "$percent of chapter"
    override fun percentOfBook(percent: String) = "$percent of book"
    override fun chapter(index: Int, title: String?) = title ?: "Chapter ${index + 1}"
    override fun page(page: Int, pageCount: Int) = "Page ${page + 1} of $pageCount"
}

class ReaderProgressTest {

    /** Two chapters: four 100-word paragraphs, then two 300-word ones. 1000 words in all. */
    private val sentences = listOf(100, 100, 100, 100, 300, 300).mapIndexed { i, words ->
        ReaderSentenceItem(
            elementId = "p$i",
            textHref = if (i < 4) "one.xhtml" else "two.xhtml",
            text = List(words) { "word" }.joinToString(" "),
            clipBeginMs = i * 60_000L,
            clipEndMs = (i + 1) * 60_000L,
        )
    }

    private fun chaptersOf(items: List<ReaderSentenceItem>, timed: Boolean) = BookChapters.build(
        paragraphs = items.map { ChapterParagraph(it.elementId, it.textHref, it.text, it.clipBeginMs, it.clipEndMs) },
        tocTitles = mapOf("one.xhtml" to "One", "two.xhtml" to "Two"),
        timed = timed,
    )

    private val chapters = chaptersOf(sentences, timed = true)
    private val index = TextPositionIndex(sentences, chapters)
    private val book = Book(id = "b", serverId = "s", title = "T", authors = emptyList(), mediaType = BookMediaType.READALOUD)

    private val reading = ReaderMode.ReadingOnly(
        book = book, chapterIndex = 0, chapterTitle = "One", readingCfi = null, activeSentenceId = "p0", progressPercent = 20f,
    )

    private fun narrated(state: SyncedPlaybackState, speed: Float = 1f, positionMs: Long = 60_000L) = ReaderMode.ReadaloudSynced(
        book = book, playbackState = state, chapterIndex = 0, chapterTitle = "One", readingCfi = null,
        audioPositionMs = positionMs, totalDurationMs = 360_000L, playbackSpeed = speed, highlight = null,
        progressPercent = positionMs * 100f / 360_000L,
    )

    private fun progress(
        mode: ReaderMode,
        visible: String? = null,
        following: Boolean = true,
        wpm: Float = 200f,
        layout: ReadingLayoutMode = ReadingLayoutMode.PAGED,
        withChapters: BookChapters = chapters,
        withIndex: TextPositionIndex? = index,
    ) = readerProgress(mode, layout, 1, 10, withChapters, withIndex, visible, following, wpm)

    @Test
    fun `silent reading measures chapter and book in words`() {
        val p = progress(reading, visible = "p1")
        assertEquals(0.25f, p.chapterFraction!!, 0.001f)
        assertEquals(90_000L, p.chapterLeftMs) // 300 words at 200 a minute
        assertEquals(270_000L, p.bookLeftMs) // 900 words
        assertEquals(0.20f, p.bookFraction, 0.001f) // the saved progress, so the library agrees
    }

    @Test
    fun `a new chapter starts again at zero`() {
        val p = progress(reading, visible = "p4")
        assertEquals(0f, p.chapterFraction!!, 0.001f)
        assertEquals(180_000L, p.chapterLeftMs)
        assertEquals(180_000L, p.bookLeftMs)
    }

    @Test
    fun `before a page reports, the saved paragraph is used`() {
        assertEquals(120_000L, progress(reading, visible = null).chapterLeftMs)
    }

    @Test
    fun `faster reading shortens the time left`() {
        assertEquals(45_000L, progress(reading, visible = "p1", wpm = 400f).chapterLeftMs)
    }

    @Test
    fun `narration uses the audio position at the playback speed`() {
        val normal = progress(narrated(SyncedPlaybackState.PLAYING), visible = "p5")
        assertEquals(0.25f, normal.chapterFraction!!, 0.001f)
        assertEquals(180_000L, normal.chapterLeftMs)
        assertEquals(300_000L, normal.bookLeftMs)

        val fast = progress(narrated(SyncedPlaybackState.PLAYING, speed = 1.5f))
        assertEquals(120_000L, fast.chapterLeftMs)
        assertEquals(200_000L, fast.bookLeftMs)
    }

    @Test
    fun `the last chapter counts down to the end of its audio`() {
        assertEquals(60_000L, progress(narrated(SyncedPlaybackState.PLAYING, positionMs = 300_000L)).chapterLeftMs)
    }

    @Test
    fun `a readaloud read silently while paused follows the page`() {
        val p = progress(narrated(SyncedPlaybackState.PAUSED), visible = "p5", following = false)
        assertEquals(1, p.chapterIndex)
        assertEquals("Two", p.chapterTitle)
        assertEquals(0.5f, p.chapterFraction!!, 0.001f)
        assertEquals(90_000L, p.bookLeftMs)
        assertEquals(1f, p.bookFraction, 0.001f)
    }

    @Test
    fun `paused on the narrated page, or playing while looking elsewhere, stays with the audio`() {
        assertEquals(300_000L, progress(narrated(SyncedPlaybackState.PAUSED), visible = "p1").bookLeftMs)
        assertEquals(300_000L, progress(narrated(SyncedPlaybackState.PLAYING), visible = "p5", following = false).bookLeftMs)
    }

    @Test
    fun `without chapter timings the narration is shared out by words`() {
        val untimed = chaptersOf(sentences, timed = false)
        val mode = narrated(SyncedPlaybackState.PLAYING).copy(
            highlight = HighlightEvent("one.xhtml", "p1", "one.mp3", 60_000L, 120_000L),
        )
        val p = progress(mode, withChapters = untimed, withIndex = TextPositionIndex(sentences, untimed))
        assertEquals(0.25f, p.chapterFraction!!, 0.001f)
        assertEquals(108_000L, p.chapterLeftMs) // 300 of 1000 words of six minutes
    }

    @Test
    fun `image books offer no time estimates`() {
        val pages = List(4) { i -> sentences[0].copy(elementId = "img$i", text = "", imagePath = "/p$i.png") }
        val comicChapters = chaptersOf(pages, timed = false)
        val comicIndex = TextPositionIndex(pages, comicChapters)
        assertFalse(comicIndex.canEstimateTime)
        val p = progress(reading, visible = "img2", withChapters = comicChapters, withIndex = comicIndex)
        assertNull(p.chapterLeftMs)
        assertNull(p.bookLeftMs)
        assertEquals(0.5f, p.chapterFraction!!, 0.001f)
        assertEquals(ReaderProgressDisplay.NOTHING, p.displayAfter(ReaderProgressDisplay.BOOK_PERCENT))
    }

    @Test
    fun `tapping goes through all six and back to the start`() {
        val p = progress(reading, visible = "p1")
        var shown = ReaderProgressDisplay.PAGE
        val seen = List(6) { shown.also { shown = p.displayAfter(it) } }
        assertEquals(
            listOf("PAGE", "CHAPTER_PERCENT", "BOOK_PERCENT", "CHAPTER_TIME", "BOOK_TIME", "NOTHING"),
            seen.map { it.name },
        )
        assertEquals(ReaderProgressDisplay.PAGE, shown)
    }

    @Test
    fun `choices that don't apply are skipped, never landing on Nothing unasked`() {
        val scrolled = progress(reading, visible = "p1", layout = ReadingLayoutMode.CONTINUOUS_SCROLL)
        assertEquals(ReaderProgressDisplay.CHAPTER_PERCENT, scrolled.displayFor(ReaderProgressDisplay.PAGE))
        assertEquals(ReaderProgressDisplay.BOOK_PERCENT, scrolled.displayAfter(ReaderProgressDisplay.PAGE))
        assertEquals(ReaderProgressDisplay.CHAPTER_PERCENT, scrolled.displayAfter(ReaderProgressDisplay.NOTHING))

        val bare = ReaderProgress(bookFraction = 0.3f)
        assertEquals(ReaderProgressDisplay.BOOK_PERCENT, bare.displayFor(ReaderProgressDisplay.BOOK_TIME))
    }

    @Test
    fun `labels name what they measure and Nothing is blank`() {
        val p = progress(reading, visible = "p1")
        fun text(choice: ReaderProgressDisplay) = p.label(choice, FakeProgressLabels)
        assertEquals("Page 2 of 10", text(ReaderProgressDisplay.PAGE))
        assertEquals("25% of chapter", text(ReaderProgressDisplay.CHAPTER_PERCENT))
        assertEquals("20% of book", text(ReaderProgressDisplay.BOOK_PERCENT))
        assertEquals("90000ms in chapter", text(ReaderProgressDisplay.CHAPTER_TIME))
        assertEquals("270000ms in book", text(ReaderProgressDisplay.BOOK_TIME))
        assertEquals("", text(ReaderProgressDisplay.NOTHING))
        assertTrue(readerStatus(reading, p, ReaderProgressDisplay.NOTHING, FakeProgressLabels).isHidden)
    }

    @Test
    fun `words are counted in spaced and unspaced scripts`() {
        assertEquals(4, countWords("The sea, it waited."))
        assertEquals(0, countWords(" — … "))
        assertEquals(3, countWords("我喜欢读书。"))
        assertEquals(2, countWords("тихая вода"))
    }

    @Test
    fun `settings saved before this choice existed show the page`() {
        assertEquals(ReaderProgressDisplay.PAGE, Json.decodeFromString(ReaderSettings.serializer(), "{}").progressDisplay)
    }
}
