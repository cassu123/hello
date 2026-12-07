package org.hello.reader.feature.reader

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import org.hello.reader.core.model.PageTurnAnimation
import org.hello.reader.core.model.ReadingLayoutMode
import org.hello.reader.core.model.TwoPageViewMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Verifies the [ReaderCanvas] side of keeping a browsed spread when narration turns off:
 * re-anchoring to the visible element keeps the spread unchanged (whereas anchoring back to
 * the narration highlight pulls the page back). The [ReaderViewModel] state and checkpoint side
 * is covered by unit tests in `ReaderViewModelTest`.
 */
@RunWith(AndroidJUnit4::class)
class NarrationOffKeepPageDeviceTest {

    @OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>(StandardTestDispatcher())

    private val gestures = object : ReaderTextGestures {
        override fun onTap(positionInWindow: Offset) = Unit
        override fun onDoubleTap(sentence: ReaderSentenceItem) = Unit
        override fun onSelectionStart(sentence: ReaderSentenceItem, offset: Int) = Unit
        override fun onSelectionExtend(sentence: ReaderSentenceItem, offset: Int) = Unit
        override fun onSelectionEnd(sentence: ReaderSentenceItem, anchorInWindow: Rect) = Unit
    }

    @Test
    fun pagedCanvasStaysOnBrowsedSpreadWhenNarrationTurnsOff() {
        val sentences = (1..4).map { i ->
            ReaderSentenceItem(
                elementId = "chapter$i",
                textHref = "$i.xhtml",
                text = "Chapter $i opens here.",
                clipBeginMs = (i - 1) * 10_000L,
                clipEndMs = i * 10_000L,
                isChapterStart = true,
            )
        }
        val requests = MutableSharedFlow<ReaderScrollTarget>(extraBufferCapacity = 1)
        var currentPage by mutableIntStateOf(-1)
        var totalPages by mutableIntStateOf(0)
        var isFollowing by mutableStateOf(true)
        var activeElementId by mutableStateOf<String?>("chapter1")
        var anchorElementId by mutableStateOf<String?>("chapter1")
        var lastVisible by mutableStateOf<String?>(null)

        rule.setContent {
            Box(Modifier.size(360.dp, 420.dp).testTag("paged_canvas")) {
                ReaderCanvas(
                    sentences = sentences,
                    layoutMode = ReadingLayoutMode.PAGED,
                    style = TextStyle(fontSize = 20.sp, color = Color.Black),
                    paragraphSpacingPx = 12f,
                    horizontalMarginPx = 48f,
                    activeElementId = activeElementId,
                    initialAnchorElementId = anchorElementId,
                    activeColor = Color.Yellow,
                    decorations = ParagraphDecorations(emptyMap(), emptySet(), null, Color.Blue),
                    gestures = gestures,
                    scrollRequests = requests,
                    onVisibleElementChanged = {},
                    onReadingPositionChanged = { lastVisible = it },
                    onPageChanged = { page, count ->
                        currentPage = page
                        totalPages = count
                    },
                    pageTurnAnimation = PageTurnAnimation.SLIDE,
                    twoPageViewMode = TwoPageViewMode.OFF,
                    backgroundColor = Color.White,
                    isFollowingNarration = isFollowing,
                    onFollowingNarrationChanged = { isFollowing = it },
                )
            }
        }

        rule.waitUntil(20_000) { totalPages == 4 && currentPage == 0 }
        assertNull(lastVisible)

        // User pages ahead 2 spreads while paused narration remains at chapter1.
        rule.onNodeWithTag("paged_canvas").performTouchInput { swipeLeft() }
        rule.waitUntil(20_000) { currentPage == 1 && lastVisible == "chapter2" }
        rule.onNodeWithTag("paged_canvas").performTouchInput { swipeLeft() }
        rule.waitUntil(20_000) { currentPage == 2 && lastVisible == "chapter3" }
        assertFalse(isFollowing)

        // Turning narration off preserves the visible element as the anchor rather than jumping back to chapter1.
        rule.runOnUiThread {
            activeElementId = null
            anchorElementId = lastVisible
        }
        rule.waitForIdle()
        assertEquals(2, currentPage)
        assertEquals("chapter3", lastVisible)

        // Negative control: setting the anchor back to the highlight pulls the page back to spread 0.
        rule.runOnUiThread {
            anchorElementId = "chapter1"
        }
        rule.waitUntil(20_000) { currentPage == 0 }
        assertEquals(0, currentPage)
    }
}
