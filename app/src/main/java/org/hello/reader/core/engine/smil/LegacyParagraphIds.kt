package org.hello.reader.core.engine.smil

import java.util.TreeMap

/**
 * The paragraph numbering of Hello 1.6 and earlier (`p_1`, `p_2`, ...). Highlights, bookmarks and
 * saved positions are stored by it, so the parser may find more kinds of blocks but must never
 * renumber these. **Don't change the rules in here**: they describe files already on users' phones.
 *
 * 1.6 counted each `<p>`, `<h1>`..`<h4>` and `<blockquote>` with text, in every (x)html file whose
 * path has neither "nav" nor "toc", ordered by the first package's spine and then by path.
 */
internal object LegacyParagraphIds {

    /** [text] is what 1.6 displayed, which saved character offsets count into. */
    class Paragraph(val id: String, val htmlId: String?, val start: Int, val endExclusive: Int, val text: String)

    class Numbering(
        /** The documents 1.6 showed, in its order. All of them stay in the book. */
        val documents: List<String>,
        private val paragraphsByDocument: Map<String, List<Paragraph>>,
    ) {
        fun paragraphsIn(document: String): List<Paragraph> = paragraphsByDocument[document].orEmpty()
    }

    /** [ids] and the ids that should lead to the same place, per block. */
    class Assignment(
        val ids: Map<Int, String>,
        val aliases: Map<Int, List<String>>,
        val savedTexts: Map<Int, Map<String, String>>,
        val homeless: List<String>,
    )

    private val whitespaceRegex = Regex("""\s+""")
    private val idAttrRegex = Regex("""\bid\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)

    fun number(entryNames: Set<String>, primarySpine: List<String>, read: (String) -> String?): Numbering {
        val position = primarySpine.withIndex().associate { (i, href) -> href to i }
        val documents = entryNames
            .filter { it.endsWith(".xhtml", true) || it.endsWith(".html", true) || it.endsWith(".htm", true) }
            .filterNot { it.contains("nav", ignoreCase = true) || it.contains("toc", ignoreCase = true) }
            .sortedWith(compareBy<String> { position[it] ?: Int.MAX_VALUE }.thenBy { it })

        var counter = 0
        val byDocument = documents.associateWith { document ->
            val markup = read(document).orEmpty()
            Markup.elements(markup, "p", "h1", "h2", "h3", "h4", "blockquote")
                .mapNotNull { element ->
                    val text = textAsShown(element.body)
                    if (text.isEmpty()) return@mapNotNull null
                    Paragraph(
                        id = "p_${++counter}",
                        htmlId = idAttrRegex.find(element.attributes)?.groupValues?.get(1)?.trim(),
                        start = element.start,
                        endExclusive = element.endExclusive,
                        text = text,
                    )
                }
                .toList()
        }
        return Numbering(documents, byDocument)
    }

    /** Markup as 1.6 displayed it: a space for every tag, and only these entities decoded. */
    fun textAsShown(markup: String): String {
        val decoded = Markup.stripTags(markup)
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&#39;", "'")
            .replace("&#8217;", "\u2019")
            .replace("&#8216;", "\u2018")
            .replace("&#8220;", "\u201C")
            .replace("&#8221;", "\u201D")
            .replace("&#8212;", "\u2014")
            .replace("&#8211;", "\u2013")
        return whitespaceRegex.replace(decoded, " ").trim()
    }

    /** A block the current parser produced, by where it came from in the file. */
    class Block(val start: Int, val endExclusive: Int, val hasText: Boolean, val htmlId: String?, val text: String)

    /**
     * Gives each old paragraph a home: the block with its first words, else the block containing it (a table
     * row), else the next block. A home already taken keeps its id and gets the other as an alias.
     */
    fun assign(paragraphs: List<Paragraph>, blocks: List<Block>): Assignment {
        val ids = HashMap<Int, String>()
        val aliases = HashMap<Int, MutableList<String>>()
        val savedTexts = HashMap<Int, MutableMap<String, String>>()
        if (blocks.isEmpty()) return Assignment(ids, aliases, savedTexts, paragraphs.map { it.id })

        val byStart = TreeMap<Int, MutableList<Int>>()
        blocks.forEachIndexed { i, block -> byStart.getOrPut(block.start) { mutableListOf() }.add(i) }

        for (paragraph in paragraphs) {
            // Lowest index, not lowest start: a quote's own text can follow the paragraphs inside it.
            val inside = byStart.subMap(paragraph.start, paragraph.endExclusive).values.asSequence()
                .flatten()
                .filter { blocks[it].hasText && it !in ids }
                .minOrNull()
            val holdsText = inside
                ?: byStart.headMap(paragraph.start, true).descendingMap().values.asSequence()
                    .flatten()
                    .take(MAX_ENCLOSING_LOOKBACK)
                    .firstOrNull { blocks[it].hasText && blocks[it].endExclusive > paragraph.start }
            val home = holdsText
                ?: byStart.ceilingEntry(paragraph.start)?.value?.first()
                ?: byStart.lastEntry()!!.value.last()

            // Only the block with the paragraph's words takes its id; a mere neighbor gets an alias.
            if (holdsText != null && home !in ids) {
                ids[home] = paragraph.id
            } else {
                aliases.getOrPut(home) { mutableListOf() }.add(paragraph.id)
            }
            if (holdsText != null && paragraph.text != blocks[home].text) {
                savedTexts.getOrPut(home) { linkedMapOf() }[paragraph.id] = paragraph.text
            }
            // 1.6 saved positions by the element's own id when it had one.
            if (paragraph.htmlId != null && paragraph.htmlId != blocks[home].htmlId) {
                aliases.getOrPut(home) { mutableListOf() }.add(paragraph.htmlId)
            }
        }
        return Assignment(ids, aliases, savedTexts, emptyList())
    }

    private const val MAX_ENCLOSING_LOOKBACK = 16
}
