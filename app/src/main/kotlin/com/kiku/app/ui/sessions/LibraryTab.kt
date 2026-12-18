package com.kiku.app.ui.sessions

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.LocalReduceMotion

/** Shared selection affordance for the library and its document panes. */
@Composable
internal fun LibraryTab(
    label: String, selected: Boolean, modifier: Modifier, count: Int? = null, onClick: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val fill by animateColorAsState(
        if (selected) scheme.secondaryContainer else Color.Transparent,
        animationSpec = tween(if (LocalReduceMotion.current) 0 else 160),
        label = "Library selection"
    )
    Box(
        modifier.heightIn(min = 48.dp)
            .clip(if (count == null) CircleShape else MaterialTheme.shapes.medium).background(fill)
            .selectable(selected = selected, role = Role.Tab, onClick = onClick).padding(4.dp),
        contentAlignment = Alignment.Center
    ) {
        val style = MaterialTheme.typography.labelLarge.copy(
            color = if (selected) scheme.onSecondaryContainer else KikuTheme.colors.ink,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
        )
        if (count != null) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                BasicText(
                    label, Modifier.weight(1f, fill = false), style = style, maxLines = 1, softWrap = false,
                    autoSize = TextAutoSize.StepBased(11.sp, 14.sp, 0.5.sp)
                )
                if (count > 0) Text(
                    count.toString(), color = style.color, style = MaterialTheme.typography.labelSmall,
                    textAlign = TextAlign.Center, maxLines = 1,
                    modifier = Modifier.widthIn(min = 18.dp).background(style.color.copy(alpha = 0.10f), CircleShape)
                        .padding(horizontal = 4.dp, vertical = 1.dp)
                )
            }
            if (selected) {
                Box(Modifier.align(Alignment.BottomCenter).width(24.dp).height(3.dp)
                    .background(style.color, CircleShape))
            }
        } else {
            BasicText(
                label, softWrap = false, maxLines = 1, style = style,
                autoSize = TextAutoSize.StepBased(9.sp, 14.sp, 0.5.sp)
            )
        }
    }
}
