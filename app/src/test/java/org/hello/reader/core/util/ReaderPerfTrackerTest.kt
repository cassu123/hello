package org.hello.reader.core.util

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ReaderPerfTrackerTest {

    @Before
    fun setUp() {
        ReaderPerfTracker.resetForTesting(isFirst = true)
    }

    @After
    fun tearDown() {
        ReaderPerfTracker.resetForTesting(isFirst = true)
    }

    @Test
    fun `when logging is disabled logHandler receives message but android log sink is not invoked`() {
        ReaderPerfTracker.isLoggingEnabled = { false }

        val handlerMessages = mutableListOf<Pair<String, String>>()
        val sinkMessages = mutableListOf<Pair<String, String>>()

        ReaderPerfTracker.logHandler = { tag, msg -> handlerMessages.add(tag to msg) }
        ReaderPerfTracker.logSink = { tag, msg -> sinkMessages.add(tag to msg) }

        ReaderPerfTracker.logContentLoad(50L, hit = true)

        assertEquals("logHandler must receive the message even when logcat is disabled", 1, handlerMessages.size)
        assertEquals(ReaderPerfTracker.TAG to "Content load: 50ms (HIT, firstInProcess=true)", handlerMessages[0])

        assertEquals("logSink must not be invoked when logging is disabled", 0, sinkMessages.size)
    }

    @Test
    fun `when logging is enabled both logHandler and android log sink receive messages`() {
        ReaderPerfTracker.isLoggingEnabled = { true }

        val handlerMessages = mutableListOf<Pair<String, String>>()
        val sinkMessages = mutableListOf<Pair<String, String>>()

        ReaderPerfTracker.logHandler = { tag, msg -> handlerMessages.add(tag to msg) }
        ReaderPerfTracker.logSink = { tag, msg -> sinkMessages.add(tag to msg) }

        ReaderPerfTracker.logPagination(120L, hit = false)

        assertEquals(1, handlerMessages.size)
        assertEquals(ReaderPerfTracker.TAG to "Pagination: 120ms (MISS, firstInProcess=true)", handlerMessages[0])

        assertEquals(1, sinkMessages.size)
        assertEquals(ReaderPerfTracker.TAG to "Pagination: 120ms (MISS, firstInProcess=true)", sinkMessages[0])
    }

    @Test
    fun `with fake clock from 1000 to 1250 logFirstPagesReady reports exactly 250ms`() {
        var currentTime = 1000L
        ReaderPerfTracker.nowMsProvider = { currentTime }

        val handlerMessages = mutableListOf<Pair<String, String>>()
        ReaderPerfTracker.logHandler = { tag, msg -> handlerMessages.add(tag to msg) }

        ReaderPerfTracker.onSessionOpen()

        currentTime = 1250L
        ReaderPerfTracker.logFirstPagesReady()

        assertEquals(1, handlerMessages.size)
        assertEquals(
            ReaderPerfTracker.TAG to "First pages ready: 250ms total from session open (firstInProcess=true)",
            handlerMessages[0],
        )

        // Ensure calling logFirstPagesReady a second time in the same session does not log duplicate
        ReaderPerfTracker.logFirstPagesReady()
        assertEquals(1, handlerMessages.size)
    }

    @Test
    fun `defensive clamping ensures negative duration cannot be reported if clock moves backwards`() {
        var currentTime = 2000L
        ReaderPerfTracker.nowMsProvider = { currentTime }

        val handlerMessages = mutableListOf<Pair<String, String>>()
        ReaderPerfTracker.logHandler = { tag, msg -> handlerMessages.add(tag to msg) }

        ReaderPerfTracker.onSessionOpen()

        // Clock moves backwards from 2000 to 1500
        currentTime = 1500L
        ReaderPerfTracker.logFirstPagesReady()

        assertEquals(1, handlerMessages.size)
        assertEquals(
            ReaderPerfTracker.TAG to "First pages ready: 0ms total from session open (firstInProcess=true)",
            handlerMessages[0],
        )

        // Direct negative durations passed to logContentLoad and logPagination are clamped to 0
        ReaderPerfTracker.logContentLoad(-30L, hit = false)
        assertEquals(
            ReaderPerfTracker.TAG to "Content load: 0ms (MISS, firstInProcess=false)",
            handlerMessages[1],
        )

        ReaderPerfTracker.logPagination(-15L, hit = true)
        assertEquals(
            ReaderPerfTracker.TAG to "Pagination: 0ms (HIT, firstInProcess=false)",
            handlerMessages[2],
        )
    }

    @Test
    fun `isFirstLoadInProcess transitions from true to false after first pages ready`() {
        assertTrue(ReaderPerfTracker.isFirstLoadInProcess())

        ReaderPerfTracker.onSessionOpen()
        assertTrue("Still first load before pages are ready", ReaderPerfTracker.isFirstLoadInProcess())

        ReaderPerfTracker.logFirstPagesReady()
        assertFalse("Transitions to false after first open completes", ReaderPerfTracker.isFirstLoadInProcess())

        // Subsequent session maintains isFirstLoadInProcess = false
        val handlerMessages = mutableListOf<Pair<String, String>>()
        ReaderPerfTracker.logHandler = { tag, msg -> handlerMessages.add(tag to msg) }

        ReaderPerfTracker.onSessionOpen()
        ReaderPerfTracker.logFirstPagesReady()

        assertEquals(1, handlerMessages.size)
        assertTrue(handlerMessages[0].second.contains("firstInProcess=false"))
    }

    @Test
    fun `nowMs returns non-decreasing monotonic time values`() {
        val t1 = ReaderPerfTracker.nowMs()
        val t2 = ReaderPerfTracker.nowMs()
        assertTrue("Monotonic clock must be non-decreasing (t1=$t1, t2=$t2)", t2 >= t1)
    }

    @Test
    fun `with fake clock from 0 to 250 logFirstPagesReady reports exactly 250ms`() {
        var currentTime = 0L
        ReaderPerfTracker.nowMsProvider = { currentTime }

        val handlerMessages = mutableListOf<Pair<String, String>>()
        ReaderPerfTracker.logHandler = { tag, msg -> handlerMessages.add(tag to msg) }

        ReaderPerfTracker.onSessionOpen()

        currentTime = 250L
        ReaderPerfTracker.logFirstPagesReady()

        assertEquals(1, handlerMessages.size)
        assertEquals(
            ReaderPerfTracker.TAG to "First pages ready: 250ms total from session open (firstInProcess=true)",
            handlerMessages[0],
        )
    }

    @Test
    fun `with negative fake clock from -5000 to -4750 logFirstPagesReady reports exactly 250ms`() {
        var currentTime = -5000L
        ReaderPerfTracker.nowMsProvider = { currentTime }

        val handlerMessages = mutableListOf<Pair<String, String>>()
        ReaderPerfTracker.logHandler = { tag, msg -> handlerMessages.add(tag to msg) }

        ReaderPerfTracker.onSessionOpen()

        currentTime = -4750L
        ReaderPerfTracker.logFirstPagesReady()

        assertEquals(1, handlerMessages.size)
        assertEquals(
            ReaderPerfTracker.TAG to "First pages ready: 250ms total from session open (firstInProcess=true)",
            handlerMessages[0],
        )
    }

    @Test
    fun `logFirstPagesReady without onSessionOpen reports 0ms`() {
        val handlerMessages = mutableListOf<Pair<String, String>>()
        ReaderPerfTracker.logHandler = { tag, msg -> handlerMessages.add(tag to msg) }

        ReaderPerfTracker.logFirstPagesReady()

        assertEquals(1, handlerMessages.size)
        assertEquals(
            ReaderPerfTracker.TAG to "First pages ready: 0ms total from session open (firstInProcess=true)",
            handlerMessages[0],
        )
    }
}
