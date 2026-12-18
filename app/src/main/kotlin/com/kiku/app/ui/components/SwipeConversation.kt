package com.kiku.app.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.LocalReduceMotion
import kotlin.math.abs

/** Only horizontal drags that clear the threshold on release act. Left always requests confirmation. */
@Composable
internal fun SwipeConversation(
    key: String,
    archived: Boolean,
    onArchive: () -> Unit,
    onDelete: () -> Unit,
    content: @Composable () -> Unit
) {
    val archive by rememberUpdatedState(onArchive)
    val delete by rememberUpdatedState(onDelete)
    var drag by remember(key, archived) { mutableFloatStateOf(0f) }
    val reduced = LocalReduceMotion.current
    val offset by animateFloatAsState(
        targetValue = drag, animationSpec = if (drag == 0f && !reduced) tween(150) else snap(),
        label = "conversationReturn"
    )
    val right = if (archived) "Restore" else "Archive"
    Box(Modifier.fillMaxWidth().clipToBounds().semantics {
        customActions = listOf(
            CustomAccessibilityAction(right) { archive(); true },
            CustomAccessibilityAction("Delete") { delete(); true }
        )
    }.pointerInput(key, archived) {
        val threshold = (size.width * 0.32f).coerceIn(72.dp.toPx(), 132.dp.toPx())
        detectHorizontalDragGestures(
            onDragCancel = { drag = 0f },
            onDragEnd = {
                val distance = drag
                drag = 0f
                if (distance >= threshold) archive() else if (distance <= -threshold) delete()
            }
        ) { change, delta ->
            change.consume()
            drag = (drag + delta).coerceIn(-size.width.toFloat(), size.width.toFloat())
        }
    }) {
        if (offset != 0f) {
            val colors = KikuTheme.colors
            val tint = if (offset > 0f) colors.info else colors.error
            Box(Modifier.matchParentSize().background(tint.copy(alpha = 0.15f), RoundedCornerShape(16.dp))
                .padding(horizontal = 12.dp),
                contentAlignment = if (offset > 0f) Alignment.CenterStart else Alignment.CenterEnd
            ) {
                Text(if (offset > 0f) right else "Delete", color = colors.ink, fontWeight = FontWeight.Medium,
                    modifier = Modifier.graphicsLayer { alpha = (abs(offset) / 84.dp.toPx()).coerceIn(0f, 1f) })
            }
        }
        Box(Modifier.fillMaxWidth().graphicsLayer { translationX = offset }) { content() }
    }
}
