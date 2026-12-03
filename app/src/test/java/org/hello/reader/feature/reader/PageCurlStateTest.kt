package org.hello.reader.feature.reader

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PageCurlStateTest {

    private val totalWidth = 600f
    private val totalHeight = 1000f
    private val leafWidth = 300f // Dual page half width

    @Test
    fun `drag delta with negative X resolves to forward turn`() {
        val state = PageCurlState(spreadCount = 5, isDualPage = true)
        val started = state.onDragStarted(
            downPos = Offset(450f, 800f),
            dragDelta = Offset(-15f, -5f),
            currentSpreadIndex = 1,
            totalHeight = totalHeight,
            leafWidth = leafWidth,
        )

        assertTrue(started)
        assertTrue(state.isCurling)
        assertTrue(state.isForward)
        assertEquals(CurlCorner.BOTTOM_RIGHT, state.activeCorner)
        assertEquals(2, state.pendingTargetSpread)
        // Synchronously initialized without stale 0 or previous turn coordinates:
        assertEquals(leafWidth - 15f, state.touchPos.x, 0.01f)
        assertEquals(totalHeight - 5f, state.touchPos.y, 0.01f)
    }

    @Test
    fun `drag delta with positive X resolves to backward turn from anywhere`() {
        val state = PageCurlState(spreadCount = 5, isDualPage = true)
        // User touching right side (500f) but swiping right (+20f) to go backward
        val started = state.onDragStarted(
            downPos = Offset(500f, 200f),
            dragDelta = Offset(20f, 0f),
            currentSpreadIndex = 2,
            totalHeight = totalHeight,
            leafWidth = leafWidth,
        )

        assertTrue(started)
        assertTrue(state.isCurling)
        assertFalse(state.isForward)
        assertEquals(CurlCorner.TOP_LEFT, state.activeCorner)
        assertEquals(1, state.pendingTargetSpread)
        // Starts at 0 + deltaX = 20f synchronously
        assertEquals(20f, state.touchPos.x, 0.01f)
        assertEquals(0f, state.touchPos.y, 0.01f)
    }

    @Test
    fun `cannot drag forward on last spread or backward on first spread`() {
        val state = PageCurlState(spreadCount = 5, isDualPage = true)

        // Backward on first spread (index 0)
        val backwardOnFirst = state.onDragStarted(
            downPos = Offset(200f, 500f),
            dragDelta = Offset(25f, 0f),
            currentSpreadIndex = 0,
            totalHeight = totalHeight,
            leafWidth = leafWidth,
        )
        assertFalse(backwardOnFirst)
        assertFalse(state.isCurling)

        // Forward on last spread (index 4)
        val forwardOnLast = state.onDragStarted(
            downPos = Offset(400f, 500f),
            dragDelta = Offset(-25f, 0f),
            currentSpreadIndex = 4,
            totalHeight = totalHeight,
            leafWidth = leafWidth,
        )
        assertFalse(forwardOnLast)
        assertFalse(state.isCurling)
    }

    @Test
    fun `synchronous drag updates accumulate without delay`() {
        val state = PageCurlState(spreadCount = 3, isDualPage = false)
        state.onDragStarted(
            downPos = Offset(500f, 800f),
            dragDelta = Offset(-10f, 0f),
            currentSpreadIndex = 0,
            totalHeight = totalHeight,
            leafWidth = 600f,
        )
        assertEquals(590f, state.touchPos.x, 0.01f)

        state.onDragDelta(Offset(-30f, 5f))
        assertEquals(560f, state.touchPos.x, 0.01f)
        assertEquals(totalHeight + 5f, state.touchPos.y, 0.01f)

        state.onDragDelta(Offset(-50f, -10f))
        assertEquals(510f, state.touchPos.x, 0.01f)
        assertEquals(totalHeight - 5f, state.touchPos.y, 0.01f)
    }

    @Test
    fun `shouldCompleteTurn honors halfway threshold and fling velocity`() {
        val state = PageCurlState(spreadCount = 3, isDualPage = true)
        state.isForward = true

        // Progress >= 0.40 with forward motion -> completes
        assertTrue(state.shouldCompleteTurn(progress = 0.45f, velocityX = -50f))
        // Progress >= 0.40 with backward release motion -> cancels
        assertFalse(state.shouldCompleteTurn(progress = 0.45f, velocityX = 50f))
        // Progress < 0.40 without fling -> cancels
        assertFalse(state.shouldCompleteTurn(progress = 0.25f, velocityX = -100f))
        // Progress < 0.40 with forward fling velocity -> completes
        assertTrue(state.shouldCompleteTurn(progress = 0.15f, velocityX = -700f))

        // Backward turn tests
        state.isForward = false
        assertTrue(state.shouldCompleteTurn(progress = 0.45f, velocityX = 50f))
        assertFalse(state.shouldCompleteTurn(progress = 0.45f, velocityX = -50f))
        assertTrue(state.shouldCompleteTurn(progress = 0.20f, velocityX = 750f))
    }

    @Test
    fun `single page backward drag selects right corner and negative leafWidth initialX with 2x delta`() {
        val singleLeafWidth = 600f
        val state = PageCurlState(spreadCount = 5, isDualPage = false)

        // Bottom half swipe right
        val startedBottom = state.onDragStarted(
            downPos = Offset(200f, 800f),
            dragDelta = Offset(15f, 0f),
            currentSpreadIndex = 2,
            totalHeight = totalHeight,
            leafWidth = singleLeafWidth,
        )
        assertTrue(startedBottom)
        assertTrue(state.isCurling)
        assertFalse(state.isForward)
        assertEquals(CurlCorner.BOTTOM_RIGHT, state.activeCorner)
        assertEquals(1, state.pendingTargetSpread)
        // Starts at -leafWidth + deltaX * 2 = -600 + 30 = -570
        assertEquals(-singleLeafWidth + 30f, state.touchPos.x, 0.01f)
        assertEquals(totalHeight, state.touchPos.y, 0.01f)

        // Top half swipe right
        val stateTop = PageCurlState(spreadCount = 5, isDualPage = false)
        val startedTop = stateTop.onDragStarted(
            downPos = Offset(200f, 200f),
            dragDelta = Offset(10f, 5f),
            currentSpreadIndex = 2,
            totalHeight = totalHeight,
            leafWidth = singleLeafWidth,
        )
        assertTrue(startedTop)
        assertEquals(CurlCorner.TOP_RIGHT, stateTop.activeCorner)
        assertEquals(-singleLeafWidth + 20f, stateTop.touchPos.x, 0.01f)
        assertEquals(5f, stateTop.touchPos.y, 0.01f)
    }

    @Test
    fun `single page onDragDelta scales horizontal delta by 2x and respects bounds`() {
        val singleLeafWidth = 500f
        val state = PageCurlState(spreadCount = 3, isDualPage = false)
        state.onDragStarted(
            downPos = Offset(100f, 800f),
            dragDelta = Offset(10f, 0f),
            currentSpreadIndex = 1,
            totalHeight = totalHeight,
            leafWidth = singleLeafWidth,
        )
        // Started at -500 + 20 = -480
        assertEquals(-480f, state.touchPos.x, 0.01f)

        // Delta of +50f moves touchPos by +100f
        state.onDragDelta(Offset(50f, 0f), singleLeafWidth, totalHeight)
        assertEquals(-380f, state.touchPos.x, 0.01f)

        // Delta of +300f moves touchPos by +600f -> +220f
        state.onDragDelta(Offset(300f, 0f), singleLeafWidth, totalHeight)
        assertEquals(220f, state.touchPos.x, 0.01f)

        // Overdrag beyond maxX (+leafWidth * 1.1 = 550f) clamps at 550f
        state.onDragDelta(Offset(400f, 0f), singleLeafWidth, totalHeight)
        assertEquals(550f, state.touchPos.x, 0.01f)

        // Drag backward beyond minX (-leafWidth * 1.1 = -550f) clamps at -550f
        state.onDragDelta(Offset(-1000f, 0f), singleLeafWidth, totalHeight)
        assertEquals(-550f, state.touchPos.x, 0.01f)
    }

    @Test
    fun `shouldCompleteTurn in single page backward evaluates 1 minus progress`() {
        val state = PageCurlState(spreadCount = 3, isDualPage = false)
        state.isForward = false

        // For single-page backward, progress decreases from 1 (rest) to 0 (done).
        // turnAmount = 1 - progress.
        // progress = 0.55 -> turnAmount = 0.45 >= 0.40 -> completes if velocity >= 0
        assertTrue(state.shouldCompleteTurn(progress = 0.55f, velocityX = 10f))
        // progress = 0.55 with negative release velocity cancels
        assertFalse(state.shouldCompleteTurn(progress = 0.55f, velocityX = -10f))

        // progress = 0.75 -> turnAmount = 0.25 < 0.40 -> cancels without fling
        assertFalse(state.shouldCompleteTurn(progress = 0.75f, velocityX = 100f))
        // progress = 0.75 with rightward fling velocity (> 600f) -> completes
        assertTrue(state.shouldCompleteTurn(progress = 0.75f, velocityX = 700f))

        // progress = 0.10 -> turnAmount = 0.90 >= 0.40 -> completes with 0 velocity
        assertTrue(state.shouldCompleteTurn(progress = 0.10f, velocityX = 0f))
    }

    @Test
    fun `H1 single page 60 percent drags complete in both directions at 250 500 and 1400 ms for LTR and RTL`() {
        val pageW = 1000f
        val pageH = 1600f
        val dragDist = 600f // 60% of screen width (typical swipe)
        for (isRtl in listOf(false, true)) {
            for (dragSign in listOf(-1f, 1f)) {
                for (durationMs in listOf(250, 500, 1400)) {
                    val state = PageCurlState(spreadCount = 6, isDualPage = false)
                    val steps = 10
                    val stepX = (dragDist * dragSign) / steps
                    val started = state.onDragStarted(
                        downPos = Offset(if (dragSign < 0f) 800f else 200f, 800f),
                        dragDelta = Offset(stepX, 0f),
                        currentSpreadIndex = 3,
                        totalHeight = pageH,
                        leafWidth = pageW,
                        isRtl = isRtl,
                    )
                    assertTrue("Drag should start (isRtl=$isRtl sign=$dragSign dur=$durationMs)", started)
                    repeat(steps - 1) {
                        state.onDragDelta(Offset(stepX, 0f), leafWidth = pageW, totalHeight = pageH)
                    }
                    val curl = CurlGeometry.compute(
                        pageSize = androidx.compose.ui.geometry.Size(pageW, pageH),
                        corner = state.activeCorner,
                        touch = state.touchPos,
                    )
                    val velocityX = (dragDist * dragSign) / (durationMs / 1000f)
                    assertTrue(
                        "60% screen drag must complete turn (isRtl=$isRtl sign=$dragSign dur=${durationMs}ms progress=${curl.progress} vel=$velocityX)",
                        state.shouldCompleteTurn(curl.progress, velocityX),
                    )
                }
            }
        }
    }
}
