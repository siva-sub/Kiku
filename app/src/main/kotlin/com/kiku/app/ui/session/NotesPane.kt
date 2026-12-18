package com.kiku.app.ui.session

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.controller.SessionDocument
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.QuietPrimaryButton
import com.kiku.app.ui.components.ThinkingPicker
import com.kiku.core.Citation
import com.kiku.core.TranscriptIndex
import com.kiku.pipeline.gateway.Role
import com.kiku.pipeline.gateway.ThinkingLevel
import com.kiku.pipeline.notes.NoteTemplates

/**
 * My notes first, then the generated sections. The model enhances the reader's layer and never rewrites it;
 * every generated bullet carries citation chips and a version can be compared and restored (ADR-0027).
 */
@Composable
fun NotesPane(
    document: SessionDocument,
    index: TranscriptIndex,
    snapshot: AppSnapshot,
    notesListState: LazyListState,
    onSaveMyNotes: (String) -> Unit,
    onGenerate: (String, ThinkingLevel?) -> Unit,
    onCancel: () -> Unit,
    onRestoreVersion: (Int) -> Unit,
    onEditBullet: (Int, String) -> Unit,
    onCitation: (Citation) -> Unit,
    modifier: Modifier = Modifier
) {
    val destination = snapshot.notesDestination(document)
    var thinking by remember(document.id, destination, snapshot.providers) { mutableStateOf<ThinkingLevel?>(null) }
    var templateId by remember(document.id, document.selectedVersion) {
        val current = document.versions.getOrNull(document.selectedVersion)
        mutableStateOf(current?.templateId?.let(NoteTemplates::byId)?.id ?: GENERIC_TEMPLATE)
    }
    var viewedVersion by remember(document.id, document.selectedVersion, document.versions.size) {
        mutableIntStateOf(document.selectedVersion.coerceIn(0, document.versions.lastIndex.coerceAtLeast(0)))
    }
    val version = document.versions.getOrNull(viewedVersion)
    val older = viewedVersion != document.selectedVersion
    var editingIndex by remember(document.id, version) { mutableStateOf<Int?>(null) }
    var showMarkdown by remember(document.id) { mutableStateOf(false) }

    PersonalNotes(
        id = document.id,
        source = document.myNotes,
        onChange = onSaveMyNotes,
        listState = notesListState,
        modifier = modifier,
        footer = {
            if (destination != null) NotesFooter(
                destination = destination.label,
                hasVersion = version != null,
                needsReview = document.notesNeedReview,
                busy = snapshot.notesProgress != null,
                onGenerate = {
                    onGenerate(templateId, thinking)
                    thinking = null
                }
            )
        }
    ) {
        if (destination != null) {
            item { TemplatePicker(templateId, destination.disclosure) { templateId = it } }
            item { ThinkingPicker(snapshot, Role.NOTES, thinking) { thinking = it } }
            snapshot.notesProgress?.let { progress ->
                item { GenerationStatusCard(progress, onCancel) }
            }
        }
        if (document.versions.size > 1) {
            item {
                VersionPicker(
                    versions = document.versions,
                    selected = document.selectedVersion,
                    viewed = viewedVersion,
                    onView = { viewedVersion = it },
                    onRestore = onRestoreVersion
                )
            }
        }
        if (version != null) {
            generatedNotes(
                version = version,
                index = index,
                profiles = snapshot.profiles,
                older = older,
                onCitation = onCitation,
                onEdit = { editingIndex = it }
            )
        }
        meetingFileNote(document, showMarkdown) { showMarkdown = !showMarkdown }
    }

    BulletEditHost(
        editingIndex = editingIndex,
        version = version,
        onSave = onEditBullet,
        onClose = { editingIndex = null }
    )
}

@Composable
private fun NotesFooter(
    destination: String,
    hasVersion: Boolean,
    needsReview: Boolean,
    busy: Boolean,
    onGenerate: () -> Unit
) {
    val colors = KikuTheme.colors
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).background(colors.surfaceRaised).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            "AI notes · $destination",
            color = colors.inkMuted,
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.weight(1f)
        )
        QuietPrimaryButton(
            if (hasVersion) "Regenerate" else "Generate notes",
            onClick = onGenerate,
            enabled = !busy,
            modifier = Modifier.testTag(if (needsReview) "notes-review-regenerate" else "generate-notes")
        )
    }
}
