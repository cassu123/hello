package org.hello.reader.feature.reader

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The guided-panel camera on a real Compose layout.
 *
 * Regression: the curl flipper (and reused pager pages) hand the same ReaderImageBlock a different
 * page's ComicZoomState without a size change, so a size-change callback alone never told the new
 * state the viewport, and every page zoomed 2x into its centre.
 */
@RunWith(AndroidJUnit4::class)
class ComicCameraDeviceTest {

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val noGestures = object : ReaderTextGestures {
        override fun onTap(positionInWindow: Offset) = Unit
        override fun onDoubleTap(sentence: ReaderSentenceItem) = Unit
        override fun onSelectionStart(sentence: ReaderSentenceItem, offset: Int) = Unit
        override fun onSelectionExtend(sentence: ReaderSentenceItem, offset: Int) = Unit
        override fun onSelectionEnd(sentence: ReaderSentenceItem, anchorInWindow: Rect) = Unit
    }

    /** A 600x900 page: black gutters, a full-width top panel and two panels below it. */
    private fun comicPage(name: String): File {
        val file = File(rule.activity.cacheDir, name)
        val bmp = Bitmap.createBitmap(600, 900, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.BLACK)
        val paint = Paint()
        paint.color = Color.rgb(60, 110, 200); c.drawRect(20f, 20f, 580f, 430f, paint)
        paint.color = Color.rgb(200, 150, 60); c.drawRect(20f, 460f, 290f, 880f, paint)
        paint.color = Color.rgb(90, 180, 90); c.drawRect(310f, 460f, 580f, 880f, paint)
        file.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return file
    }

    private fun sentence(file: File) = ReaderSentenceItem(
        elementId = "img",
        textHref = "page.xhtml",
        text = "",
        clipBeginMs = 0,
        clipEndMs = 0,
        imagePath = file.absolutePath,
        imageWidth = 600,
        imageHeight = 900,
        isFullPageImage = true,
    )

    @Test
    fun aDifferentZoomStateForTheSameBlockStillGetsTheViewportAndFramesItsFirstPanel() {
        val page = comicPage("camera_page.png")
        val first = ComicZoomState()
        val second = ComicZoomState()
        var current by mutableStateOf(first)

        rule.setContent {
            Box(Modifier.size(360.dp, 640.dp)) {
                ReaderImageBlock(
                    sentence = sentence(page),
                    isFullPage = true,
                    isEInk = true, // snap, no animation
                    isColorEInk = false,
                    isDarkPage = true,
                    zoomState = current,
                    isRtl = false,
                    pageGestures = noGestures,
                    isGuidedMode = true,
                )
            }
        }
        rule.waitUntil(10_000) { first.detectedPanels.size == 3 && first.viewportWidth > 0f }

        // Turn the page the way the curl flipper does: same block, same size, another page's state.
        rule.runOnIdle { current = second }
        rule.waitUntil(10_000) { second.detectedPanels.size == 3 }
        rule.waitForIdle()

        assertTrue("new state must learn the viewport", second.viewportWidth > 0f && second.viewportHeight > 0f)
        assertTrue("new state must learn the image size", second.imageIntrinsicWidth > 0f)
        assertEquals(0, second.activePanelIndex)

        // Panel 2 is the bottom-left one: the camera must move right and up to it, not sit on the centre.
        rule.runOnIdle { second.focusPanel(1) }
        rule.waitForIdle()
        assertTrue("zoomed in on the panel, got ${second.scale}", second.scale > 1.5f)
        assertTrue("camera moves right to the left panel, got offsetX=${second.offsetX}", second.offsetX > 0f)
        assertTrue("camera moves up to the bottom row, got offsetY=${second.offsetY}", second.offsetY < 0f)
    }
}
