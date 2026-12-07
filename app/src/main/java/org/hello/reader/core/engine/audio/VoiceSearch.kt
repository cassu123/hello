package org.hello.reader.core.engine.audio

import java.text.Normalizer
import java.util.Locale
import org.hello.reader.core.model.Book
import org.hello.reader.core.model.LocalLibrary

/**
 * A voice or text search ("play <book> on Hello") after sanitizing. [text] is the free-text
 * query; [title] and [author] are the structured hints Google Assistant may add
 * (`android.intent.extra.title` / `android.intent.extra.artist`). All three are already
 * cleaned by [VoiceSearch.sanitize]. An empty query means "play something from Hello".
 */
data class VoiceQuery(
    val text: String,
    val title: String? = null,
    val author: String? = null,
) {
    val isEmpty: Boolean get() = text.isEmpty() && title == null && author == null
}

/**
 * Pure (JVM-testable) matching for Media3 voice search and `MEDIA_PLAY_FROM_SEARCH`.
 *
 * Search text comes from other apps (Assistant, Android Auto, or any app that sends the intent),
 * so it is cleaned before use and only ever compared with the active profile's own books. Nothing
 * here touches the database, the file system or the network.
 */
object VoiceSearch {

    /** Longest query kept; longer input is cut (a spoken book title is far shorter). */
    const val MAX_QUERY_LENGTH = 200

    private const val SCORE_TITLE_EXACT = 100
    private const val SCORE_TITLE_PREFIX = 85
    private const val SCORE_TITLE_PHRASE = 70
    private const val SCORE_TITLE_WORDS = 55
    private const val SCORE_AUTHOR_EXACT = 50
    private const val SCORE_AUTHOR_PHRASE = 45
    private const val SCORE_AUTHOR_WORDS = 40
    private const val SCORE_MIXED_WORDS = 35
    private const val BONUS_AUTHOR_CONFIRMS = 10
    private const val PENALTY_AUTHOR_CONTRADICTS = 30

    private val APOSTROPHES = Regex("['\u2018\u2019\u02BC`]")
    private val NON_WORD = Regex("[^\\p{L}\\p{N}]+")
    private val MARKS = Regex("\\p{M}+")
    private val FORMAT_CHARS = Regex("\\p{Cf}+")
    private val WHITESPACE = Regex("\\s+")

    /**
     * Cleans raw search text: drops control and format characters, collapses whitespace, trims
     * and caps the length at [MAX_QUERY_LENGTH]. Returns null when nothing usable is left.
     */
    fun sanitize(raw: String?): String? {
        if (raw == null) return null
        val visible = buildString(minOf(raw.length, MAX_QUERY_LENGTH * 2)) {
            for (ch in raw) {
                if (length >= MAX_QUERY_LENGTH * 2) break
                when {
                    Character.isWhitespace(ch) || Character.isSpaceChar(ch) -> append(' ')
                    Character.isISOControl(ch) -> Unit
                    Character.getType(ch) == Character.FORMAT.toInt() -> Unit
                    else -> append(ch)
                }
            }
        }
        val cleaned = visible.replace(WHITESPACE, " ").trim()
        if (cleaned.isEmpty()) return null
        // Don't cut a surrogate pair in half.
        var end = minOf(cleaned.length, MAX_QUERY_LENGTH)
        if (end < cleaned.length && Character.isHighSurrogate(cleaned[end - 1])) end--
        return cleaned.substring(0, end).trim().ifEmpty { null }
    }

    /** Builds a [VoiceQuery] from raw, untrusted parts. */
    fun query(rawText: String?, rawTitle: String? = null, rawAuthor: String? = null): VoiceQuery =
        VoiceQuery(
            text = sanitize(rawText).orEmpty(),
            title = sanitize(rawTitle),
            author = sanitize(rawAuthor),
        )

    /**
     * Lower case, no accents, no apostrophes, words split on anything that isn't a letter/digit.
     * Invisible format characters (e.g. the zero-width non-joiner inside Persian words) are
     * dropped, not turned into spaces, the same way [sanitize] drops them from a query.
     */
    fun normalize(s: String): String {
        val decomposed = Normalizer.normalize(s.lowercase(Locale.ROOT), Normalizer.Form.NFD)
        return decomposed
            .replace(FORMAT_CHARS, "")
            .replace(MARKS, "")
            .replace(APOSTROPHES, "")
            .replace(NON_WORD, " ")
            .trim()
    }

    /**
     * True when [book] belongs to the active library: the signed-in profile's own books
     * ([activeServerId], [activeUserId]) plus imported local books. With no profile, only local
     * books. This mirrors the repository's queries, as a second check against cross-profile leaks.
     */
    fun inActiveLibrary(book: Book, activeServerId: String?, activeUserId: String?): Boolean =
        book.serverId == LocalLibrary.SERVER_ID ||
            (activeServerId != null && book.serverId == activeServerId && book.userId == activeUserId)

    /**
     * Builds the search candidates: in-progress books first (most recent first), then the rest of
     * the library, de-duplicated, audio-capable and inside the active library.
     */
    fun candidates(
        continueReading: List<Book>,
        library: List<Book>,
        activeServerId: String?,
        activeUserId: String?,
    ): List<Book> {
        val seen = HashSet<Pair<String, String>>()
        return (continueReading + library).filter { book ->
            MediaLibraryTreeBuilder.isAudioEligible(book) &&
                inActiveLibrary(book, activeServerId, activeUserId) &&
                seen.add(key(book))
        }
    }

    /** Identity of a book across libraries: the same id may exist on two servers. */
    fun key(book: Book): Pair<String, String> = book.serverId to book.id

    /**
     * Ranks [candidates] against [query], best first. Ties keep the candidates' order, so recently
     * read books win. Books that don't match are left out. An empty query returns the candidates
     * that are in progress ([continueReading], keyed by [key]), most recent first: "play something
     * on Hello" resumes what the reader was listening to.
     */
    fun rank(
        query: VoiceQuery,
        candidates: List<Book>,
        continueReading: Set<Pair<String, String>> = emptySet(),
    ): List<Book> {
        if (query.isEmpty) return candidates.filter { key(it) in continueReading }
        return candidates
            .mapIndexedNotNull { index, book ->
                val score = score(query, book)
                if (score > 0) Triple(score, index, book) else null
            }
            .sortedWith(compareByDescending<Triple<Int, Int, Book>> { it.first }.thenBy { it.second })
            .map { it.third }
    }

    /** Match score for one book; 0 means no match. */
    fun score(query: VoiceQuery, book: Book): Int {
        val title = normalize(book.title)
        val authors = book.authors.map(::normalize).filter { it.isNotEmpty() }
        val text = normalize(query.text)
        val titleHint = query.title?.let(::normalize)?.takeIf { it.isNotEmpty() }
        val authorHint = query.author?.let(::normalize)?.takeIf { it.isNotEmpty() }

        var best = 0
        if (text.isNotEmpty()) {
            best = maxOf(best, plainScore(text, title, authors))
            // "<title> by <author>": split at the last " by " (titles like "Stand by Me" still
            // match through the plain score above).
            val by = text.lastIndexOf(" by ")
            if (by > 0) {
                val t = text.substring(0, by).trim()
                val a = text.substring(by + 4).trim()
                if (t.isNotEmpty() && a.isNotEmpty()) best = maxOf(best, structuredScore(t, a, title, authors))
            }
        }
        if (titleHint != null || authorHint != null) {
            best = maxOf(best, structuredScore(titleHint, authorHint, title, authors))
        }
        return best
    }

    private fun plainScore(q: String, title: String, authors: List<String>): Int =
        maxOf(
            titleScore(q, title),
            authorScore(q, authors),
            mixedScore(q, title, authors),
        )

    private fun structuredScore(titleQuery: String?, authorQuery: String?, title: String, authors: List<String>): Int {
        val authorMatch = authorQuery?.let { authorScore(it, authors) } ?: 0
        if (titleQuery == null) return authorMatch
        val titleMatch = titleScore(titleQuery, title)
        if (titleMatch == 0) return 0
        return when {
            authorQuery == null -> titleMatch
            authorMatch > 0 -> titleMatch + BONUS_AUTHOR_CONFIRMS
            else -> titleMatch - PENALTY_AUTHOR_CONTRADICTS
        }
    }

    private fun titleScore(q: String, title: String): Int {
        if (q.isEmpty() || title.isEmpty()) return 0
        if (q == title) return SCORE_TITLE_EXACT
        // A one-letter query would match nearly every title.
        if (q.length < 2) return 0
        if (title.startsWith("$q ")) return SCORE_TITLE_PREFIX
        if (" $title ".contains(" $q ")) return SCORE_TITLE_PHRASE
        if (allWordsIn(q, words(title))) return SCORE_TITLE_WORDS
        return 0
    }

    private fun authorScore(q: String, authors: List<String>): Int {
        if (q.length < 2 || authors.isEmpty()) return 0
        var best = 0
        for (author in authors) {
            val s = when {
                q == author -> SCORE_AUTHOR_EXACT
                " $author ".contains(" $q ") -> SCORE_AUTHOR_PHRASE
                allWordsIn(q, words(author)) -> SCORE_AUTHOR_WORDS
                else -> 0
            }
            best = maxOf(best, s)
        }
        return best
    }

    /** Every query word appears in the title or the authors, e.g. "mistborn sanderson". */
    private fun mixedScore(q: String, title: String, authors: List<String>): Int {
        if (q.length < 2) return 0
        val pool = words(title) + authors.flatMap(::words)
        return if (allWordsIn(q, pool.toSet())) SCORE_MIXED_WORDS else 0
    }

    private fun words(s: String): Set<String> =
        if (s.isEmpty()) emptySet() else s.split(' ').filter { it.isNotEmpty() }.toSet()

    private fun allWordsIn(q: String, pool: Set<String>): Boolean {
        val qs = words(q)
        return qs.isNotEmpty() && pool.containsAll(qs)
    }
}
