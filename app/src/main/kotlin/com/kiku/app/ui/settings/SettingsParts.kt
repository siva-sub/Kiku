package com.kiku.app.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kiku.app.ui.KikuTheme

/** The list owns the outer gutter. Each group has one surface, one inset and no nested borders. */
@Composable
internal fun SettingsCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val action = if (onClick == null) Modifier else Modifier.clickable(onClick = onClick)
    Column(
        modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(20.dp))
            .background(KikuTheme.colors.surfaceRaised).then(action)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        content = content
    )
}

@Composable
internal fun SettingsHeading(title: String, caption: String? = null, top: Dp = 20.dp) {
    Column(
        Modifier.fillMaxWidth().padding(top = top, bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.semantics { heading() })
        if (caption != null) {
            Text(caption, style = MaterialTheme.typography.bodyMedium, color = KikuTheme.colors.inkMuted)
        }
    }
}
