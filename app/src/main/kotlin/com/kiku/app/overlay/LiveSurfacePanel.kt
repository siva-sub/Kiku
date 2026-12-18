package com.kiku.app.overlay

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.kiku.app.R
import com.kiku.app.controller.LiveSurfaceAction
import com.kiku.app.controller.LiveSurfaceState
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.screenEntrance

/**
 * The entire floating surface. It renders only [LiveSurfaceState]; it has no AppController, no provider, no
 * text field and no microphone. Ask and citations are buttons that leave the window.
 *
 * Clean-room implementation of the approved interaction (ADR-0025, docs/design/recording-ux.md). The only
 * interaction precedent used was OpenOats' MIT-licensed mini bar; no GPL reference source was copied.
 */
@Composable
fun LiveSurfacePanel(
    state: LiveSurfaceState,
    onAction: (LiveSurfaceAction) -> Unit,
    modifier: Modifier = Modifier,
    drag: LiveSurfaceDragCallbacks = LiveSurfaceDragCallbacks()
) {
    var panelName by rememberSaveable(state.sessionId) { mutableStateOf(SurfacePanel.BUBBLE.name) }
    val panel = SurfacePanel.entries.firstOrNull { it.name == panelName } ?: SurfacePanel.BUBBLE
    val current = LiveSurfaceUiState.forSession(state.sessionId, panel)
    // A new arrival, permission change or recreated window must not inherit the last tap.
    var revealed by remember(state.sessionId, state.suggestion?.id, state.previewEnabled, state.aiEnabled) {
        mutableStateOf(false)
    }

    fun transition(event: LiveSurfaceUiEvent) {
        revealed = false
        panelName = LiveSurfaceUiReducer.reduce(current, event).panel.name
    }

    fun openPrompt() {
        val action = state.promptAction() ?: return
        if (action is LiveSurfaceAction.ReadPrompt) {
            transition(LiveSurfaceUiEvent.ShowControls)
            revealed = true
        }
        onAction(action)
    }

    val animated = modifier.screenEntrance(panel.ordinal, live = true)
    when (panel) {
        SurfacePanel.BUBBLE -> CollapsedBubble(
            state = state,
            onTap = { transition(LiveSurfaceUiEvent.TapBubble) },
            onPrompt = ::openPrompt,
            drag = drag,
            modifier = animated
        )
        SurfacePanel.CONTROLS -> CompactControls(
            state = state,
            onAction = onAction,
            onDismiss = { transition(LiveSurfaceUiEvent.Collapse) },
            onExpandOptions = { transition(LiveSurfaceUiEvent.Expand) },
            onPrompt = ::openPrompt,
            revealed = revealed,
            drag = drag,
            modifier = animated
        )
        SurfacePanel.EXPANDED -> ExpandedSurface(
            state = state,
            onAction = onAction,
            onCollapse = { transition(LiveSurfaceUiEvent.Collapse) },
            onShowControls = { transition(LiveSurfaceUiEvent.ShowControls) },
            drag = drag,
            modifier = animated
        )
    }
}

@Composable
private fun CollapsedBubble(
    state: LiveSurfaceState,
    onTap: () -> Unit,
    onPrompt: () -> Unit,
    drag: LiveSurfaceDragCallbacks,
    modifier: Modifier = Modifier
) {
    val colors = KikuTheme.colors
    val icon = when {
        state.paused -> R.drawable.ic_pause
        state.muted -> R.drawable.ic_mic_off
        else -> R.drawable.ic_mic
    }
    val warning = state.paused || state.muted
    val prompt = state.suggestion?.takeIf { state.aiEnabled && state.isCaptureActive }
    Row(
        modifier = modifier
            .heightIn(min = 56.dp)
            .shadow(6.dp, CircleShape)
            .clip(CircleShape)
            .background(colors.surfaceRaised)
            .border(1.dp, colors.edge, CircleShape),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Separate touch targets: moving the recorder must not accidentally open a private card.
        Row(
            modifier = Modifier
                .testTag("live-surface-bubble")
                .overlayDrag(
                    callbacks = drag,
                    clickLabel = "Open recording controls",
                    clickDescription = bubbleDescription(state),
                    onTap = onTap
                )
                .padding(start = 8.dp, end = if (prompt == null) 14.dp else 8.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                Modifier.size(40.dp).background(if (warning) colors.warn else colors.live, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(painterResource(icon), contentDescription = null, tint = colors.onLive)
            }
            Text(
                if (LocalDensity.current.fontScale < 1.4f) SurfaceText.elapsed(state.elapsedMs)
                else SurfaceText.bubbleElapsed(state.elapsedMs),
                color = colors.ink, style = MaterialTheme.typography.labelLarge,
                fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clearAndSetSemantics {}
            )
        }
        if (prompt != null) {
            val label = if (state.promptAction() is LiveSurfaceAction.ReadPrompt) "Show prompt" else "Read in Kiku"
            Box(
                modifier = Modifier.padding(end = 4.dp)
                    .testTag("live-surface-prompt-badge")
                    .clip(CircleShape)
                    .background(colors.info.copy(alpha = 0.12f))
                    .clickable(role = Role.Button, onClickLabel = label, onClick = onPrompt)
                    .heightIn(min = 48.dp)
                    .padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    SurfaceText.promptBadge(prompt.unreadCount),
                    color = colors.info, style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center
                )
            }
        }
    }
}

private fun bubbleDescription(state: LiveSurfaceState): String {
    val parts = buildList {
        add("Kiku live controls")
        add(SurfaceText.stateWords(state))
        add(SurfaceText.elapsed(state.elapsedMs))
    }
    return parts.joinToString(separator = ", ", postfix = ". Activate to open controls.")
}
