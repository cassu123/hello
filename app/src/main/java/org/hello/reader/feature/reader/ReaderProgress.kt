package org.hello.reader.feature.reader

import org.hello.reader.core.engine.reader.ReaderMode
import org.hello.reader.core.engine.reader.SyncedPlaybackState
import org.hello.reader.core.engine.smil.BookChapters
import org.hello.reader.core.model.ReaderProgressDisplay
import org.hello.reader.core.model.ReadingLayoutMode
import org.hello.reader.feature.library.LibraryFormatters
import org.hello.reader.ui.components.Labels

/** Everything the bottom of the reader can show. A null means that choice doesn't apply to this book. */
internal data class ReaderProgress(
    val chapterIndex: Int = 0,
    val chapterTitle: String? = null,
    val page: Int? = null,
    val pageCount: Int = 0,
    val bookFraction: Float = 0f,
    val chapterFraction: Float? = null,
    val chapterLeftMs: Long? = null,
    val bookLeftMs: Long? = null,
)

/**
 * Where the reader is. While narration plays, or the page is following it, that is the audio
 * position and the times are at the playback speed. Otherwise it is the page on screen and the
 * times come from reading speed; a readaloud read silently with narration paused counts as that.
 */
internal fun readerProgress(
    mode: ReaderMode,
    layout: ReadingLayoutMode,
    page: Int,
    pageCount: Int,
    chapters: BookChapters,
    index: TextPositionIndex?,
    visibleElementId: String?,
    isFollowingNarration: Boolean,
    wordsPerMinute: Float,
): ReaderProgress {
    val paged = layout == ReadingLayoutMode.PAGED && pageCount > 0
    val base = ReaderProgress(page = page.takeIf { paged }, pageCount = pageCount)

    fun fromText(place: TextPlace?, bookFraction: Float): ReaderProgress {
        fun readingMs(words: Int?): Long? =
            words?.takeIf { index?.canEstimateTime == true }?.let { (it / wordsPerMinute * 60_000f).toLong() }
        return base.copy(
            bookFraction = bookFraction,
            chapterFraction = place?.chapterFraction,
            chapterLeftMs = readingMs(place?.wordsLeftInChapter),
            bookLeftMs = readingMs(place?.wordsLeftInBook),
        )
    }

    return when (mode) {
        is ReaderMode.ReadingOnly -> fromText(
            index?.placeOf(visibleElementId ?: mode.activeSentenceId),
            mode.progressPercent / 100f,
        ).copy(chapterIndex = mode.chapterIndex, chapterTitle = mode.chapterTitle)

        is ReaderMode.ReadaloudSynced -> {
            val playing = mode.playbackState == SyncedPlaybackState.PLAYING
            val onPage = if (playing || isFollowingNarration) null else index?.placeOf(visibleElementId)
            if (onPage != null) {
                fromText(onPage, onPage.bookFraction).copy(
                    chapterIndex = onPage.chapter ?: mode.chapterIndex,
                    chapterTitle = if (onPage.chapter != null) chapters[onPage.chapter]?.title else mode.chapterTitle,
                )
            } else {
                narrationProgress(mode, base, chapters, index)
            }
        }

        // The audio player has its own scrubber and doesn't show this line.
        is ReaderMode.ListeningOnly -> ReaderProgress(
            chapterIndex = mode.chapterIndex,
            chapterTitle = mode.chapterTitle,
            bookFraction = mode.progressPercent / 100f,
        )
        else -> ReaderProgress()
    }
}

private fun narrationProgress(
    mode: ReaderMode.ReadaloudSynced,
    base: ReaderProgress,
    chapters: BookChapters,
    index: TextPositionIndex?,
): ReaderProgress {
    val position = mode.audioPositionMs
    val total = mode.totalDurationMs
    val speed = mode.playbackSpeed.takeIf { it > 0f } ?: 1f
    fun listeningMs(audioMs: Long) = (audioMs.coerceAtLeast(0L) / speed).toLong()

    val timed = chapters.indexAt(position)
    val start = timed?.let { chapters[it]?.startMs }
    val end = timed?.let { chapters[it + 1]?.startMs ?: chapters[it]?.endMs }

    val chapterFraction: Float?
    val chapterLeftMs: Long?
    if (start != null && end != null && end > start) {
        chapterFraction = ((position - start).toFloat() / (end - start)).coerceIn(0f, 1f)
        chapterLeftMs = listeningMs(end - position)
    } else {
        // No chapter timings: share the book's narration out by words.
        val place = index?.placeOf(mode.highlight?.elementId)
        val bookWords = index?.totalWords ?: 0
        chapterFraction = place?.chapterFraction
        chapterLeftMs = place?.wordsLeftInChapter
            ?.takeIf { bookWords > 0 && total > 0L }
            ?.let { listeningMs(total * it / bookWords) }
    }
    return base.copy(
        chapterIndex = mode.chapterIndex,
        chapterTitle = mode.chapterTitle,
        bookFraction = mode.progressPercent / 100f,
        chapterFraction = chapterFraction,
        chapterLeftMs = chapterLeftMs,
        bookLeftMs = if (total > 0L) listeningMs(total - position) else null,
    )
}

private fun ReaderProgress.supports(display: ReaderProgressDisplay): Boolean = when (display) {
    ReaderProgressDisplay.PAGE -> page != null
    ReaderProgressDisplay.CHAPTER_PERCENT -> chapterFraction != null
    ReaderProgressDisplay.BOOK_PERCENT -> true
    ReaderProgressDisplay.CHAPTER_TIME -> chapterLeftMs != null
    ReaderProgressDisplay.BOOK_TIME -> bookLeftMs != null
    ReaderProgressDisplay.NOTHING -> true
}

/** What to show for the saved [choice]: itself, or the next one this book can show. */
internal fun ReaderProgress.displayFor(choice: ReaderProgressDisplay): ReaderProgressDisplay {
    if (supports(choice)) return choice
    val all = ReaderProgressDisplay.entries
    // Book percent always applies, so falling back never lands on Nothing unasked.
    return all.drop(choice.ordinal + 1).firstOrNull { it != ReaderProgressDisplay.NOTHING && supports(it) }
        ?: ReaderProgressDisplay.BOOK_PERCENT
}

/** What a tap moves on to, skipping choices this book can't show. */
internal fun ReaderProgress.displayAfter(choice: ReaderProgressDisplay): ReaderProgressDisplay {
    val all = ReaderProgressDisplay.entries
    val shown = displayFor(choice).ordinal
    return (1..all.size).map { all[(shown + it) % all.size] }.first { supports(it) }
}

/** The text for [choice], or empty for Nothing. */
internal fun ReaderProgress.label(choice: ReaderProgressDisplay, labels: Labels): String =
    when (displayFor(choice)) {
        ReaderProgressDisplay.PAGE -> page?.let { labels.page(it, pageCount) }
        ReaderProgressDisplay.CHAPTER_PERCENT -> chapterFraction?.let { labels.percentOfChapter(LibraryFormatters.percent(it)) }
        ReaderProgressDisplay.BOOK_PERCENT -> labels.percentOfBook(LibraryFormatters.percent(bookFraction))
        ReaderProgressDisplay.CHAPTER_TIME -> chapterLeftMs?.let(labels::timeLeftInChapter)
        ReaderProgressDisplay.BOOK_TIME -> bookLeftMs?.let(labels::timeLeftInBook)
        ReaderProgressDisplay.NOTHING -> null
    }.orEmpty()
