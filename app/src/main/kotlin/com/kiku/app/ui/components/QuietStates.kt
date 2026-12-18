package com.kiku.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiku.app.ui.KikuTheme
import kotlinx.coroutines.delay

/** A compact, content-free status line. It names the work, never a spinner without a cause. */
@Composable
fun StatusStrip(
    message: String,
    modifier: Modifier = Modifier,
    isError: Boolean = false,
    onRetry: (() -> Unit)? = null
) {
    val colors = KikuTheme.colors
    val tone = if (isError) colors.error else colors.inkMuted
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (isError) colors.error.copy(alpha = 0.08f) else colors.surfaceRaised)
            .border(if (isError) 2.dp else 1.dp, tone.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(message, color = if (isError) colors.error else colors.inkMuted, fontSize = 13.sp)
        if (onRetry != null) {
            Spacer(Modifier.weight(1f))
            QuietTextAction("Retry", onRetry)
        }
    }
}

@Composable
fun QuietLoading(caption: String, modifier: Modifier = Modifier, progress: Float? = null) {
    val colors = KikuTheme.colors
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(24.dp)
            .semantics { liveRegion = LiveRegionMode.Polite }
    ) {
        Text(caption, color = colors.inkMuted, fontSize = 14.sp)
        Spacer(Modifier.height(12.dp))
        if (progress != null) {
            LinearProgressIndicator(
                progress = { progress.coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().height(6.dp),
                color = colors.live,
                trackColor = colors.edge
            )
        } else {
            // A static skeleton, not a shimmer: ui-language.md forbids continuous animation.
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.fillMaxWidth(0.9f).height(12.dp).background(colors.edge.copy(alpha = 0.5f)))
                Box(Modifier.fillMaxWidth(0.7f).height(12.dp).background(colors.edge.copy(alpha = 0.4f)))
                Box(Modifier.fillMaxWidth(0.5f).height(12.dp).background(colors.edge.copy(alpha = 0.3f)))
            }
        }
    }
}

@Composable
fun QuietError(message: String, modifier: Modifier = Modifier, onRetry: (() -> Unit)? = null) {
    val colors = KikuTheme.colors
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .clip(RoundedCornerShape(12.dp))
            .border(2.dp, colors.error, RoundedCornerShape(12.dp))
            .padding(16.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(com.kiku.app.R.drawable.ic_warning), contentDescription = null,
                modifier = Modifier.size(18.dp), tint = colors.error)
            Spacer(Modifier.size(8.dp))
            Text("Something did not work", color = colors.error, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.height(4.dp))
        Text(message, color = colors.ink, fontSize = 14.sp)
        if (onRetry != null) {
            Spacer(Modifier.height(8.dp))
            QuietSecondaryButton("Try again", onRetry, icon = com.kiku.app.R.drawable.ic_refresh)
        }
    }
}

/**
 * A confirmation that removes itself after the accessibility-recommended timeout (components.md). The
 * timeout comes from [android.view.accessibility.AccessibilityManager], so a reader using a screen reader
 * or longer display time keeps it long enough to hear.
 */
@Composable
fun QuietSuccess(
    message: String,
    modifier: Modifier = Modifier,
    onDismiss: (() -> Unit)? = null
) {
    val colors = KikuTheme.colors
    val context = LocalContext.current
    val manager: android.view.accessibility.AccessibilityManager? =
        context.getSystemService(android.view.accessibility.AccessibilityManager::class.java)
    val timeout = remember(manager) {
        val flags = android.view.accessibility.AccessibilityManager.FLAG_CONTENT_ICONS or
            android.view.accessibility.AccessibilityManager.FLAG_CONTENT_TEXT
        manager?.getRecommendedTimeoutMillis(4_000, flags) ?: 4_000
    }
    val dismiss = rememberUpdatedState(onDismiss)
    LaunchedEffect(message) {
        if (dismiss.value != null) {
            delay(timeout.toLong())
            dismiss.value?.invoke()
        }
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(colors.success.copy(alpha = 0.10f))
            .border(1.dp, colors.success.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(painterResource(com.kiku.app.R.drawable.ic_check), contentDescription = null,
            modifier = Modifier.size(18.dp), tint = colors.success)
        Spacer(Modifier.size(8.dp))
        Text(message, color = colors.success, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
fun QuietEmpty(
    title: String,
    guidance: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    val colors = KikuTheme.colors
    Column(
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.Start
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(com.kiku.app.R.drawable.ic_info), contentDescription = null,
                modifier = Modifier.size(18.dp), tint = colors.inkMuted)
            Spacer(Modifier.size(8.dp))
            Text(title, color = colors.ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.height(6.dp))
        Text(guidance, color = colors.inkMuted, fontSize = 14.sp)
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(12.dp))
            QuietPrimaryButton(actionLabel, onAction)
        }
    }
}

@Composable
fun QuietRecoveryCard(
    title: String,
    detail: String,
    modifier: Modifier = Modifier,
    primaryLabel: String,
    onPrimary: () -> Unit,
    secondaryLabel: String? = null,
    onSecondary: (() -> Unit)? = null
) {
    val colors = KikuTheme.colors
    QuietSurface(modifier) {
        Text(title, color = colors.ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(4.dp))
        Text(detail, color = colors.inkMuted, fontSize = 13.sp)
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            QuietPrimaryButton(primaryLabel, onPrimary)
            if (secondaryLabel != null && onSecondary != null) {
                QuietSecondaryButton(secondaryLabel, onSecondary)
            }
        }
    }
}
