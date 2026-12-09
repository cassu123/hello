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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.DpSize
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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Verifies that [ReaderCanvas] preserves a browsed location and can return to narration in
 * paged and scrolling layouts. `ReaderViewModelTest` covers state and checkpoint handling.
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
                text = if (i == 4) "This chapter makes pagination depend on the viewport. ".repeat(150) else "Chapter $i opens here.",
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
        var viewportSize by mutableStateOf(DpSize(360.dp, 420.dp))
        var jumpOfferedBeforeRestore by mutableStateOf(false)

        rule.setContent {
            Box(Modifier.size(viewportSize).testTag("paged_canvas")) {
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
                    onNarrationVisibilityChanged = { visibility ->
                        if (currentPage == -1 && shouldShowJumpToAudio(true, visibility, showDuringAutoScroll = true)) {
                            jumpOfferedBeforeRestore = true
                        }
                    },
                    isFollowingNarration = isFollowing,
                    onFollowingNarrationChanged = { isFollowing = it },
                )
            }
        }

        rule.waitUntil(20_000) { totalPages > 4 && currentPage == 0 }
        assertNull(lastVisible)
        assertFalse(jumpOfferedBeforeRestore)

        // A wider rotated viewport and a narrower folded viewport both restore the first page.
        for (size in listOf(DpSize(520.dp, 280.dp), DpSize(230.dp, 530.dp))) {
            rule.runOnUiThread {
                currentPage = -1
                jumpOfferedBeforeRestore = false
                viewportSize = size
            }
            rule.waitUntil(20_000) { totalPages > 4 && currentPage == 0 }
            assertFalse(jumpOfferedBeforeRestore)
        }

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

    @Test
    fun unresolvedNarrationRecoversAndJumpReachesTheEndOfASplitSentence() {
        val sentences = listOf(
            ReaderSentenceItem(
                elementId = "long",
                textHref = "chapter.xhtml",
                text = "The narration continues across the page. ".repeat(85),
                clipBeginMs = 0L,
                clipEndMs = 10_000L,
            ),
        )
        val requests = MutableSharedFlow<ReaderScrollTarget>(extraBufferCapacity = 1)
        var narrationTarget by mutableStateOf(NarrationTarget("unmapped", 1f))
        var visibility by mutableStateOf<NarrationVisibility?>(null)
        var isFollowing by mutableStateOf(true)
        var currentPage by mutableIntStateOf(-1)
        var totalPages by mutableIntStateOf(0)

        rule.setContent {
            ReaderCanvas(
                sentences = sentences,
                layoutMode = ReadingLayoutMode.PAGED,
                style = TextStyle(fontSize = 20.sp, color = Color.Black),
                paragraphSpacingPx = 12f,
                horizontalMarginPx = 48f,
                activeElementId = null,
                narrationTarget = narrationTarget,
                initialAnchorElementId = "long",
                activeColor = Color.Yellow,
                decorations = ParagraphDecorations(emptyMap(), emptySet(), null, Color.Blue),
                gestures = gestures,
                scrollRequests = requests,
                modifier = Modifier.size(360.dp, 420.dp),
                onVisibleElementChanged = {},
                onPageChanged = { page, count ->
                    currentPage = page
                    totalPages = count
                },
                pageTurnAnimation = PageTurnAnimation.SLIDE,
                twoPageViewMode = TwoPageViewMode.OFF,
                backgroundColor = Color.White,
                onNarrationVisibilityChanged = { visibility = it },
                isFollowingNarration = isFollowing,
                onFollowingNarrationChanged = { isFollowing = it },
            )
        }

        rule.waitUntil(20_000) {
            currentPage == 0 && totalPages > 1 && visibility == NarrationVisibility.UNRESOLVED
        }
        assertFalse(shouldShowJumpToAudio(true, requireNotNull(visibility), showDuringAutoScroll = true))
        rule.runOnUiThread {
            isFollowing = false
            narrationTarget = NarrationTarget("long", 1f)
        }
        rule.waitUntil(20_000) { visibility == NarrationVisibility.OFF_SCREEN }
        assertEquals(0, currentPage)
        assertTrue(shouldShowJumpToAudio(true, requireNotNull(visibility), showDuringAutoScroll = false))
        rule.runOnUiThread {
            // Keep the auto-follow mover out of this assertion so it cannot mask a bad jump.
            requests.tryEmit(ReaderScrollTarget("long", pauseAutoFollow = true, narrationProgress = 1f))
        }
        rule.waitUntil(20_000) {
            currentPage == totalPages - 1 && visibility == NarrationVisibility.VISIBLE
        }
    }

    @Test
    fun scrollingAwayDetachesNarrationAndJumpReturnsToIt() {
        val sentences = (0..29).map { index ->
            ReaderSentenceItem(
                elementId = "paragraph$index",
                textHref = "chapter.xhtml",
                text = "Paragraph $index stays visible as the reader moves through this chapter. ".repeat(4),
                clipBeginMs = index * 10_000L,
                clipEndMs = (index + 1) * 10_000L,
            )
        }
        val target = NarrationTarget("paragraph0", 0.5f)
        val requests = MutableSharedFlow<ReaderScrollTarget>(extraBufferCapacity = 1)
        var isFollowing by mutableStateOf(true)
        var visibility by mutableStateOf(NarrationVisibility.UNRESOLVED)

        rule.setContent {
            ReaderCanvas(
                sentences = sentences,
                layoutMode = ReadingLayoutMode.CONTINUOUS_SCROLL,
                style = TextStyle(fontSize = 20.sp, color = Color.Black),
                paragraphSpacingPx = 12f,
                horizontalMarginPx = with(LocalDensity.current) { 8.dp.toPx() },
                activeElementId = target.elementId,
                narrationTarget = target,
                activeColor = Color.Yellow,
                decorations = ParagraphDecorations(emptyMap(), emptySet(), null, Color.Blue),
                gestures = gestures,
                scrollRequests = requests,
                modifier = Modifier.size(360.dp, 420.dp).testTag("scroll_canvas"),
                onVisibleElementChanged = {},
                backgroundColor = Color.White,
                onNarrationVisibilityChanged = { visibility = it },
                isFollowingNarration = isFollowing,
                onFollowingNarrationChanged = { isFollowing = it },
            )
        }

        rule.waitUntil(20_000) { visibility == NarrationVisibility.VISIBLE }
        rule.onNodeWithTag("scroll_canvas").performTouchInput { swipeUp() }
        rule.waitUntil(20_000) { !isFollowing && visibility == NarrationVisibility.OFF_SCREEN }
        assertTrue(shouldShowJumpToAudio(true, visibility, showDuringAutoScroll = false))
        rule.runOnUiThread {
            assertTrue(requests.tryEmit(ReaderScrollTarget(target.elementId, narrationProgress = target.progress)))
        }
        rule.waitUntil(20_000) { isFollowing && visibility == NarrationVisibility.VISIBLE }
        assertFalse(shouldShowJumpToAudio(true, visibility, showDuringAutoScroll = false))
    }
}
