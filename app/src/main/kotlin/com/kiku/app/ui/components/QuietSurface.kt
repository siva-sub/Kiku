package com.kiku.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiku.app.ui.KikuTheme

/**
 * A raised paper surface: 1 dp edge and Material corners. Behaviour follows Yomu's `PaperSurface`
 * (AGPL-3.0) as recorded in docs/design/components.md; the implementation is rewritten for Kiku's tokens.
 */
@Composable
fun QuietSurface(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    enabled: Boolean = true,
    content: @Composable ColumnScope.() -> Unit
) {
    val colors = KikuTheme.colors
    val shape = MaterialTheme.shapes.large
    val clickable = if (onClick != null && enabled) {
        Modifier.clickable(onClick = onClick)
    } else {
        Modifier
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(shape)
            .background(colors.surfaceRaised)
            .border(1.dp, colors.edge.copy(alpha = if (enabled) 0.65f else 0.35f), shape)
            .then(clickable)
            .alpha(if (enabled) 1f else 0.62f)
            .padding(16.dp),
        content = content
    )
}

@Composable
fun SectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    caption: String? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    val colors = KikuTheme.colors
    Row(
        modifier = modifier.fillMaxWidth().padding(top = 20.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = colors.ink, fontSize = 18.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.semantics { heading() })
            if (caption != null) {
                Text(caption, color = colors.inkMuted, style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (actionLabel != null && onAction != null) {
            QuietTextAction(actionLabel, onAction)
        }
    }
}

@Composable
fun QuietRow(
    title: String,
    modifier: Modifier = Modifier,
    detail: String? = null,
    onClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null
) {
    val colors = KikuTheme.colors
    val clickable = if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .then(clickable)
            .padding(vertical = 8.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = colors.ink, style = MaterialTheme.typography.titleMedium)
            if (detail != null) {
                Spacer(Modifier.height(2.dp))
                Text(detail, color = colors.inkMuted, style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (trailing != null) {
            Spacer(Modifier.width(8.dp))
            trailing()
        }
    }
}

enum class ChipTone { NEUTRAL, INFO, SUCCESS, WARN, ERROR, LIVE }

@Composable
fun QuietChip(
    text: String,
    modifier: Modifier = Modifier,
    tone: ChipTone = ChipTone.NEUTRAL
) {
    val colors = KikuTheme.colors
    val (ink, fill) = when (tone) {
        ChipTone.NEUTRAL -> colors.inkMuted to colors.surface
        ChipTone.INFO -> colors.info to colors.info.copy(alpha = 0.10f)
        ChipTone.SUCCESS -> colors.success to colors.success.copy(alpha = 0.10f)
        ChipTone.WARN -> colors.warn to colors.warn.copy(alpha = 0.12f)
        ChipTone.ERROR -> colors.error to colors.error.copy(alpha = 0.10f)
        ChipTone.LIVE -> colors.live to colors.live.copy(alpha = 0.12f)
    }
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(fill)
            .border(1.dp, ink.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text, color = ink, fontSize = 11.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
fun QuietDivider(modifier: Modifier = Modifier) {
    Box(
        modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .height(1.dp)
            .background(KikuTheme.colors.edge.copy(alpha = 0.6f))
    )
}
