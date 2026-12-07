package org.hello.reader.core.engine.audio

import org.hello.reader.core.model.PlaybackSkipLengths
import org.hello.reader.core.model.ReaderSettings
import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackSkipLengthsTest {
    @Test
    fun defaultSettingsSkipBackFifteenSecondsAndForwardThirtySeconds() {
        val lengths = PlaybackSkipLengths.from(ReaderSettings())

        assertEquals(15, lengths.backSeconds)
        assertEquals(30, lengths.forwardSeconds)
        assertEquals(15_000L, lengths.backMs)
        assertEquals(30_000L, lengths.forwardMs)
    }

    @Test
    fun skipLengthsClampToFiveThroughOneHundredTwentySeconds() {
        val lengths = PlaybackSkipLengths.from(ReaderSettings(skipBackSeconds = 4, skipForwardSeconds = 121))

        assertEquals(5, lengths.backSeconds)
        assertEquals(120, lengths.forwardSeconds)
        assertEquals(5_000L, lengths.backMs)
        assertEquals(120_000L, lengths.forwardMs)
    }

    @Test
    fun configuredLengthsControlBothDurations() {
        val lengths = PlaybackSkipLengths.from(ReaderSettings(skipBackSeconds = 45, skipForwardSeconds = 90))

        assertEquals(45_000L, lengths.backMs)
        assertEquals(90_000L, lengths.forwardMs)
    }
}
