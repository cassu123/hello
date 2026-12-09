package org.hello.reader.feature.reader

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.hello.reader.core.model.Book
import org.hello.reader.core.model.BookMediaType
import org.hello.reader.ui.theme.HelloTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AudioProgressBarDeviceTest {

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun audioScreenBarShowsBookProgressWithoutSwapperToggle() {
        val book = Book(
            id = "b_audio_test",
            serverId = "s1",
            title = "The Long Journey",
            authors = listOf("A. Narrator"),
            mediaType = BookMediaType.AUDIO_ONLY,
        )

        rule.setContent {
            HelloTheme {
                Surface(Modifier.fillMaxSize()) {
                    val controls = AudioControls(
                        isPlaying = false,
                        positionMs = 2_400_000L, // 40m into book
                        durationMs = 7_200_000L, // 2h total
                        speed = 1.0f,
                        sleepRemainingMs = null,
                        skipBackSeconds = 15,
                        skipForwardSeconds = 30,
                        onTogglePlayPause = {},
                        onSeekTo = {},
                        onSkipBy = {},
                        onSpeedChange = {},
                        onStartSleepTimer = {},
                        onCancelSleepTimer = {},
                        chapterTicks = listOf(0.25f, 0.50f, 0.75f),
                        chapterRemainingMs = 900_000L,
                        onPreviousChapter = {},
                        onNextChapter = {},
                        onOpenChapters = {},
                    )
                    NowPlayingContent(
                        book = book,
                        chapterIndex = 1,
                        chapterTitle = "Chapter 2: Crossing",
                        controls = controls,
                    )
                }
            }
        }

        rule.waitForIdle()
        rule.onNodeWithText("40:00").assertExists()
        rule.onNodeWithText("−1:20:00").assertExists()
        rule.onNodeWithText("15m left in chapter").assertExists()
        rule.onNode(hasText("15m left in chapter") and hasClickAction()).assertDoesNotExist()
    }

    @Test
    fun narrowWidthLongTimestampsDoNotClipRemainingTime() {
        val book = Book(
            id = "b_narrow_test",
            serverId = "s1",
            title = "Very Long Epic",
            authors = listOf("A. Narrator"),
            mediaType = BookMediaType.AUDIO_ONLY,
        )

        rule.setContent {
            HelloTheme {
                Surface(Modifier.width(360.dp).fillMaxHeight()) {
                    val controls = AudioControls(
                        isPlaying = false,
                        positionMs = 37_425_000L, // 10:23:45
                        durationMs = 82_721_000L, // 22:58:41 -> -12:34:56 left
                        speed = 1.0f,
                        sleepRemainingMs = null,
                        skipBackSeconds = 15,
                        skipForwardSeconds = 30,
                        onTogglePlayPause = {},
                        onSeekTo = {},
                        onSkipBy = {},
                        onSpeedChange = {},
                        onStartSleepTimer = {},
                        onCancelSleepTimer = {},
                        chapterTicks = listOf(0.36f, 0.90f),
                        chapterRemainingMs = 37_380_000L, // 10h 23m
                        onPreviousChapter = {},
                        onNextChapter = {},
                        onOpenChapters = {},
                    )
                    NowPlayingContent(
                        book = book,
                        chapterIndex = 1,
                        chapterTitle = "Chapter 2",
                        controls = controls,
                    )
                }
            }
        }

        rule.waitForIdle()
        val elapsedNode = rule.onNodeWithText("10:23:45").assertIsDisplayed()
        val centerNode = rule.onNodeWithText("10h 23m left in chapter").assertIsDisplayed()
        val remainingNode = rule.onNodeWithText("−12:34:56").assertIsDisplayed()

        val rootBounds = rule.onRoot().fetchSemanticsNode().boundsInRoot
        val elapsedBounds = elapsedNode.fetchSemanticsNode().boundsInRoot
        val centerBounds = centerNode.fetchSemanticsNode().boundsInRoot
        val remainingBounds = remainingNode.fetchSemanticsNode().boundsInRoot

        assertTrue("Elapsed overlaps chapter label", elapsedBounds.right < centerBounds.left)
        assertTrue("Chapter label overlaps remaining", centerBounds.right < remainingBounds.left)
        assertTrue("Remaining timestamp clipped past container edge", remainingBounds.right <= rootBounds.right + 1f)
        assertEquals("Timestamp heights must match (no multi-line wrap)", elapsedBounds.height, remainingBounds.height, 1f)
    }
}
