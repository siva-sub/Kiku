package com.kiku.app.ui.session

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiku.app.controller.SessionDocument
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.EditBulletDialog
import com.kiku.app.ui.components.QuietSecondaryButton
import com.kiku.app.ui.components.QuietSurface
import com.kiku.app.ui.components.QuietTextAction
import com.kiku.app.ui.formatDate
import com.kiku.core.BulletKind
import com.kiku.core.Citation
import com.kiku.core.NoteVersion
import com.kiku.core.SpeakerProfile
import com.kiku.core.TranscriptIndex
import com.kiku.pipeline.notes.NoteTemplates
import com.kiku.pipeline.session.PersonalNotesMarkdown

@Composable
fun GenerationStatusCard(progress: String, onCancel: () -> Unit) {
    val colors = KikuTheme.colors
    QuietSurface {
        Text("Generating notes", color = colors.ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Text(progress, color = colors.inkMuted, fontSize = 13.sp)
        Spacer(Modifier.height(8.dp))
        QuietSecondaryButton("Cancel", onClick = onCancel)
    }
}

@Composable
private fun VersionHeader(version: NoteVersion) {
    val colors = KikuTheme.colors
    val template = NoteTemplates.byId(version.templateId)?.name ?: version.templateId
    Text(
        "AI summary", color = colors.ink, fontSize = 19.sp, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(top = 16.dp).semantics { heading() }
    )
    Text(
        "$template · ${formatDate(version.generatedAtMs)} · ${version.engine}",
        color = colors.inkMuted, style = MaterialTheme.typography.bodySmall
    )
    Text(
        "Check details against the transcript by tapping a timestamp.",
        color = colors.inkMuted, style = MaterialTheme.typography.bodySmall
    )
}

private fun BulletKind.heading(): String = when (this) {
    BulletKind.FACT -> "Key points"
    BulletKind.ACTION -> "Action items"
    BulletKind.DECISION -> "Decisions"
    BulletKind.QUESTION -> "Open questions"
    BulletKind.INFERRED -> "Unverified ideas"
}

fun LazyListScope.generatedNotes(
    version: NoteVersion,
    index: TranscriptIndex,
    profiles: List<SpeakerProfile>,
    older: Boolean,
    onCitation: (Citation) -> Unit,
    onEdit: (Int) -> Unit
) {
    item { VersionHeader(version) }
    version.readingSections().forEach { (kind, lines) ->
        item {
            Text(
                "${kind.heading()} · ${lines.size}",
                color = KikuTheme.colors.info, style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.padding(top = 14.dp, bottom = 4.dp).semantics { heading() }
            )
        }
        items(lines, key = { "bullet-${it.index}" }) { line ->
            NoteBulletRow(
                bullet = line.bullet,
                bulletIndex = line.index,
                actions = line.actions,
                index = index,
                profiles = profiles,
                onCitation = onCitation,
                onEdit = onEdit.takeUnless { older }
            )
        }
    }
    if (version.bullets.isEmpty()) {
        item { Text("No items in this version.", color = KikuTheme.colors.inkMuted, fontSize = 13.sp) }
    }
}

fun LazyListScope.meetingFileNote(document: SessionDocument, shown: Boolean, onToggle: () -> Unit) {
    item {
        QuietTextAction(
            if (shown) "Hide meeting file" else "Meeting file (markdown)",
            onToggle
        )
        if (shown) {
            QuietSurface {
                Text(
                    remember(document.markdown, document.myNotes) {
                        PersonalNotesMarkdown.update(document.markdown, document.myNotes)
                    }.ifBlank { "The meeting file is empty until the first save." },
                    color = KikuTheme.colors.ink,
                    fontSize = 12.sp,
                    fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace
                )
            }
        }
    }
}


@Composable
fun BulletEditHost(
    editingIndex: Int?,
    version: NoteVersion?,
    onSave: (Int, String) -> Unit,
    onClose: () -> Unit
) {
    if (editingIndex == null) return
    val bullet = version?.bullets?.getOrNull(editingIndex) ?: return
    EditBulletDialog(
        initialText = bullet.text,
        onSave = { text ->
            onSave(editingIndex, text)
            onClose()
        },
        onDismiss = onClose
    )
}
