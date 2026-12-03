package org.hello.reader.feature.reader

import android.graphics.Bitmap
import android.graphics.Color as AColor
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Density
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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.roundToInt

/** Device verification for H1 (RTL manga tap/swipe directions) and H4 (small ornament intrinsic height). */
@RunWith(AndroidJUnit4::class)
class ReaderRtlAndOrnamentDeviceTest {

    @OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>(StandardTestDispatcher())

    private fun renderItems(
        items: List<ReaderSentenceItem>,
        dir: String = "ltr",
        animation: PageTurnAnimation = PageTurnAnimation.NONE,
        widthDp: Int = 360,
        heightDp: Int = 600,
        onPage: (Int) -> Unit = {},
    ) {
        rule.setContent {
            Box(Modifier.size(widthDp.dp, heightDp.dp).testTag("root")) {
                ReaderCanvas(
                    sentences = items,
                    layoutMode = ReadingLayoutMode.PAGED,
                    style = TextStyle(fontSize = 18.sp, lineHeight = 27.sp, color = Color.Black),
                    paragraphSpacingPx = 24f,
                    horizontalMarginPx = 60f,
                    activeElementId = null,
                    activeColor = Color.Yellow,
                    decorations = ParagraphDecorations(emptyMap(), emptySet(), null, Color.Blue),
                    gestures = object : ReaderTextGestures {
                        override fun onTap(positionInWindow: Offset) {}
                        override fun onDoubleTap(sentence: ReaderSentenceItem) {}
                        override fun onSelectionStart(sentence: ReaderSentenceItem, offset: Int) {}
                        override fun onSelectionExtend(sentence: ReaderSentenceItem, offset: Int) {}
                        override fun onSelectionEnd(sentence: ReaderSentenceItem, anchorInWindow: Rect) {}
                    },
                    scrollRequests = MutableSharedFlow(),
                    onVisibleElementChanged = {},
                    onPageChanged = { p, _ -> onPage(p) },
                    pageTurnAnimation = animation,
                    twoPageViewMode = TwoPageViewMode.OFF,
                    backgroundColor = Color.White,
                    pageProgressionDirection = dir,
                )
            }
        }
        rule.waitUntil(20_000) {
            rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), true)
                .fetchSemanticsNodes(false).isNotEmpty() ||
                rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentDescription), true)
                    .fetchSemanticsNodes(false).isNotEmpty()
        }
        rule.waitForIdle()
    }

    private fun para(i: Int) = ReaderSentenceItem(
        elementId = "p$i",
        textHref = "one",
        text = "Paragraph $i. " + "quiet water moved under the stones ".repeat(3),
        clipBeginMs = 0L,
        clipEndMs = 0L,
    )

    @Test
    fun rtlMangaTapsAndSwipesTurnLeftToAdvanceAndRightToGoBack() {
        var page = 0
        renderItems((1..30).map(::para), dir = "rtl", animation = PageTurnAnimation.NONE) { page = it }
        assertEquals(0, page)

        // H1: right edge goes backward in RTL, so tapping right edge on page 0 stays on 0
        rule.onNodeWithTag("root").performTouchInput { down(Offset(right - 8f, centerY)); up() }
        rule.mainClock.advanceTimeBy(500)
        rule.waitForIdle()
        assertEquals("Right edge tap on RTL page 0 should stay on 0", 0, page)

        // Left edge goes forward in RTL -> page 1
        rule.onNodeWithTag("root").performTouchInput { down(Offset(left + 8f, centerY)); up() }
        rule.mainClock.advanceTimeBy(500)
        rule.waitForIdle()
        assertEquals("Left edge tap on RTL page 0 should advance to 1", 1, page)

        // Right edge goes back -> page 0
        rule.onNodeWithTag("root").performTouchInput { down(Offset(right - 8f, centerY)); up() }
        rule.mainClock.advanceTimeBy(500)
        rule.waitForIdle()
        assertEquals("Right edge tap on RTL page 1 should return to 0", 0, page)

        // Swipe right (left-to-right drag) advances forward in RTL -> page 1
        rule.onNodeWithTag("root").performTouchInput {
            down(Offset(left + 40f, centerY))
            moveTo(Offset(right - 40f, centerY))
            up()
        }
        rule.mainClock.advanceTimeBy(500)
        rule.waitForIdle()
        assertEquals("Swipe right on RTL page 0 should advance to 1", 1, page)
    }

    @Test
    fun rtlCurlModeTurnsLeftToAdvanceAndRightToGoBack() {
        var page = 0
        renderItems((1..30).map(::para), dir = "rtl", animation = PageTurnAnimation.CURL) { page = it }
        assertEquals(0, page)

        rule.onNodeWithTag("root").performTouchInput { down(Offset(right - 8f, centerY)); up() }
        rule.mainClock.advanceTimeBy(600)
        rule.waitForIdle()
        assertEquals("RTL curl right-edge tap on page 0 stays on 0", 0, page)

        rule.onNodeWithTag("root").performTouchInput { down(Offset(left + 8f, centerY)); up() }
        rule.mainClock.advanceTimeBy(600)
        rule.waitForIdle()
        assertEquals("RTL curl left-edge tap on page 0 advances to 1", 1, page)
    }

    @Test
    fun rtlDragsAt250_500_1400msTurnReliablyBothWaysAcrossAnimations() {
        val animations = listOf(
            PageTurnAnimation.CURL,
            PageTurnAnimation.SLIDE,
            PageTurnAnimation.COVER,
            PageTurnAnimation.NONE,
        )
        val durations = listOf(250L, 500L, 1400L)
        var activeAnim by mutableStateOf(PageTurnAnimation.CURL)
        var currentPage = 0
        val items = (1..40).map(::para)

        rule.setContent {
            val anim = activeAnim
            key(anim) {
                Box(Modifier.size(360.dp, 600.dp).testTag("drag_root")) {
                    ReaderCanvas(
                        sentences = items,
                        layoutMode = ReadingLayoutMode.PAGED,
                        style = TextStyle(fontSize = 18.sp, lineHeight = 27.sp, color = Color.Black),
                        paragraphSpacingPx = 24f,
                        horizontalMarginPx = 60f,
                        activeElementId = null,
                        activeColor = Color.Yellow,
                        decorations = ParagraphDecorations(emptyMap(), emptySet(), null, Color.Blue),
                        gestures = object : ReaderTextGestures {
                            override fun onTap(positionInWindow: Offset) {}
                            override fun onDoubleTap(sentence: ReaderSentenceItem) {}
                            override fun onSelectionStart(sentence: ReaderSentenceItem, offset: Int) {}
                            override fun onSelectionExtend(sentence: ReaderSentenceItem, offset: Int) {}
                            override fun onSelectionEnd(sentence: ReaderSentenceItem, anchorInWindow: Rect) {}
                        },
                        scrollRequests = MutableSharedFlow(),
                        onVisibleElementChanged = {},
                        onPageChanged = { p, _ -> currentPage = p },
                        pageTurnAnimation = anim,
                        twoPageViewMode = TwoPageViewMode.OFF,
                        backgroundColor = Color.White,
                        pageProgressionDirection = "rtl",
                    )
                }
            }
        }

        for (anim in animations) {
            currentPage = 0
            rule.runOnUiThread { activeAnim = anim }
            rule.waitUntil(20_000) {
                rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), true)
                    .fetchSemanticsNodes(false).isNotEmpty()
            }
            rule.waitForIdle()
            assertEquals("Initial page for $anim must be 0", 0, currentPage)

            for (dur in durations) {
                // RTL forward = left-to-right drag (60% of viewport width)
                val beforeFwd = currentPage
                rule.onNodeWithTag("drag_root").performTouchInput {
                    val startX = left + width * 0.20f
                    val endX = left + width * 0.80f
                    swipe(Offset(startX, centerY), Offset(endX, centerY), durationMillis = dur)
                }
                rule.mainClock.advanceTimeBy(800)
                rule.waitForIdle()
                assertEquals("RTL $anim forward swipe (${dur}ms) must advance", beforeFwd + 1, currentPage)

                // RTL backward = right-to-left drag (60% of viewport width)
                val beforeBack = currentPage
                rule.onNodeWithTag("drag_root").performTouchInput {
                    val startX = left + width * 0.80f
                    val endX = left + width * 0.20f
                    swipe(Offset(startX, centerY), Offset(endX, centerY), durationMillis = dur)
                }
                rule.mainClock.advanceTimeBy(800)
                rule.waitForIdle()
                assertEquals("RTL $anim backward swipe (${dur}ms) must go back", beforeBack - 1, currentPage)
            }
        }
    }

    @Test
    fun smallOrnamentRendersAtIntrinsicDpAcrossDensities() {
        val f = File(rule.activity.cacheDir, "h4_orn.png")
        Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888).also { it.eraseColor(AColor.RED) }
            .let { b -> f.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        val items = listOf(
            para(1),
            ReaderSentenceItem("img", "one", "", 0, 0, imagePath = f.path, imageWidth = 40, imageHeight = 40, imageAlt = "orn"),
            para(2),
        )
        var targetDensity by mutableStateOf(1f)
        rule.setContent {
            val d = targetDensity
            CompositionLocalProvider(LocalDensity provides Density(d, 1f)) {
                key(d) {
                    Box(Modifier.size(280.dp, 600.dp).testTag("orn_root")) {
                        ReaderCanvas(
                            sentences = items,
                            layoutMode = ReadingLayoutMode.PAGED,
                            style = TextStyle(fontSize = 16.sp, lineHeight = 24.sp, color = Color.Black),
                            paragraphSpacingPx = 16f,
                            horizontalMarginPx = 40f,
                            activeElementId = null,
                            activeColor = Color.Yellow,
                            decorations = ParagraphDecorations(emptyMap(), emptySet(), null, Color.Blue),
                            gestures = object : ReaderTextGestures {
                                override fun onTap(positionInWindow: Offset) {}
                                override fun onDoubleTap(sentence: ReaderSentenceItem) {}
                                override fun onSelectionStart(sentence: ReaderSentenceItem, offset: Int) {}
                                override fun onSelectionExtend(sentence: ReaderSentenceItem, offset: Int) {}
                                override fun onSelectionEnd(sentence: ReaderSentenceItem, anchorInWindow: Rect) {}
                            },
                            scrollRequests = MutableSharedFlow(),
                            onVisibleElementChanged = {},
                            onPageChanged = { _, _ -> },
                            pageTurnAnimation = PageTurnAnimation.NONE,
                            twoPageViewMode = TwoPageViewMode.OFF,
                            backgroundColor = Color.White,
                            pageProgressionDirection = "ltr",
                        )
                    }
                }
            }
        }

        for (d in listOf(1f, 3f)) {
            rule.runOnUiThread { targetDensity = d }
            rule.waitUntil(20_000) {
                rule.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("orn")), true)
                    .fetchSemanticsNodes().isNotEmpty()
            }
            rule.waitForIdle()
            val nodes = rule.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("orn")), true)
                .fetchSemanticsNodes()
            assertTrue("Expected ornament node at density $d", nodes.isNotEmpty())
            val expectedPx = (40 * d).roundToInt()
            assertEquals("40px ornament must render at 40dp (${expectedPx}px) at density=$d", expectedPx, nodes.first().size.height)
        }
    }
}
