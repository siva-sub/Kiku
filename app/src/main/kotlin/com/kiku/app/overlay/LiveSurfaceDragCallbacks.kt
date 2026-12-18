package com.kiku.app.overlay

import android.view.MotionEvent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import kotlin.math.hypot

data class LiveSurfaceDragCallbacks(
    val onDragStart: () -> Unit = {},
    val onDragBy: (dx: Float, dy: Float) -> Unit = { _, _ -> },
    val onDragEnd: () -> Unit = {},
    val onDragCancel: () -> Unit = {}
)

private class DragTracker {
    var lastX = 0f
    var lastY = 0f
    var totalX = 0f
    var totalY = 0f
    var dragging = false

    fun reset() {
        lastX = 0f
        lastY = 0f
        totalX = 0f
        totalY = 0f
        dragging = false
    }
}

/**
 * Window-level drag handling. Raw screen coordinates are used because the window itself moves under the
 * finger; local Compose coordinates would cancel out the drag. A short press without movement is a click, so
 * the collapsed bubble is both draggable and activatable, and TalkBack reaches the same click through semantics.
 */
@Composable
fun Modifier.overlayDrag(
    callbacks: LiveSurfaceDragCallbacks,
    clickLabel: String? = null,
    clickDescription: String? = null,
    onTap: (() -> Unit)? = null
): Modifier {
    val touchSlop = LocalViewConfiguration.current.touchSlop
    val tracker = remember { DragTracker() }
    val semanticsModifier = Modifier.semantics {
        if (clickDescription != null) contentDescription = clickDescription
        if (onTap != null) {
            role = Role.Button
            onClick(label = clickLabel ?: "Open") {
                onTap()
                true
            }
        }
    }
    return then(semanticsModifier).pointerInteropFilter { event ->
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                tracker.lastX = event.rawX
                tracker.lastY = event.rawY
                tracker.totalX = 0f
                tracker.totalY = 0f
                tracker.dragging = false
                callbacks.onDragStart()
                true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX - tracker.lastX
                val dy = event.rawY - tracker.lastY
                tracker.lastX = event.rawX
                tracker.lastY = event.rawY
                tracker.totalX += dx
                tracker.totalY += dy
                if (!tracker.dragging && hypot(tracker.totalX, tracker.totalY) > touchSlop) {
                    tracker.dragging = true
                }
                if (tracker.dragging) callbacks.onDragBy(dx, dy)
                true
            }
            MotionEvent.ACTION_UP -> {
                if (tracker.dragging) {
                    callbacks.onDragEnd()
                } else {
                    onTap?.invoke()
                    callbacks.onDragCancel()
                }
                tracker.reset()
                true
            }
            MotionEvent.ACTION_CANCEL -> {
                callbacks.onDragCancel()
                tracker.reset()
                true
            }
            else -> false
        }
    }
}
