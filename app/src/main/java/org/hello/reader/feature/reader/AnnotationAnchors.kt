package org.hello.reader.feature.reader

import org.hello.reader.core.engine.smil.EpubOverlayExtractor
import org.hello.reader.core.model.AnnotationType
import org.hello.reader.core.model.BookAnnotation
import kotlin.math.abs

/**
 * Puts saved highlights and bookmarks on the text they were made on. A parser change can move
 * offsets (1.6 put a space where each tag was and left some entities undecoded), so a highlight
 * is checked against the words saved with it. Nothing in the database is rewritten.
 */
internal class AnnotationAnchors(private val items: List<ReaderSentenceItem>) {

    private val indexById = HashMap<String, Int>(items.size)
    private val indexByAlias = HashMap<String, Int>()
    private val documents = HashMap<String, SearchText>()

    init {
        items.forEachIndexed { i, item ->
            indexById.putIfAbsent(item.elementId, i)
            item.aliases.forEach { indexByAlias.putIfAbsent(it, i) }
        }
    }

    /** The element now standing where [elementId] was, or null if there is none. */
    fun currentId(elementId: String): String? =
        (indexById[elementId] ?: indexByAlias[elementId])?.let { items[it].elementId }

    fun place(annotation: BookAnnotation): BookAnnotation {
        val savedId = annotation.elementId ?: return annotation
        val index = indexById[savedId] ?: indexByAlias[savedId]
        val selected = annotation.selectedText
        if (annotation.type != AnnotationType.HIGHLIGHT || selected.isNullOrBlank()) {
            return if (index == null) annotation else annotation.withElement(items[index].elementId)
        }
        val item = index?.let(items::get)
        val start = annotation.startOffset
        val end = annotation.endOffset
        if (item != null && start in 0..end && end <= item.text.length && item.text.regionMatches(start, selected, 0, end - start) && selected.length == end - start) {
            return annotation.withElement(item.elementId)
        }

        if (item != null && savedId in item.noteIds) {
            // The words are in this paragraph's footnote now: lead to it, color nothing in the body.
            return annotation.copy(elementId = item.elementId, startOffset = 0, endOffset = 0)
        }
        val href = item?.textHref ?: annotation.textHref
        val found = href
            ?.let { documents.getOrPut(it) { SearchText(items, it) } }
            ?.find(selected, index, start, item?.savedTexts?.get(savedId))
        return when {
            found != null -> annotation.copy(
                elementId = items[found.item].elementId,
                startOffset = found.start,
                endOffset = found.end,
            )
            // The words are gone: keep it in the notes list, but don't color other words.
            else -> annotation.copy(elementId = item?.elementId ?: savedId, startOffset = 0, endOffset = 0)
        }
    }

    private fun BookAnnotation.withElement(id: String) = if (id == elementId) this else copy(elementId = id)

    private class Found(val item: Int, val start: Int, val end: Int)

    /** One document's text without whitespace, and where each remaining character came from. */
    private class SearchText(items: List<ReaderSentenceItem>, href: String) {
        private val text: String
        private val itemAt: IntArray
        private val offsetAt: IntArray
        private val firstCharOfItem = HashMap<Int, Int>()

        init {
            val chars = StringBuilder()
            val fromItem = ArrayList<Int>()
            val fromOffset = ArrayList<Int>()
            items.forEachIndexed { i, item ->
                if (item.textHref != href) return@forEachIndexed
                firstCharOfItem[i] = chars.length
                item.text.forEachIndexed { offset, c ->
                    if (!c.isWhitespace()) {
                        chars.append(c)
                        fromItem += i
                        fromOffset += offset
                    }
                }
            }
            text = chars.toString()
            itemAt = fromItem.toIntArray()
            offsetAt = fromOffset.toIntArray()
        }

        fun find(selected: String, savedItem: Int?, savedOffset: Int, savedText: String?): Found? {
            val wanted = normalized(selected)
            if (wanted.isEmpty()) return null

            var expected = savedItem?.let(firstCharOfItem::get) ?: 0
            if (savedItem != null && savedText != null) {
                // The old text is known, so this is exact, even for a word the paragraph repeats.
                var itemEnd = expected
                while (itemEnd < text.length && itemAt[itemEnd] == savedItem) itemEnd++
                val within = text.substring(expected, itemEnd).indexOf(normalized(savedText)).coerceAtLeast(0)
                expected += within + normalized(savedText.substring(0, savedOffset.coerceIn(0, savedText.length))).length
            } else if (savedItem != null) {
                while (expected < text.length && itemAt[expected] == savedItem && offsetAt[expected] < savedOffset) expected++
            }
            var best = -1
            var at = text.indexOf(wanted)
            while (at >= 0) {
                if (best < 0 || abs(at - expected) < abs(best - expected)) best = at
                if (at > expected) break
                at = text.indexOf(wanted, at + 1)
            }
            if (best < 0) return null
            val item = itemAt[best]
            var last = best + wanted.length - 1
            // A 1.6 blockquote is several paragraphs now: paint up to the end of the first.
            while (itemAt[last] != item) last--
            return Found(item, offsetAt[best], offsetAt[last] + 1)
        }

        private fun normalized(value: String): String =
            EpubOverlayExtractor.decodeHtmlEntities(value).filterNot { it.isWhitespace() }
    }
}
