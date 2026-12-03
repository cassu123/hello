package org.hello.reader.feature.reader

import org.hello.reader.core.engine.smil.BookChapters

/** Where a paragraph sits in its book and chapter, measured in words. */
internal data class TextPlace(
    val paragraph: Int,
    val chapter: Int?,
    /** 0..1 by paragraph, the same measure saved as the book's progress. */
    val bookFraction: Float,
    /** 0..1 of the chapter's words before this paragraph. */
    val chapterFraction: Float?,
    val wordsLeftInChapter: Int?,
    val wordsLeftInBook: Int,
)

/**
 * Word counts for a book, so a position can be turned into "percent of chapter" and "words left"
 * without rescanning it. An image counts as [IMAGE_WORDS] words.
 */
internal class TextPositionIndex(sentences: List<ReaderSentenceItem>, chapters: BookChapters) {

    private val paragraphById = HashMap<String, Int>(sentences.size)
    private val wordsBefore = IntArray(sentences.size + 1)
    private val imagesBefore = IntArray(sentences.size + 1)
    private val chapterOf = IntArray(sentences.size)
    private val chapterStarts = IntArray(chapters.size) { -1 }
    private val chapterEnds = IntArray(chapters.size) { -1 }

    init {
        var chapter = -1
        sentences.forEachIndexed { i, sentence ->
            paragraphById.putIfAbsent(sentence.elementId, i)
            val images = if (sentence.hasImage) 1 else 0
            imagesBefore[i + 1] = imagesBefore[i] + images
            wordsBefore[i + 1] = wordsBefore[i] + countWords(sentence.text) + images * IMAGE_WORDS
            // Never backwards: a repeated element id resolves to the chapter it was first seen in.
            chapters.indexOfElement(sentence.elementId)?.let { chapter = maxOf(chapter, it) }
            chapterOf[i] = chapter
            if (chapter >= 0) {
                if (chapterStarts[chapter] < 0) chapterStarts[chapter] = i
                chapterEnds[chapter] = i + 1
            }
        }
    }

    val totalWords: Int get() = wordsBefore.last()

    /** False for comics, PDFs and other mostly-image books, where reading speed says nothing. */
    val canEstimateTime: Boolean = totalWords > 0 && imagesBefore.last() * IMAGE_WORDS * 2 < totalWords

    fun paragraphOf(elementId: String?): Int? = elementId?.let(paragraphById::get)

    fun wordsBetween(from: Int, to: Int): Int = wordsBefore[to] - wordsBefore[from]

    fun hasImageBetween(from: Int, to: Int): Boolean = imagesBefore[to] > imagesBefore[from]

    fun placeOf(elementId: String?): TextPlace? {
        val i = paragraphOf(elementId) ?: return null
        val chapter = chapterOf[i].takeIf { it >= 0 }
        val start = chapter?.let { chapterStarts[it] }
        val end = chapter?.let { chapterEnds[it] }
        val chapterWords = if (start != null && end != null) wordsBetween(start, end) else 0
        return TextPlace(
            paragraph = i,
            chapter = chapter,
            bookFraction = if (chapterOf.size <= 1) 0f else i.toFloat() / (chapterOf.size - 1),
            chapterFraction = if (start != null && chapterWords > 0) wordsBetween(start, i).toFloat() / chapterWords else null,
            wordsLeftInChapter = if (end != null && chapterWords > 0) wordsBetween(i, end) else null,
            wordsLeftInBook = wordsBetween(i, chapterOf.size),
        )
    }

    companion object {
        const val IMAGE_WORDS = 60
    }
}

/** Space-separated words, plus one word per two Chinese or Japanese characters, which have no spaces. */
internal fun countWords(text: String): Int {
    var words = 0
    var ideographs = 0
    var inWord = false
    for (c in text) {
        when {
            c.isWhitespace() -> inWord = false
            c in '぀'..'ヿ' || c in '㐀'..'䶿' || c in '一'..'鿿' -> {
                ideographs++
                inWord = false
            }
            c.isLetterOrDigit() -> if (!inWord) {
                words++
                inWord = true
            }
        }
    }
    return words + (ideographs + 1) / 2
}
