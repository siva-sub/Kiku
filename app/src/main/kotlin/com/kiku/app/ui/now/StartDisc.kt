package com.kiku.app.ui.now

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.kiku.app.R
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.LocalReduceMotion

/**
 * The 240 dp start disc. Tap-down prepares capture, tap-up commits, and a cancelled press (a drag) abandons
 * silently. TalkBack gets the same start through the explicit onClick semantics instead of a synthetic touch.
 */
private suspend fun androidx.compose.foundation.gestures.PressGestureScope.ownedPress(
    press: () -> Unit, release: () -> Unit, cancel: () -> Unit
) {
    press()
    var released = false
    try {
        released = tryAwaitRelease()
        if (released) release()
    } finally {
        if (!released) cancel()
    }
}

@Composable
fun StartDisc(
    label: String,
    enabled: Boolean,
    armed: Boolean,
    needsMicrophone: Boolean,
    onPress: () -> Unit,
    onRelease: () -> Unit,
    onCancel: () -> Unit,
    onAccessibilityClick: () -> Unit
) {
    val colors = KikuTheme.colors
    val press by rememberUpdatedState(onPress)
    val release by rememberUpdatedState(onRelease)
    val cancel by rememberUpdatedState(onCancel)
    val reduced = LocalReduceMotion.current
    val scale by animateFloatAsState(
        targetValue = if (armed && !reduced) 0.94f else 1f,
        animationSpec = tween(if (reduced) 0 else 120), label = "recordPress"
    )
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.size(if (LocalDensity.current.fontScale > 1.3f) 228.dp else 196.dp)
                .clip(CircleShape)
                .background(if (enabled) MaterialTheme.colorScheme.primaryContainer else colors.edge)
                .testTag("start-disc")
                .clearAndSetSemantics {
                    role = Role.Button
                    contentDescription = if (enabled) label else "Capture is finishing"
                    if (enabled) {
                        onClick(label) { onAccessibilityClick(); true }
                    } else {
                        disabled()
                    }
                }
                .pointerInput(enabled) {
                    detectTapGestures(
                        onPress = {
                            if (enabled) ownedPress(press, release, cancel)
                        }
                    )
                },
            contentAlignment = Alignment.Center
        ) {
            DiscFace(enabled, scale, label)
        }
        if (enabled) {
            Spacer(Modifier.height(10.dp))
            Text(
                if (needsMicrophone) "Import files without microphone access" else "Drag away to cancel",
                color = colors.inkMuted, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center
            )
        }
    }
}

/** Keep the gesture target stationary even as the inner disc responds to a press. */
@Composable
private fun DiscFace(enabled: Boolean, scale: Float, label: String) {
    val colors = KikuTheme.colors
    val ink = if (enabled) colors.onLive else colors.inkMuted
    Box(
        Modifier.fillMaxSize().padding(8.dp)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .background(if (enabled) colors.live else colors.surfaceRaised, CircleShape),
        contentAlignment = Alignment.Center
    ) {
        Column(Modifier.padding(horizontal = 18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            if (LocalDensity.current.fontScale < 1.5f) {
                Icon(painterResource(R.drawable.ic_mic), null, Modifier.size(36.dp), tint = ink)
                Spacer(Modifier.height(10.dp))
            }
            Text(
                label, color = ink, style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center
            )
        }
    }
}
