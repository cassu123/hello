package org.hello.reader.feature.reader

import org.hello.reader.core.engine.smil.BookChapters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReadingSpeedTrackerTest {

    private var now = 0L
    private val tracker = ReadingSpeedTracker { now }

    private fun indexOf(vararg words: Int, imageAt: Int = -1) = TextPositionIndex(
        words.mapIndexed { i, count ->
            ReaderSentenceItem("p$i", "c.xhtml", List(count) { "w" }.joinToString(" "), 0L, 0L, imagePath = if (i == imageAt) "/i.png" else null)
        },
        BookChapters.EMPTY,
    )

    private val book = indexOf(100, 100, 100, 100, 5_000, 100)

    private fun move(to: Int, afterMs: Long, index: TextPositionIndex = book, wpm: Float = 250f): Float? {
        now += afterMs
        return tracker.onMoved(index, to, wpm)
    }

    @Test
    fun `the first page only starts the clock`() {
        assertNull(move(0, 30_000L))
    }

    @Test
    fun `a page turn blends in by minutes per word`() {
        move(0, 0L)
        // 100 words in 12s is 500 wpm with weight 1/16: 1 / (15/16/250 + 1/16/500) = 258.06
        assertEquals(258.06f, move(1, 12_000L)!!, 0.05f)
    }

    @Test
    fun `steady reading converges on the real speed`() {
        val long = indexOf(*IntArray(201) { 200 })
        var wpm = 250f
        move(0, 0L, long)
        for (i in 1..200) wpm = move(i, 30_000L, long, wpm)!!
        assertEquals(400f, wpm, 1f)
    }

    @Test
    fun `flipping through is ignored`() {
        move(0, 0L)
        assertNull(move(1, 4_999L))
    }

    @Test
    fun `a long break is ignored and timing carries on after it`() {
        move(0, 0L)
        assertNull(move(1, 120_001L))
        assertEquals(258.06f, move(2, 12_000L)!!, 0.05f)
    }

    @Test
    fun `turning back is ignored`() {
        move(2, 0L)
        assertNull(move(1, 20_000L))
    }

    @Test
    fun `jumps are ignored`() {
        move(4, 0L)
        assertNull(move(5, 110_000L)) // 5000 words at once
    }

    @Test
    fun `impossible speeds are ignored`() {
        move(0, 0L)
        assertNull(move(1, 119_000L)) // 50 wpm
        assertNull(move(3, 6_000L)) // 2000 wpm
    }

    @Test
    fun `pages with pictures are ignored`() {
        val illustrated = indexOf(100, 100, 100, imageAt = 1)
        move(1, 0L, illustrated)
        assertNull(move(2, 30_000L, illustrated))
    }

    @Test
    fun `an interruption is not reading time`() {
        move(0, 0L)
        now += 80_000L
        tracker.restartClock()
        assertEquals(258.06f, move(1, 12_000L)!!, 0.05f)
    }

    @Test
    fun `a paragraph longer than a page is timed as a whole`() {
        move(0, 0L)
        assertNull(move(0, 6_000L))
        assertEquals(258.06f, move(1, 6_000L)!!, 0.05f)
    }
}
