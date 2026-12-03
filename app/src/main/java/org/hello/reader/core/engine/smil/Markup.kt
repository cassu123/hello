package org.hello.reader.core.engine.smil

/**
 * Tag scanning for untrusted book markup, in time linear in its length. The obvious regexes
 * (`<tag\b([^>]*)>`, `<p>(.*?)</p>`) rescan to the end of the input from every unclosed tag, so
 * a few hundred KB of broken markup could hang opening a book for hours.
 */
internal object Markup {

    /** Stands in for removed markup so source positions don't move; dropped from extracted text. */
    const val FILLER = '\u0000'

    /** `name="value"` pairs. The lookbehind makes a match start only at the start of a name. */
    val attributeRegex = Regex("""(?<![a-zA-Z0-9_:-])([a-zA-Z0-9_:-]+)\s*=\s*["']([^"']*)["']""")

    class Tag(val start: Int, val endExclusive: Int, val isClosing: Boolean, val name: String, val attributes: String) {
        val isSelfClosed: Boolean get() = attributes.endsWith("/")
    }

    class Element(val start: Int, val endExclusive: Int, val bodyStart: Int, val name: String, val attributes: String, val body: String)

    private fun Char.isWordChar() = isLetterOrDigit() || this == '_'

    /** Every opening and closing tag, in order. */
    fun tags(markup: String): Sequence<Tag> = sequence {
        var from = 0
        while (true) {
            val open = markup.indexOf('<', from)
            if (open < 0) break
            val closing = open + 1 < markup.length && markup[open + 1] == '/'
            val nameStart = if (closing) open + 2 else open + 1
            if (nameStart >= markup.length || !markup[nameStart].isWordChar()) {
                from = open + 1
                continue
            }
            var nameEnd = nameStart + 1
            while (nameEnd < markup.length && (markup[nameEnd].isWordChar() || markup[nameEnd] in ":.-")) nameEnd++
            val close = markup.indexOf('>', nameEnd)
            if (close < 0) break
            yield(Tag(open, close + 1, closing, markup.substring(nameStart, nameEnd).lowercase(), markup.substring(nameEnd, close)))
            from = close + 1
        }
    }

    private fun nameAt(markup: String, at: Int, names: List<String>): String? = names.firstOrNull { name ->
        markup.regionMatches(at, name, 0, name.length, ignoreCase = true) &&
            markup.getOrNull(at + name.length)?.isWordChar() != true
    }

    /** Attribute text of every opening `<name ...>`, like `<name\b([^>]*)>`. */
    fun openTags(markup: String, name: String): Sequence<Tag> = sequence {
        val names = listOf(name)
        var from = 0
        while (true) {
            val open = markup.indexOf('<', from)
            if (open < 0) break
            if (nameAt(markup, open + 1, names) == null) {
                from = open + 1
                continue
            }
            val close = markup.indexOf('>', open + 1 + name.length)
            if (close < 0) break
            yield(Tag(open, close + 1, false, name, markup.substring(open + 1 + name.length, close)))
            from = close + 1
        }
    }

    /** Each element up to its first closing tag, like `<(names)\b([^>]*)>(.*?)</\1>`. */
    fun elements(markup: String, vararg names: String): Sequence<Element> = sequence {
        val wanted = names.toList()
        // The next closing tag per name only moves forward, so each is searched for once.
        val nextClose = HashMap<String, Int>()
        var from = 0
        while (true) {
            val open = markup.indexOf('<', from)
            if (open < 0) break
            val name = nameAt(markup, open + 1, wanted)
            if (name == null) {
                from = open + 1
                continue
            }
            val openEnd = markup.indexOf('>', open + 1 + name.length)
            if (openEnd < 0) break
            var close = nextClose[name]
            if (close == null || (close >= 0 && close <= openEnd)) {
                close = markup.indexOf("</$name>", openEnd + 1, ignoreCase = true)
                nextClose[name] = close
            }
            if (close < 0) {
                from = open + 1
                continue
            }
            val end = close + name.length + 3
            yield(
                Element(
                    start = open,
                    endExclusive = end,
                    bodyStart = openEnd + 1,
                    name = name,
                    attributes = markup.substring(open + 1 + name.length, openEnd),
                    body = markup.substring(openEnd + 1, close),
                ),
            )
            from = end
        }
    }

    /** Comments, `<head>`, `<script>` and `<style>` overwritten with [FILLER], keeping every position. */
    fun blankNonContent(markup: String): String {
        val chars = markup.toCharArray()
        var from = 0
        while (true) {
            val start = markup.indexOf("<!--", from)
            if (start < 0) break
            val end = markup.indexOf("-->", start + 4)
            if (end < 0) break
            chars.fill(FILLER, start, end + 3)
            from = end + 3
        }
        for (name in listOf("head", "script", "style")) {
            val current = String(chars)
            for (element in elements(current, name)) chars.fill(FILLER, element.start, element.endExclusive)
        }
        return String(chars)
    }

    /** Each tag replaced by a space, like `<[^>]+>`. */
    fun stripTags(markup: String): String {
        if ('<' !in markup) return markup
        val out = StringBuilder(markup.length)
        var from = 0
        while (true) {
            val open = markup.indexOf('<', from)
            if (open < 0) break
            val close = markup.indexOf('>', open + 1)
            if (close < 0) break
            out.append(markup, from, open)
            if (close == open + 1) out.append("<>") else out.append(' ')
            from = close + 1
        }
        out.append(markup, from, markup.length)
        return out.toString()
    }
}
