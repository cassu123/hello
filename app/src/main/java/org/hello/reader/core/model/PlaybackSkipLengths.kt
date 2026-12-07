package org.hello.reader.core.model

/** The configured skip lengths shared by playback controls and their labels. */
internal data class PlaybackSkipLengths(val backSeconds: Int, val forwardSeconds: Int) {
    val backMs: Long get() = backSeconds * 1_000L
    val forwardMs: Long get() = forwardSeconds * 1_000L

    companion object {
        const val MIN_SECONDS = 5
        const val MAX_SECONDS = 120
        const val STEP_SECONDS = 5
        val DEFAULT = from(ReaderSettings())

        fun clamp(seconds: Int): Int = seconds.coerceIn(MIN_SECONDS, MAX_SECONDS)

        fun from(settings: ReaderSettings): PlaybackSkipLengths =
            fromSeconds(settings.skipBackSeconds, settings.skipForwardSeconds)

        fun fromSeconds(back: Int, forward: Int): PlaybackSkipLengths =
            PlaybackSkipLengths(clamp(back), clamp(forward))
    }
}
