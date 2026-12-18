package com.kiku.app.ui.session

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.ChipTone
import com.kiku.app.ui.components.QuietChip
import com.kiku.app.ui.components.QuietIconAction
import com.kiku.app.ui.formatClock
import com.kiku.core.ActionItem
import com.kiku.core.BulletKind
import com.kiku.core.Citation
import com.kiku.core.NoteBullet
import com.kiku.core.SpeakerProfile
import com.kiku.core.TranscriptIndex

/**
 * One generated line with its citation chips, kind, edited flag and assignee. Long-press edits it, which
 * marks it edited; a click on a citation opens the three-line transcript peek. A line with no citation is
 * only legal as INFERRED and carries the dotted edge plus the visible chip (ADR-0027).
 */
@Composable
fun NoteBulletRow(
    bullet: NoteBullet,
    bulletIndex: Int,
    index: TranscriptIndex,
    profiles: List<SpeakerProfile>,
    onCitation: (Citation) -> Unit,
    onEdit: ((Int) -> Unit)?,
    actions: List<ActionItem> = emptyList(),
    modifier: Modifier = Modifier
) {
    val colors = KikuTheme.colors
    val inferred = bullet.kind == BulletKind.INFERRED
    val dashed = PathEffect.dashPathEffect(floatArrayOf(5f, 5f), 0f)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .testTag("note-bullet-$bulletIndex")
            .drawBehind {
                if (inferred) {
                    drawLine(
                        color = colors.warn,
                        start = Offset(0f, 0f),
                        end = Offset(0f, size.height),
                        strokeWidth = 4f,
                        pathEffect = dashed
                    )
                }
            }
            .pointerInput(bulletIndex, bullet.text, onEdit) {
                if (onEdit != null) detectTapGestures(onLongPress = { onEdit(bulletIndex) })
            }
            .padding(start = if (inferred) 12.dp else 4.dp, top = 6.dp, bottom = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Column(Modifier.weight(1f)) {
            Text(bullet.text, color = colors.ink, fontSize = 15.sp)
            val profile = bullet.assignee?.let { id -> profiles.firstOrNull { it.id == id }?.displayName }
            if (bullet.kind == BulletKind.ACTION) {
                if (actions.isEmpty()) ActionDetails(profile, null)
                actions.forEach { ActionDetails(it.owner ?: profile, it.dueIsoDate) }
            }
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically
            ) {
                if (inferred) QuietChip("inferred", tone = ChipTone.WARN)
                if (bullet.edited) QuietChip("edited", tone = ChipTone.INFO)
                bullet.citations.forEach { citation ->
                    CitationChip(citation = citation, index = index, onClick = { onCitation(citation) })
                }
            }
        }
        if (onEdit != null) {
            QuietIconAction(
                "Edit note ${bulletIndex + 1}", { onEdit(bulletIndex) }, icon = com.kiku.app.R.drawable.ic_edit
            )
        }
    }
}

@Composable
private fun ActionDetails(owner: String?, due: String?) {
    val who = owner?.takeIf { it.isNotBlank() }?.let { "Owner: $it" } ?: "Unassigned"
    Text(
        listOfNotNull(who, due?.let { "Due $it" }).joinToString(" · "),
        color = KikuTheme.colors.info, fontSize = 13.sp, fontWeight = FontWeight.Medium,
        modifier = Modifier.padding(vertical = 4.dp)
    )
}

@Composable
private fun CitationChip(citation: Citation, index: TranscriptIndex, onClick: () -> Unit) {
    val colors = KikuTheme.colors
    val line = index.utterance(citation.utteranceId)
    val label = buildString {
        append(formatClock(citation.atMs))
        append(" · ")
        append(line?.speaker?.display ?: "unresolved")
    }
    Box(
        Modifier
            .heightIn(min = 48.dp)
            .testTag("citation-${citation.utteranceId}")
            .clip(RoundedCornerShape(8.dp))
            .background(if (line == null) colors.warn.copy(alpha = 0.12f) else colors.info.copy(alpha = 0.10f))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            label,
            color = if (line == null) colors.warn else colors.info,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium
        )
    }
}
