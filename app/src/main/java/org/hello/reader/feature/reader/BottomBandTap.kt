package org.hello.reader.feature.reader

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp

/**
 * Calls [onTap] for taps in the bottom [height] of this element, seen before its children. Only
 * the tap is taken: swipes, page curls, long presses and pinches starting there still reach the
 * page, which a clickable footer drawn over it would block.
 */
@Composable
internal fun Modifier.bottomBandTap(enabled: Boolean, height: Dp, onTap: () -> Unit): Modifier {
    val currentOnTap by rememberUpdatedState(onTap)
    if (!enabled) return this
    return pointerInput(height) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (down.position.y < size.height - height.toPx()) return@awaitEachGesture
            val up = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                awaitTapRelease(down.position)
            } ?: return@awaitEachGesture
            // Consuming the release cancels the page's own tap (page turn, controls).
            up.consume()
            currentOnTap()
        }
    }
}

/** The release ending a one-finger tap that began at [start], or null once it becomes another gesture. */
private suspend fun AwaitPointerEventScope.awaitTapRelease(start: Offset): PointerInputChange? {
    while (true) {
        val change = awaitPointerEvent(PointerEventPass.Initial).changes.singleOrNull() ?: return null
        if ((change.position - start).getDistance() > viewConfiguration.touchSlop) return null
        if (change.changedToUp()) return change
    }
}
