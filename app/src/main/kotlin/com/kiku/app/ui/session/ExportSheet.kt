package com.kiku.app.ui.session

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kiku.app.controller.AppController
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.files.ExportFormat
import com.kiku.app.files.ExportOptions
import com.kiku.app.files.ExportSource
import com.kiku.app.files.ExportStatus
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.QuietError
import com.kiku.app.ui.components.QuietPrimaryButton
import com.kiku.app.ui.components.QuietRadioOption
import com.kiku.app.ui.components.QuietSecondaryButton
import com.kiku.app.ui.components.QuietSheet
import com.kiku.app.ui.components.QuietSuccess
import com.kiku.app.ui.components.QuietTextAction
import com.kiku.app.ui.components.QuietToggleRow

/** One sheet for the library, detail and settings. Saving never also opens the share sheet. */
@Composable
internal fun ExportHost(controller: AppController, snapshot: AppSnapshot) {
    val source = snapshot.pendingExport ?: return
    if (source.status == ExportStatus.SAVED) {
        QuietSuccess("File saved", Modifier.background(KikuTheme.colors.surfaceRaised), controller::dismissExport)
    } else {
        key(source.sessionId) { ExportSheet(controller, source) }
    }
}

@Composable
private fun ExportSheet(controller: AppController, source: ExportSource) {
    val initial = if (source.hasTranscript) ExportFormat.TEXT else ExportFormat.MEETING
    var format by rememberSaveable { mutableStateOf(initial) }
    var speakers by rememberSaveable { mutableStateOf(false) }
    var stamps by rememberSaveable { mutableStateOf(false) }
    var expanded by rememberSaveable { mutableStateOf(false) }
    val options = when (format) {
        ExportFormat.TEXT, ExportFormat.MARKDOWN -> ExportOptions(format, speakers, stamps)
        ExportFormat.SRT -> ExportOptions(format, speakers)
        else -> ExportOptions(format)
    }
    val colors = KikuTheme.colors
    QuietSheet(
        title = "Export", onDismiss = controller::dismissExport, fraction = 0.9f,
        expanded = expanded, onExpandedChange = { expanded = it }, modifier = Modifier.testTag("export-sheet")
    ) {
        Text(source.title, color = colors.inkMuted, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (source.status == ExportStatus.WRITING) {
            Text("Preparing file…", color = colors.ink)
            return@QuietSheet
        }
        FormatChoices(source, format) { format = it }
        if (format.isTranscript) {
            QuietToggleRow("Speaker labels", speakers, { speakers = it }, Modifier.testTag("export-speakers"))
            if (format != ExportFormat.SRT) {
                QuietToggleRow("Timestamps", stamps, { stamps = it }, Modifier.testTag("export-timestamps"))
            }
        }
        Text(exportDisclosure(options), color = colors.inkMuted, style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(16.dp))
        if (source.status == ExportStatus.FAILED) {
            QuietError("Could not export this file. Check available space or try another destination.")
        }
        ExportDestinations(controller, source, options)
    }
}

@Composable
private fun FormatChoices(source: ExportSource, selected: ExportFormat, choose: (ExportFormat) -> Unit) {
    @Composable
    fun choice(format: ExportFormat, label: String, tag: String) {
        QuietRadioOption(label, selected == format, { choose(format) }, Modifier.testTag("export-$tag"))
    }
    if (source.hasTranscript) {
        choice(ExportFormat.TEXT, "Plain text (.txt)", "text")
        choice(ExportFormat.MARKDOWN, "Transcript Markdown (.md)", "markdown")
        choice(ExportFormat.SRT, "Subtitles (.srt)", "srt")
    }
    source.audio?.let { choice(it, "Audio only (.${it.fileName.substringAfterLast('.')})", "audio") }
    choice(ExportFormat.MEETING, "Full meeting Markdown (.md)", "meeting")
}

private fun exportDisclosure(options: ExportOptions): String = when {
    options.format == ExportFormat.MEETING ->
        "Includes My notes, generated notes, participant names, meeting details and the timestamped transcript."
    options.format.isAudio ->
        "The original recording includes voices and speech removed from the transcript. No text or notes."
    else -> {
        val labels = if (options.speakerLabels) "Includes speaker names." else "Names spoken aloud stay in the text."
        val timing = if (options.format == ExportFormat.SRT) " Subtitles always include timing." else ""
        "Transcript only. No title or notes. $labels$timing"
    }
}

@Composable
private fun ExportDestinations(controller: AppController, source: ExportSource, options: ExportOptions) {
    val format = options.format
    var pickerUnavailable by remember { mutableStateOf(false) }
    // A delayed picker result must use the exact disclosure the reader saw, even after rotation.
    var pending by rememberSaveable { mutableStateOf<ExportOptions?>(null) }
    val requested = pending?.format ?: format
    val contract = remember(requested) { ActivityResultContracts.CreateDocument(requested.mimeType) }
    val save = rememberLauncherForActivityResult(contract) { uri ->
        val chosen = pending
        pending = null
        if (uri != null && chosen != null) controller.finishExport(source.sessionId, chosen, uri)
    }
    if (pickerUnavailable) QuietError("No system file picker is available to save a copy.")
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        QuietPrimaryButton(
            "Save as…",
            onClick = {
                pending = options
                try {
                    save.launch(format.fileName)
                } catch (_: ActivityNotFoundException) {
                    pending = null
                    pickerUnavailable = true
                }
            },
            enabled = pending == null,
            modifier = Modifier.weight(1f).testTag("export-save")
        )
        QuietSecondaryButton(
            "Share", onClick = { controller.finishExport(source.sessionId, options) },
            enabled = pending == null,
            modifier = Modifier.weight(1f).testTag("export-share"), icon = com.kiku.app.R.drawable.ic_share
        )
    }
    if (format == ExportFormat.MEETING && source.hasNotesFolder) {
        QuietTextAction(
            "Save to notes folder",
            onClick = { controller.finishExport(source.sessionId, options.copy(toNotesFolder = true)) },
            enabled = pending == null,
            modifier = Modifier.fillMaxWidth().testTag("export-notes-folder")
        )
    }
}
