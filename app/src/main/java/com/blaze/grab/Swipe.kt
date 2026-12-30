package com.blazeftl.grabber

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import kotlin.math.abs

fun Modifier.horizontalSwipe(move: (Float) -> Unit, end: (Float, Float) -> Unit) = pointerInput(Unit) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        val tracker = VelocityTracker()
        tracker.addPosition(down.uptimeMillis, down.position)
        var total = Offset.Zero
        var swiping = false
        while (true) {
            val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: break
            tracker.addPosition(change.uptimeMillis, change.position)
            total += change.positionChange()
            if (!swiping && total.getDistance() > viewConfiguration.touchSlop) {
                if (abs(total.x) <= abs(total.y)) break
                swiping = true
            }
            if (swiping) {
                change.consume()
                move(total.x)
            }
            if (!change.pressed) break
        }
        if (swiping) end(total.x, tracker.calculateVelocity().x)
    }
}
