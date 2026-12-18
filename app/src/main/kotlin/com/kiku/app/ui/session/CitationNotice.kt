package com.kiku.app.ui.session

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.QuietTextAction

/** Citation feedback stays visible: a hidden source must never look like a silent no-op. */
@Composable
internal fun CitationNotice(message: String, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    val colors = KikuTheme.colors
    val shape = RoundedCornerShape(8.dp)
    Row(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .clip(shape)
            .background(colors.warn.copy(alpha = 0.10f))
            .border(1.dp, colors.warn.copy(alpha = 0.6f), shape)
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .testTag("citation-notice"),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(message, color = colors.ink, fontSize = 12.sp, modifier = Modifier.weight(1f))
        QuietTextAction("Dismiss", onDismiss, modifier = Modifier.testTag("citation-notice-dismiss"))
    }
}
