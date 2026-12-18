package com.kiku.app.ui.session

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.QuietTextAction

/**
 * A correction never rewrites existing notes. This banner is persistent until the notes are regenerated on an
 * explicit click, so a stale summary cannot look current just because the screen recomposed.
 */
@Composable
internal fun NotesReviewBanner(
    visible: Boolean,
    reviewLabel: String,
    onReview: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (!visible) return
    val colors = KikuTheme.colors
    val shape = RoundedCornerShape(12.dp)
    Row(
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
            .clip(shape).background(colors.warn.copy(alpha = 0.10f))
            .border(1.dp, colors.warn.copy(alpha = 0.45f), shape)
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .testTag("notes-review-banner"),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text("Notes need review", color = colors.warn, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Text("The transcript or speaker names changed.", color = colors.inkMuted, fontSize = 12.sp)
        }
        QuietTextAction(reviewLabel, onReview, modifier = Modifier.testTag("notes-review-open"))
    }
}
