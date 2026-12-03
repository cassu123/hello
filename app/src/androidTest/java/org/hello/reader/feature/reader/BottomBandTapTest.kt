package org.hello.reader.feature.reader

import androidx.activity.ComponentActivity
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The footer takes taps only; everything else in that band still belongs to the page. */
@RunWith(AndroidJUnit4::class)
class BottomBandTapTest {

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private var bandTaps = 0
    private var pageTaps = 0
    private var pageLongPresses = 0
    private var pageDrags = 0
    private var enabled by mutableStateOf(true)

    private fun showPage() {
        rule.setContent {
            Box(Modifier.fillMaxSize().testTag("root").bottomBandTap(enabled, 80.dp) { bandTaps++ }) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) { detectTapGestures(onLongPress = { pageLongPresses++ }, onTap = { pageTaps++ }) }
                        .pointerInput(Unit) { detectHorizontalDragGestures { _, _ -> pageDrags++ } },
                )
            }
        }
    }

    private fun tapAtBottom() {
        rule.onNodeWithTag("root").performTouchInput {
            down(Offset(centerX, bottom - 20f))
            up()
        }
        rule.waitForIdle()
    }

    @Test
    fun aTapInTheBandIsTakenFromThePage() {
        showPage()
        tapAtBottom()
        assertEquals(1, bandTaps)
        assertEquals(0, pageTaps)
    }

    @Test
    fun aTapAboveTheBandReachesThePage() {
        showPage()
        rule.onNodeWithTag("root").performTouchInput {
            down(center)
            up()
        }
        rule.waitForIdle()
        assertEquals(0, bandTaps)
        assertEquals(1, pageTaps)
    }

    @Test
    fun aSwipeStartingInTheBandReachesThePage() {
        showPage()
        rule.onNodeWithTag("root").performTouchInput {
            swipe(Offset(right - 100f, bottom - 20f), Offset(left + 100f, bottom - 20f), durationMillis = 150)
        }
        rule.waitForIdle()
        assertEquals(0, bandTaps)
        assertTrue(pageDrags > 0)
    }

    @Test
    fun aLongPressInTheBandReachesThePage() {
        showPage()
        rule.onNodeWithTag("root").performTouchInput { longClick(Offset(centerX, bottom - 20f)) }
        rule.waitForIdle()
        assertEquals(0, bandTaps)
        assertEquals(1, pageLongPresses)
    }

    @Test
    fun whileDisabledTheTapReachesThePage() {
        enabled = false
        showPage()
        tapAtBottom()
        assertEquals(0, bandTaps)
        assertEquals(1, pageTaps)
    }
}
