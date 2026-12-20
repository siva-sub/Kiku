package com.kiku.app.overlay

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kiku.app.capture.AudioLevels
import com.kiku.app.controller.LiveSurfaceState
import com.kiku.app.ui.KikuTheme

/** Raised paper for the floating surface: Material corners, edge stroke and a legible shadow over another app. */
@Composable
fun SurfacePanel(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    val colors = KikuTheme.colors
    Column(
        modifier = modifier
            .shadow(8.dp, MaterialTheme.shapes.extraLarge)
            .clip(MaterialTheme.shapes.extraLarge)
            .background(colors.surfaceRaised)
            .border(1.dp, colors.edge, MaterialTheme.shapes.extraLarge)
            .padding(12.dp),
        content = content
    )
}

/** A text action with a stable accessibility label and a target that never falls below [minHeight]. */
@Composable
fun SurfaceActionButton(
    label: String,
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    primary: Boolean = false,
    minHeight: Dp = 48.dp
) {
    val colors = KikuTheme.colors
    val target = modifier
        .heightIn(min = minHeight)
        .semantics { contentDescription = description }
    if (primary) {
        Button(
            onClick = onClick,
            enabled = enabled,
            modifier = target,
            shape = MaterialTheme.shapes.medium,
            colors = ButtonDefaults.buttonColors(
                containerColor = colors.live,
                contentColor = colors.onLive,
                disabledContainerColor = colors.edge.copy(alpha = 0.26f),
                disabledContentColor = colors.inkMuted
            )
        ) {
            Text(label, style = MaterialTheme.typography.labelLarge)
        }
    } else {
        OutlinedButton(
            onClick = onClick,
            enabled = enabled,
            modifier = target,
            shape = MaterialTheme.shapes.medium,
            border = BorderStroke(1.dp, if (enabled) colors.edge else colors.edge.copy(alpha = 0.4f)),
            colors = ButtonDefaults.outlinedButtonColors(
                contentColor = colors.ink,
                disabledContentColor = colors.inkMuted
            )
        ) {
            Text(label, style = MaterialTheme.typography.labelLarge)
        }
    }
}

/** Small chrome action such as Hide or Controls. Still a 48 dp target. */
@Composable
fun SurfaceTextAction(
    label: String,
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    TextButton(
        onClick = onClick,
        modifier = modifier
            .heightIn(min = 48.dp)
            .semantics { contentDescription = description }
    ) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = KikuTheme.colors.info)
    }
}

@Composable
fun SurfaceChip(label: String, tone: Color, modifier: Modifier = Modifier) {
    Text(
        text = label,
        color = tone,
        style = MaterialTheme.typography.labelMedium,
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(tone.copy(alpha = 0.12f))
            .padding(horizontal = 6.dp, vertical = 2.dp)
    )
}

/** The bar is decorative; the visible label and silent warning carry the state for TalkBack. */
@Composable
fun StreamMeter(
    label: String,
    level: Float,
    dimmed: Boolean,
    silent: Boolean,
    tint: Color,
    tag: String,
    modifier: Modifier = Modifier
) {
    val colors = KikuTheme.colors
    val value = if (dimmed) 0f else AudioLevels.meter(level)
    Row(
        modifier = modifier.fillMaxWidth().heightIn(min = 24.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            label,
            color = if (silent && !dimmed) colors.warn else colors.inkMuted,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.width(62.dp)
        )
        Box(
            Modifier
                .weight(1f)
                .height(8.dp)
                .testTag(tag)
                .clip(RoundedCornerShape(4.dp))
                .background(colors.edge.copy(alpha = 0.55f))
                .clearAndSetSemantics {}
        ) {
            Box(
                Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(value)
                    .clip(RoundedCornerShape(4.dp))
                    .background(if (dimmed) colors.inkMuted else tint)
            )
        }
        if (silent && !dimmed) {
            Text("silent", color = colors.warn, style = MaterialTheme.typography.labelSmall)
        }
    }
}

/** The handle owns raw window coordinates while the elapsed label stays visible in both panels. */
@Composable
internal fun DragHandle(modifier: Modifier, drag: LiveSurfaceDragCallbacks, state: LiveSurfaceState) {
    val colors = KikuTheme.colors
    val status = SurfaceText.stateWords(state)
    val elapsed = SurfaceText.elapsed(state.elapsedMs)
    Row(
        modifier.heightIn(min = 48.dp).overlayDrag(callbacks = drag, clickDescription = "Drag to move Kiku controls"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            repeat(2) {
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    repeat(3) { Box(Modifier.size(4.dp).background(colors.inkMuted, RoundedCornerShape(2.dp))) }
                }
            }
        }
        Column {
            Text(elapsed, color = colors.ink, fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.titleMedium)
            Text(status, color = if (state.paused || state.muted) colors.warn else colors.live,
                style = MaterialTheme.typography.labelMedium)
        }
    }
}
