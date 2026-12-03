package org.hello.reader.feature.reader

/**
 * Learns silent reading speed from the time between page turns. Only believable stretches count:
 * forward, a few seconds to two minutes long (KOReader's statistics use the same 5s and 120s
 * bounds), at a plausible speed, and without images. Flipping, jumps and breaks are ignored.
 */
internal class ReadingSpeedTracker(private val nowMs: () -> Long) {

    private var paragraph: Int? = null
    private var sinceMs = 0L

    /** Starts timing again from the current place, after a break or while something covers the page. */
    fun restartClock() {
        sinceMs = nowMs()
    }

    /** Records that [toParagraph] is now at the top of the page. Returns the new speed, or null if nothing was learned. */
    fun onMoved(index: TextPositionIndex, toParagraph: Int, wordsPerMinute: Float): Float? {
        val from = paragraph
        // A paragraph longer than a page keeps the top: keep timing until it changes.
        if (from == toParagraph) return null
        val now = nowMs()
        val elapsedMs = now - sinceMs
        paragraph = toParagraph
        sinceMs = now

        if (from == null || toParagraph < from || elapsedMs !in MIN_INTERVAL_MS..MAX_INTERVAL_MS) return null
        if (index.hasImageBetween(from, toParagraph)) return null
        val words = index.wordsBetween(from, toParagraph)
        if (words !in 1..MAX_WORDS_PER_TURN) return null
        val minutes = elapsedMs / 60_000f
        if (words / minutes !in MIN_WPM..MAX_WPM) return null

        // Average minutes per word rather than speeds, so a few quick pages don't shorten every estimate.
        val weight = words / (words + SMOOTHING_WORDS)
        val pace = (1f - weight) / wordsPerMinute + weight * (minutes / words)
        return 1f / pace
    }

    companion object {
        /** Between the 238 (non-fiction) and 260 (fiction) averages of Brysbaert's 2019 meta-analysis. */
        const val DEFAULT_WPM = 250f
        const val MIN_WPM = 60f
        const val MAX_WPM = 900f
        private const val MIN_INTERVAL_MS = 5_000L
        private const val MAX_INTERVAL_MS = 120_000L
        private const val MAX_WORDS_PER_TURN = 1_000
        private const val SMOOTHING_WORDS = 1_500f
    }
}
