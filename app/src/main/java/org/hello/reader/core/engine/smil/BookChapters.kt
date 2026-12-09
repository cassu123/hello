package org.hello.reader.core.engine.smil

/**
 * One table-of-contents entry. A chapter starts at the first paragraph of its spine document
 * and runs until the next chapter; spine documents the TOC doesn't list (title pages,
 * interludes) fold into the chapter before them.
 */
data class BookChapter(
    val index: Int,
    /** From the TOC or a heading-like first paragraph; null means the UI shows "Chapter N". */
    val title: String?,
    val href: String,
    val firstElementId: String,
    /** Narration start in the loaded audio, or null when the book has no usable timing. */
    val startMs: Long?,
    /** Narration end in the loaded audio, or null when the book has no usable timing. */
    val endMs: Long?,
)

/** The minimum a paragraph needs to be placed in a chapter. */
data class ChapterParagraph(
    val elementId: String,
    val textHref: String,
    val text: String,
    val clipBeginMs: Long,
    val clipEndMs: Long,
    val isChapterStart: Boolean = false,
    val chapterTitle: String? = null,
)

/** A book's chapters plus lookups by paragraph and by narration position. */
class BookChapters private constructor(
    val chapters: List<BookChapter>,
    private val chapterByElement: Map<String, Int>,
) {
    val size: Int get() = chapters.size

    /** Prev/next and a contents list only make sense with more than one chapter. */
    val isNavigable: Boolean get() = chapters.size > 1

    /** True when at least one chapter has narration timing, in reading order. */
    val hasTiming: Boolean get() = chapters.any { it.startMs != null }

    operator fun get(index: Int): BookChapter? = chapters.getOrNull(index)

    fun indexOfElement(elementId: String?): Int? = elementId?.let(chapterByElement::get)

    /** The first chapter after [index] with narration: picture and front-matter chapters have none. */
    fun nextTimed(index: Int): BookChapter? = chapters.drop(index + 1).firstOrNull { it.startMs != null }

    fun previousTimed(index: Int): BookChapter? = chapters.take(index.coerceAtLeast(0)).lastOrNull { it.startMs != null }

    /** The chapter narrated at [positionMs]: the last timed one starting at or before it. */
    fun indexAt(positionMs: Long): Int? {
        val timedIndices = chapters.indices.filter { chapters[it].startMs != null }
        if (timedIndices.isEmpty()) return null
        var low = 0
        var high = timedIndices.lastIndex
        var found = timedIndices[0]
        while (low <= high) {
            val mid = (low + high) ushr 1
            val chapterIdx = timedIndices[mid]
            if (chapters[chapterIdx].startMs!! <= positionMs) {
                found = chapterIdx
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        return found
    }

    /** Chapter starts as fractions of [totalMs], for tick marks on a scrubber. Skips the first timed chapter. */
    fun tickFractions(totalMs: Long): List<Float> {
        if (totalMs <= 0L || !isNavigable) return emptyList()
        val timedStarts = chapters.mapNotNull { it.startMs }
        if (timedStarts.size <= 1) return emptyList()
        return timedStarts.drop(1).map { (it.toDouble() / totalMs).toFloat().coerceIn(0f, 1f) }
    }

    companion object {
        val EMPTY = BookChapters(emptyList(), emptyMap())

        private const val MAX_FALLBACK_TITLE = 80

        fun buildFromTracks(tracks: List<AudioTrackItem>, bookTitle: String? = null): BookChapters {
            if (tracks.isEmpty()) return EMPTY
            val chapters = tracks.mapIndexed { index, track ->
                val rawName = track.file.nameWithoutExtension
                val cleanTitle = rawName.replace('_', ' ').replace('-', ' ').trim()
                BookChapter(
                    index = index,
                    // A book in one file is named by the book: the file is stored under the book's id.
                    title = bookTitle?.takeIf { tracks.size == 1 && it.isNotBlank() } ?: cleanTitle.ifBlank { "Track ${index + 1}" },
                    href = track.audioSrc,
                    firstElementId = "track_$index",
                    startMs = track.startOffsetMs,
                    endMs = if (track.durationMs > 0L) track.startOffsetMs + track.durationMs else null,
                )
            }
            val chapterByElement = chapters.associate { it.firstElementId to it.index }
            return BookChapters(chapters, chapterByElement)
        }

        /**
         * Groups [paragraphs] (in reading order) into chapters. [tocTitles] maps spine hrefs to
         * TOC labels; when it is empty every spine document becomes a chapter. With [timed],
         * chapters get narration bounds, dropped again if they don't run forward through the audio
         * (e.g. a readaloud whose chapters each restart at 0 in their own file).
         */
        fun build(
            paragraphs: List<ChapterParagraph>,
            tocTitles: Map<String, String> = emptyMap(),
            timed: Boolean = false,
        ): BookChapters {
            if (paragraphs.isEmpty()) return EMPTY
            val titleFor = TocLookup(tocTitles)

            val groups = mutableListOf<Pair<String, MutableList<ChapterParagraph>>>()
            var lastHref: String? = null
            for (paragraph in paragraphs) {
                val startsNewFile = paragraph.textHref != lastHref && (
                    groups.isEmpty() || tocTitles.isEmpty() || titleFor(paragraph.textHref) != null
                    )
                val currentGroupTitle = groups.lastOrNull()?.let { (groupHref, items) ->
                    items.firstOrNull()?.chapterTitle ?: titleFor(groupHref)
                }
                val startsIntraDocChapter = paragraph.textHref == lastHref &&
                    groups.isNotEmpty() &&
                    paragraph.isChapterStart &&
                    !paragraph.chapterTitle.isNullOrBlank() &&
                    !paragraph.chapterTitle.trim().equals(currentGroupTitle?.trim(), ignoreCase = true)
                if (startsNewFile || startsIntraDocChapter) {
                    groups += paragraph.textHref to mutableListOf(paragraph)
                } else {
                    groups.last().second += paragraph
                }
                lastHref = paragraph.textHref
            }

            var chapters = groups.mapIndexed { index, (href, items) ->
                val timedItems = if (timed) items.filter { it.clipEndMs > it.clipBeginMs } else emptyList()
                BookChapter(
                    index = index,
                    title = items.first().chapterTitle ?: titleFor(href) ?: fallbackTitle(items.first().text),
                    href = href,
                    firstElementId = items.first().elementId,
                    startMs = if (timed && timedItems.isNotEmpty()) timedItems.minOf { it.clipBeginMs } else null,
                    endMs = if (timed && timedItems.isNotEmpty()) timedItems.maxOf { it.clipEndMs } else null,
                )
            }
            // Each timed chapter must run forward through the audio; if starts restart (e.g. per-file), drop timing.
            if (timed) {
                val timedIndices = chapters.indices.filter { chapters[it].startMs != null }
                if (timedIndices.zipWithNext().any { (i, j) -> chapters[j].startMs!! <= chapters[i].startMs!! }) {
                    chapters = chapters.map { it.copy(startMs = null, endMs = null) }
                } else {
                    val updated = chapters.toMutableList()
                    for (k in timedIndices.indices) {
                        val idx = timedIndices[k]
                        val nextStart = timedIndices.getOrNull(k + 1)?.let { chapters[it].startMs }
                        val ch = updated[idx]
                        if (nextStart != null && ch.endMs != null && ch.endMs > nextStart) {
                            updated[idx] = ch.copy(endMs = maxOf(ch.startMs ?: 0L, nextStart))
                        }
                    }
                    chapters = updated
                }
            }

            // Element ids can repeat across spine documents; the first occurrence wins, as in the reader.
            val byElement = HashMap<String, Int>(paragraphs.size)
            groups.forEachIndexed { index, (_, items) ->
                items.forEach { byElement.putIfAbsent(it.elementId, index) }
            }
            return BookChapters(chapters, byElement)
        }

        /** A short first paragraph is usually the chapter heading. */
        private fun fallbackTitle(firstText: String): String? =
            firstText.trim().takeIf { it.isNotEmpty() && it.length <= MAX_FALLBACK_TITLE }
    }
}

/** Matches TOC hrefs to spine hrefs exactly, then by file name (TOCs and SMIL resolve paths differently). */
private class TocLookup(titles: Map<String, String>) {
    private val normalizedTitles: Map<String, String> = titles.entries
        .associate { (k, v) -> k.substringBefore('#') to v }
    private val byFileName: Map<String, String> = titles.entries
        .groupBy { it.key.substringBefore('#').substringAfterLast('/') }
        .mapValues { it.value.first().value }

    operator fun invoke(href: String): String? {
        val clean = href.substringBefore('#')
        return normalizedTitles[clean] ?: byFileName[clean.substringAfterLast('/')]
    }
}

private val chapterNumberWords = listOf(
    "One", "Two", "Three", "Four", "Five", "Six", "Seven", "Eight", "Nine", "Ten",
    "Eleven", "Twelve", "Thirteen", "Fourteen", "Fifteen", "Sixteen", "Seventeen", "Eighteen", "Nineteen", "Twenty",
    "Thirty", "Forty", "Fifty", "Sixty", "Seventy", "Eighty", "Ninety", "Hundred",
    "First", "Second", "Third", "Fourth", "Fifth", "Sixth", "Seventh", "Eighth", "Ninth", "Tenth",
).joinToString("|")

// 1 to 399. With M and D, words like MIX and DIV would be numbers too.
private const val ROMAN_NUMERAL = "(?=[IVXLC])C{0,3}(?:XC|XL|L?X{0,3})(?:IX|IV|V?I{0,3})"

private val chapterPrefixRegex = Regex(
    "^(?:Chapter|Book|Part|Letter)\\s+" +
        "(?:[0-9]+|$ROMAN_NUMERAL|(?:$chapterNumberWords)(?:(?:-|\\s|\\sand\\s)(?:$chapterNumberWords))*)" +
        "(?![\\p{L}\\p{N}])",
    RegexOption.IGNORE_CASE,
)

private val prologueEpilogueRegex = Regex(
    """^(?:Prologue|Epilogue)(?![\p{L}\p{N}])""",
    RegexOption.IGNORE_CASE,
)

private val romanNumeralRegex = Regex("^(?![LC]\\.?$)$ROMAN_NUMERAL\\.?$")

private const val TITLE_SEPARATORS = ".:–—|-"

/**
 * Heuristic to detect common chapter heading formats (e.g. "Chapter 1", "Part One", "Prologue", "IV").
 */
fun isChapterHeadingText(text: String): Boolean {
    val trimmed = text.trim()
    if (trimmed.length > 80 || trimmed.isEmpty()) return false
    if (romanNumeralRegex.matches(trimmed)) return true
    val label = chapterPrefixRegex.find(trimmed) ?: prologueEpilogueRegex.find(trimmed) ?: return false
    return canFollowChapterLabel(trimmed.substring(label.range.last + 1))
}

/** Whether [rest] reads as a title after "Chapter 3", and not as the rest of a sentence. */
private fun canFollowChapterLabel(rest: String): Boolean {
    val text = rest.trimStart()
    if (text.isEmpty()) return true
    if (text.first() in TITLE_SEPARATORS) return text.first() in ":|" || !isSentence(text.drop(1).trim())
    val endsLikeSentence = text.last() in ".!?;,"
    if (text.first() == ',') return !endsLikeSentence
    return rest.first().isWhitespace() && !text.first().isLowerCase() && !endsLikeSentence
}

/** "He never meant to stay." is a sentence; "The Door." is still a title. */
private fun isSentence(text: String): Boolean {
    if (text.isEmpty() || text.last() !in ".!?;,") return false
    return text.first().isLowerCase() || text.split(' ').size > MAX_PUNCTUATED_TITLE_WORDS
}

private const val MAX_PUNCTUATED_TITLE_WORDS = 4
