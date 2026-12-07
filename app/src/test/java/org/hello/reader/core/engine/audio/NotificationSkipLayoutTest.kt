package org.hello.reader.core.engine.audio

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import org.hello.reader.core.engine.audio.NotificationSkipLayout.ButtonSpec
import org.hello.reader.core.engine.audio.NotificationSkipLayout.Kind
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(UnstableApi::class)
class NotificationSkipLayoutTest {

    @Test
    fun defaultReaderLengths_putSecondsSkipsBesidePlayAndChaptersInOverflow() {
        // ReaderSettings defaults: back 15 s, forward 30 s.
        assertEquals(
            listOf(
                ButtonSpec(Kind.SKIP_BACK, CommandButton.SLOT_BACK, CommandButton.ICON_SKIP_BACK_15, 15),
                ButtonSpec(Kind.SKIP_FORWARD, CommandButton.SLOT_FORWARD, CommandButton.ICON_SKIP_FORWARD_30, 30),
                ButtonSpec(Kind.PREVIOUS_CHAPTER, CommandButton.SLOT_OVERFLOW, CommandButton.ICON_PREVIOUS, null),
                ButtonSpec(Kind.NEXT_CHAPTER, CommandButton.SLOT_OVERFLOW, CommandButton.ICON_NEXT, null),
            ),
            NotificationSkipLayout.specs(backSeconds = 15, forwardSeconds = 30),
        )
    }

    @Test
    fun noChapterButtonEverTakesTheBackOrForwardSlot() {
        for (back in listOf(1, 5, 10, 15, 20, 30, 45, 120, 500)) {
            for (forward in listOf(1, 5, 10, 15, 30, 60, 500)) {
                val specs = NotificationSkipLayout.specs(back, forward)
                assertEquals(listOf(Kind.SKIP_BACK), specs.filter { it.slot == CommandButton.SLOT_BACK }.map { it.kind })
                assertEquals(listOf(Kind.SKIP_FORWARD), specs.filter { it.slot == CommandButton.SLOT_FORWARD }.map { it.kind })
                assertEquals(
                    listOf(Kind.PREVIOUS_CHAPTER, Kind.NEXT_CHAPTER),
                    specs.filter { it.slot == CommandButton.SLOT_OVERFLOW }.map { it.kind },
                )
            }
        }
    }

    @Test
    fun numberedIconsOnlyWhereMedia3HasThem() {
        assertEquals(CommandButton.ICON_SKIP_BACK_5, NotificationSkipLayout.backIcon(5))
        assertEquals(CommandButton.ICON_SKIP_BACK_10, NotificationSkipLayout.backIcon(10))
        assertEquals(CommandButton.ICON_SKIP_BACK_15, NotificationSkipLayout.backIcon(15))
        assertEquals(CommandButton.ICON_SKIP_BACK_30, NotificationSkipLayout.backIcon(30))
        assertEquals(CommandButton.ICON_SKIP_BACK, NotificationSkipLayout.backIcon(20))
        assertEquals(CommandButton.ICON_SKIP_BACK, NotificationSkipLayout.backIcon(60))

        assertEquals(CommandButton.ICON_SKIP_FORWARD_5, NotificationSkipLayout.forwardIcon(5))
        assertEquals(CommandButton.ICON_SKIP_FORWARD_10, NotificationSkipLayout.forwardIcon(10))
        assertEquals(CommandButton.ICON_SKIP_FORWARD_15, NotificationSkipLayout.forwardIcon(15))
        assertEquals(CommandButton.ICON_SKIP_FORWARD_30, NotificationSkipLayout.forwardIcon(30))
        assertEquals(CommandButton.ICON_SKIP_FORWARD, NotificationSkipLayout.forwardIcon(45))
    }

    @Test
    fun lengthsAreClampedLikeTheReaderScreen() {
        // ReaderScreen applies coerceIn(5, 120) to the same settings.
        val tooSmall = NotificationSkipLayout.specs(backSeconds = 0, forwardSeconds = -3)
        assertEquals(5, tooSmall[0].seconds)
        assertEquals(CommandButton.ICON_SKIP_BACK_5, tooSmall[0].icon)
        assertEquals(5, tooSmall[1].seconds)

        val tooBig = NotificationSkipLayout.specs(backSeconds = 600, forwardSeconds = 121)
        assertEquals(120, tooBig[0].seconds)
        assertEquals(CommandButton.ICON_SKIP_BACK, tooBig[0].icon)
        assertEquals(120, tooBig[1].seconds)
    }
}
