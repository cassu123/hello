package org.hello.reader.core.engine.audio

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import org.hello.reader.core.model.PlaybackSkipLengths

/**
 * Button layout for the media notification, lock screen, Android Auto and other controllers.
 *
 * The two slots next to Play/Pause hold the seconds-based skip buttons. If those slots are left
 * empty, Media3 and System UI fill them with seek-to-previous/next, which this app maps to chapter
 * jumps, so one tap on the notification's back arrow could rewind several minutes. Chapter jumps
 * stay reachable through the overflow buttons and through headset or car previous/next keys.
 *
 * Pure data, so the layout is unit-testable without an Android runtime.
 */
@OptIn(UnstableApi::class)
internal object NotificationSkipLayout {

    enum class Kind { SKIP_BACK, SKIP_FORWARD, PREVIOUS_CHAPTER, NEXT_CHAPTER }

    data class ButtonSpec(
        val kind: Kind,
        val slot: @CommandButton.Slot Int,
        val icon: @CommandButton.Icon Int,
        /** Skip length for the skip buttons; null for chapter buttons. */
        val seconds: Int?,
    )

    /** Media3 has numbered icons only for 5, 10, 15 and 30 s; other lengths get the plain icon. */
    fun backIcon(seconds: Int): @CommandButton.Icon Int = when (seconds) {
        5 -> CommandButton.ICON_SKIP_BACK_5
        10 -> CommandButton.ICON_SKIP_BACK_10
        15 -> CommandButton.ICON_SKIP_BACK_15
        30 -> CommandButton.ICON_SKIP_BACK_30
        else -> CommandButton.ICON_SKIP_BACK
    }

    fun forwardIcon(seconds: Int): @CommandButton.Icon Int = when (seconds) {
        5 -> CommandButton.ICON_SKIP_FORWARD_5
        10 -> CommandButton.ICON_SKIP_FORWARD_10
        15 -> CommandButton.ICON_SKIP_FORWARD_15
        30 -> CommandButton.ICON_SKIP_FORWARD_30
        else -> CommandButton.ICON_SKIP_FORWARD
    }

    /** Buttons in preference order: back slot, forward slot, then the overflow chapter buttons. */
    fun specs(backSeconds: Int, forwardSeconds: Int): List<ButtonSpec> {
        val (back, forward) = PlaybackSkipLengths.fromSeconds(backSeconds, forwardSeconds)
        return listOf(
            ButtonSpec(Kind.SKIP_BACK, CommandButton.SLOT_BACK, backIcon(back), back),
            ButtonSpec(Kind.SKIP_FORWARD, CommandButton.SLOT_FORWARD, forwardIcon(forward), forward),
            ButtonSpec(Kind.PREVIOUS_CHAPTER, CommandButton.SLOT_OVERFLOW, CommandButton.ICON_PREVIOUS, null),
            ButtonSpec(Kind.NEXT_CHAPTER, CommandButton.SLOT_OVERFLOW, CommandButton.ICON_NEXT, null),
        )
    }
}
