package org.hello.reader.feature.reader

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.hello.reader.R
import org.hello.reader.core.model.AudioProgressScope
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
    fun audioScreenBarTogglesBetweenBookAndChapterTimes() {
        var scope by mutableStateOf(AudioProgressScope.BOOK)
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
                        chapterStartMs = 1_800_000L, // 30m
                        chapterEndMs = 3_300_000L, // 55m (25m chapter -> 10m in, 15m left)
                        audioProgressScope = scope,
                        onSelectAudioProgressScope = { scope = it },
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

        // Tap Chapter pill to switch to CHAPTER scope
        rule.onNodeWithText(rule.activity.getString(R.string.audio_scope_chapter)).performClick()
        rule.waitForIdle()
        assertEquals(AudioProgressScope.CHAPTER, scope)

        rule.onNodeWithText("10:00").assertExists()
        rule.onNodeWithText("−15:00").assertExists()
        rule.onNodeWithText("1h 20m left in book").assertExists()

        // Tap Whole book pill to switch back to BOOK scope
        rule.onNodeWithText(rule.activity.getString(R.string.audio_scope_book)).performClick()
        rule.waitForIdle()
        assertEquals(AudioProgressScope.BOOK, scope)
    }

    @Test
    fun narrowWidthLongTimestampsDoNotClipRemainingTime() {
        var scope by mutableStateOf(AudioProgressScope.BOOK)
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
                        chapterStartMs = 30_000_000L,
                        chapterEndMs = 74_805_000L,
                        audioProgressScope = scope,
                        onSelectAudioProgressScope = { scope = it },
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

        rule.onNodeWithText(rule.activity.getString(R.string.audio_scope_chapter)).performClick()
        rule.waitForIdle()
        assertEquals(AudioProgressScope.CHAPTER, scope)
    }

    @Test
    fun readerMiniPlayerCardIgnoresTapSeeksAndTogglesScope() {
        var scope by mutableStateOf(AudioProgressScope.BOOK)
        val seeks = mutableListOf<Long>()
        val book = Book(
            id = "b_mini_test",
            serverId = "s1",
            title = "Readaloud Epic",
            authors = listOf("Author"),
            mediaType = BookMediaType.READALOUD,
        )
        val status = ReaderStatus(
            chapter = "Chapter 2: Crossing",
            progress = 0.33f,
            label = "Page 12 of 40",
            isHidden = false,
        )

        rule.setContent {
            HelloTheme {
                Surface(Modifier.width(360.dp)) {
                    val controls = AudioControls(
                        isPlaying = false,
                        positionMs = 2_400_000L,
                        durationMs = 7_200_000L,
                        speed = 1.0f,
                        sleepRemainingMs = null,
                        skipBackSeconds = 15,
                        skipForwardSeconds = 30,
                        onTogglePlayPause = {},
                        onSeekTo = { seeks += it },
                        onSkipBy = {},
                        onSpeedChange = {},
                        onStartSleepTimer = {},
                        onCancelSleepTimer = {},
                        chapterTicks = listOf(0.25f, 0.50f, 0.75f),
                        chapterRemainingMs = 900_000L,
                        chapterStartMs = 1_800_000L,
                        chapterEndMs = 3_300_000L,
                        audioProgressScope = scope,
                        onSelectAudioProgressScope = { scope = it },
                    )
                    ReaderMiniPlayerCard(
                        book = book,
                        status = status,
                        onCycleProgress = {},
                        audio = controls,
                        onOpenAudioOnlyView = {},
                    )
                }
            }
        }

        rule.waitForIdle()
        val scrubber = rule.onNodeWithContentDescription(rule.activity.getString(R.string.playback_position))
        val bounds = scrubber.fetchSemanticsNode().boundsInRoot
        // Single taps at far ends of the bar must not seek
        scrubber.performTouchInput {
            click(Offset(bounds.width * 0.1f, bounds.height / 2f))
            click(Offset(bounds.width * 0.9f, bounds.height / 2f))
        }
        rule.waitForIdle()
        assertTrue("Single taps on scrubber must not seek, got $seeks", seeks.isEmpty())

        // Dragging on the bar does seek
        scrubber.performTouchInput { swipeRight() }
        rule.waitForIdle()
        assertTrue("Horizontal drag on scrubber should seek", seeks.isNotEmpty())

        // Scope toggle switches between Whole book and Chapter
        rule.onNodeWithText(rule.activity.getString(R.string.audio_scope_chapter)).performClick()
        rule.waitForIdle()
        assertEquals(AudioProgressScope.CHAPTER, scope)
        rule.onNodeWithText("10:00").assertExists()
        rule.onNodeWithText("−15:00").assertExists()
    }
}
