package org.hello.reader.feature.reader

import android.graphics.Bitmap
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
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.TextLayoutResult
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

/**
 * B5 and B6: whatever is on a page fits on it. Every page is drawn and checked, at several text
 * sizes, system font scales, page sizes and both renderers (pager and page curl).
 */
@RunWith(AndroidJUnit4::class)
class PageOverflowTest {

    // Not the default unconfined dispatcher: after pagination's withContext(Default) that can resume
    // composition on the worker thread, which has no looper.
    @OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>(StandardTestDispatcher())

    private data class Setup(
        val textSp: Int,
        val fontScale: Float,
        val widthDp: Int,
        val heightDp: Int,
        val animation: PageTurnAnimation,
    )

    private val setups = listOf(
        Setup(18, 1.0f, 360, 600, PageTurnAnimation.NONE),
        Setup(18, 1.0f, 360, 600, PageTurnAnimation.CURL),
        Setup(14, 1.0f, 320, 420, PageTurnAnimation.NONE),
        Setup(16, 1.5f, 360, 640, PageTurnAnimation.NONE),
        Setup(27, 1.0f, 340, 620, PageTurnAnimation.NONE),
        Setup(21, 1.3f, 300, 560, PageTurnAnimation.CURL),
    )

    private val gestures = object : ReaderTextGestures {
        override fun onTap(positionInWindow: Offset) = Unit
        override fun onDoubleTap(sentence: ReaderSentenceItem) = Unit
        override fun onSelectionStart(sentence: ReaderSentenceItem, offset: Int) = Unit
        override fun onSelectionExtend(sentence: ReaderSentenceItem, offset: Int) = Unit
        override fun onSelectionEnd(sentence: ReaderSentenceItem, anchorInWindow: Rect) = Unit
    }

    private fun picture(): String {
        val file = File(rule.activity.cacheDir, "overflow.png")
        val bitmap = Bitmap.createBitmap(600, 800, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(android.graphics.Color.RED)
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return file.path
    }

    private fun footnotes() = (1..24).map { i ->
        ReaderSentenceItem(
            "p$i", "one", "Paragraph $i. " + "quiet water moved under the stones ".repeat(i % 5 + 1), 0, 0,
            footnoteText = "A note.".takeIf { i % 4 != 0 }, footnoteLabel = "$i",
        )
    }

    private fun picturesWithWords(): List<ReaderSentenceItem> {
        val path = picture()
        return (1..12).map { i ->
            val withImage = i % 2 == 1
            ReaderSentenceItem(
                "p$i", "one", "The fox ran home $i. " + "quiet water moved ".repeat(i % 4 + 1), 0, 0,
                imagePath = path.takeIf { withImage },
                imageWidth = 600, imageHeight = if (i % 3 == 0) 200 else 800,
                // What 1.7.0 marked picture-only, hiding the words.
                isFullPageImage = withImage,
                footnoteText = "A note.".takeIf { i % 3 == 1 },
            )
        }
    }

    private fun words(text: String) = text.filterNot { it.isWhitespace() }

    private fun checkEveryPage(sentences: List<ReaderSentenceItem>) {
        var setup by mutableStateOf(setups[0])
        var start by mutableStateOf<String?>(null)
        var pages by mutableStateOf(0)
        rule.setContent {
            val base = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(base.density, setup.fontScale)) {
                key(setup, start) {
                    Box(Modifier.size(setup.widthDp.dp, setup.heightDp.dp).testTag("page")) {
                        ReaderCanvas(
                            sentences = sentences,
                            layoutMode = ReadingLayoutMode.PAGED,
                            style = TextStyle(fontSize = setup.textSp.sp, lineHeight = (setup.textSp * 1.5f).sp, color = Color.Black),
                            paragraphSpacingPx = 24f,
                            horizontalMarginPx = 48f,
                            activeElementId = null,
                            activeColor = Color.Yellow,
                            decorations = ParagraphDecorations(emptyMap(), emptySet(), null, Color.Blue),
                            gestures = gestures,
                            scrollRequests = MutableSharedFlow(),
                            onVisibleElementChanged = {},
                            onPageChanged = { _, count -> pages = count },
                            initialAnchorElementId = start,
                            pageTurnAnimation = setup.animation,
                            twoPageViewMode = TwoPageViewMode.OFF,
                            backgroundColor = Color.White,
                        )
                    }
                }
            }
        }

        val problems = mutableListOf<String>()
        for (s in setups) {
            for (sentence in sentences) {
                rule.runOnUiThread {
                    pages = 0
                    setup = s
                    start = sentence.elementId
                }
                rule.waitUntil(20_000) { pages > 0 }
                rule.waitForIdle()

                val page = rule.onNodeWithTag("page").fetchSemanticsNode()
                val left = page.positionInRoot.x
                val bottom = page.positionInRoot.y + page.size.height
                val nodes = rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true)
                    .fetchSemanticsNodes()
                    // The neighboring pages are composed off to the sides, or layered under the curl.
                    .filter { it.positionInRoot.x >= left - 1 && it.positionInRoot.x < left + page.size.width }
                var found = false
                for (node in nodes) {
                    val text = node.config.getOrNull(SemanticsProperties.Text)?.joinToString().orEmpty()
                    if (sentence.text.startsWith(text.take(12)) && text.isNotBlank()) found = true
                    val results = mutableListOf<TextLayoutResult>()
                    rule.runOnUiThread { node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(results) }
                    val layout = results.firstOrNull() ?: continue
                    val height = layout.multiParagraph.height
                    if (height > node.size.height + 1f) problems += "$s cut: '${text.take(24)}'"
                    if (node.positionInRoot.y + height > bottom + 1f) problems += "$s off the page: '${text.take(24)}'"
                }
                if (!found) problems += "$s words never shown: '${words(sentence.text).take(24)}'"
            }
        }
        assertEquals(emptyList<String>(), problems.distinct().take(12))
        assertTrue(pages > 0)
    }

    @Test
    fun paragraphsWithFootnoteButtonsFitThePage() = checkEveryPage(footnotes())

    @Test
    fun paragraphsWithPicturesShowTheirWordsAndFitThePage() = checkEveryPage(picturesWithWords())

    @Test
    fun pagedRestoreReportsOnlyTheRestoredSpreadAndSavesTheNextTurn() = checkRestore(ReadingLayoutMode.PAGED)

    @Test
    fun scrollRestoreReportsOnlyTheRestoredParagraphAndSavesTheNextTurn() = checkRestore(ReadingLayoutMode.CONTINUOUS_SCROLL)

    private fun checkRestore(layoutMode: ReadingLayoutMode) {
        val sentences = (1..4).map { i ->
            ReaderSentenceItem("chapter$i", "$i.xhtml", "Chapter $i", 0, 0, isChapterStart = true)
        } + footnotes()
        val requests = MutableSharedFlow<ReaderScrollTarget>(extraBufferCapacity = 1)
        val visible = mutableListOf<String?>()
        val changed = mutableListOf<String?>()
        rule.setContent {
            Box(Modifier.size(360.dp, 420.dp)) {
                ReaderCanvas(
                    sentences = sentences,
                    layoutMode = layoutMode,
                    style = TextStyle(fontSize = 20.sp, color = Color.Black),
                    paragraphSpacingPx = 12f,
                    horizontalMarginPx = 48f,
                    activeElementId = null,
                    activeColor = Color.Yellow,
                    decorations = ParagraphDecorations(emptyMap(), emptySet(), null, Color.Blue),
                    gestures = gestures,
                    scrollRequests = requests,
                    onVisibleElementChanged = { visible += it },
                    onReadingPositionChanged = { changed += it },
                    initialAnchorElementId = "chapter3",
                    pageTurnAnimation = PageTurnAnimation.NONE,
                    twoPageViewMode = TwoPageViewMode.OFF,
                    backgroundColor = Color.White,
                )
            }
        }
        rule.waitUntil(20_000) { visible.isNotEmpty() }
        rule.runOnIdle {
            assertEquals(listOf("chapter3"), visible)
            assertTrue(changed.isEmpty())
            assertTrue(requests.tryEmit(ReaderScrollTarget("chapter2", pauseAutoFollow = true)))
        }
        rule.waitUntil(20_000) { changed.lastOrNull() == "chapter2" }
    }
}
