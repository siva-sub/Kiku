package com.kiku.app.ui.session

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.kiku.app.audio.AudioVersion
import com.kiku.app.controller.MeetingLanguage
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.QuietDivider
import com.kiku.app.ui.components.QuietPrimaryButton
import com.kiku.app.ui.components.QuietRadioOption
import com.kiku.app.ui.components.QuietSecondaryButton
import com.kiku.app.ui.components.QuietSheet
import com.kiku.app.ui.formatDate
import com.kiku.app.ui.providerClassLabel
import com.kiku.pipeline.session.TranscriptVersion

/** The journal is oldest first. Show the latest first without renumbering a restored version. */
@Composable
internal fun TranscriptVersionsSheet(
    versions: List<TranscriptVersion>,
    rerun: TranscriptRerun,
    onRestore: (String) -> Unit,
    onRun: (MeetingLanguage?, AudioVersion) -> Unit,
    onDismiss: () -> Unit,
    restoreEnabled: Boolean = true
) {
    var expanded by remember { mutableStateOf(false) }
    var restoreIndex by remember(versions, restoreEnabled) { mutableStateOf<Int?>(null) }
    // A changed destination must be reviewed again, never inherit a pending on-device confirmation.
    var runOpen by remember(rerun, versions) { mutableStateOf(false) }
    val colors = KikuTheme.colors
    QuietSheet(
        title = "Transcript versions", onDismiss = onDismiss, fraction = 0.88f,
        expanded = expanded, onExpandedChange = { expanded = it },
        modifier = Modifier.testTag("transcript-versions").semantics { paneTitle = "Transcript versions" }
    ) {
        Text("Speech recognition: ${rerun.label}", style = MaterialTheme.typography.titleSmall, color = colors.ink)
        Text("Change in Settings → Setup & providers.", color = colors.inkMuted)
        if (rerun.unavailableReason == null) {
            QuietPrimaryButton(
                "Run again from audio", onClick = { runOpen = true },
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp)
            )
        } else {
            Text(rerun.unavailableReason, color = colors.inkMuted, modifier = Modifier.padding(top = 8.dp))
        }
        if (!restoreEnabled) Text("Finish the current task before restoring.", color = colors.inkMuted)
        if (versions.firstOrNull()?.current == false) {
            QuietSecondaryButton(
                "Restore original transcript", onClick = { restoreIndex = 0 }, enabled = restoreEnabled,
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp)
            )
        }
        val count = if (versions.size == 1) "1 saved version" else "${versions.size} saved versions"
        Text(count, style = MaterialTheme.typography.titleMedium, color = colors.ink,
            modifier = Modifier.padding(top = 20.dp, bottom = 8.dp).semantics { heading() })
        for (index in versions.indices.reversed()) {
            val version = versions[index]
            QuietDivider()
            VersionRow(version, index + 1, restoreEnabled) { restoreIndex = index }
        }
    }
    restoreIndex?.let { index ->
        val version = versions[index]
        RestoreTranscriptDialog(version, index + 1, onConfirm = {
            restoreIndex = null
            onDismiss()
            onRestore(version.id)
        }, onDismiss = { restoreIndex = null })
    }
    if (runOpen) {
        RerunTranscriptDialog(rerun, onConfirm = { language, audio ->
            runOpen = false
            onDismiss()
            onRun(language, audio)
        }, onDismiss = { runOpen = false })
    }
}

private val TranscriptRerun.label: String
    get() {
        val name = provider?.let(::providerClassLabel) ?: return "Not set"
        return if (model.isBlank()) name else "$name · $model"
    }

@Composable
private fun VersionRow(version: TranscriptVersion, number: Int, restoreEnabled: Boolean, onRestore: () -> Unit) {
    val colors = KikuTheme.colors
    Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            if (version.current) "Version $number · Current" else "Version $number",
            style = MaterialTheme.typography.titleMedium, color = if (version.current) colors.info else colors.ink,
            modifier = Modifier.semantics { heading() }
        )
        VersionSummary(version)
        if (!version.current) {
            QuietSecondaryButton("Restore version $number", onRestore, enabled = restoreEnabled)
        }
    }
}

@Composable
private fun VersionSummary(version: TranscriptVersion) {
    val colors = KikuTheme.colors
    val lines = if (version.lineCount == 1) "1 line" else "${version.lineCount} lines"
    Text(version.model.ifBlank { "Original" }, style = MaterialTheme.typography.titleSmall, color = colors.ink)
    Text("${formatDate(version.createdAtMs)} · $lines", color = colors.inkMuted)
    if (version.preview.isNotBlank()) Text(version.preview, color = colors.ink)
}

private const val PRESERVATION = "Your current transcript, including your edits, stays available to restore. " +
    "My notes won’t change."

@Composable
private fun RestoreTranscriptDialog(
    version: TranscriptVersion, number: Int, onConfirm: () -> Unit, onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Restore version $number?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                VersionSummary(version)
                Text("This becomes the current transcript. $PRESERVATION")
            }
        },
        confirmButton = { QuietPrimaryButton("Restore", onConfirm) },
        dismissButton = { QuietSecondaryButton("Cancel", onDismiss) },
        containerColor = KikuTheme.colors.surfaceRaised,
        titleContentColor = KikuTheme.colors.ink,
        textContentColor = KikuTheme.colors.inkMuted
    )
}

@Composable
private fun RerunTranscriptDialog(
    rerun: TranscriptRerun, onConfirm: (MeetingLanguage?, AudioVersion) -> Unit, onDismiss: () -> Unit
) {
    var language by remember { mutableStateOf<MeetingLanguage?>(null) }
    var audio by remember(rerun) { mutableStateOf(rerun.selectedAudio) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New transcript from audio?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(rerun.label, color = KikuTheme.colors.ink, style = MaterialTheme.typography.titleSmall)
                if (rerun.onDevice) {
                    Text("Audio stays on this device.")
                    if (rerun.audioChoices.size > 1) {
                        Column(Modifier.selectableGroup()) {
                            Text("Audio for this run", style = MaterialTheme.typography.titleSmall)
                            rerun.audioChoices.forEach { source ->
                                QuietRadioOption(source.label, audio == source, { audio = source })
                            }
                        }
                    } else Text("Source: Original audio")
                } else {
                    Text("Kiku asks for separate approval before sending the original recording, including speech " +
                        "removed from the transcript. No voiceprints are sent. Charges may apply.")
                }
                Text("The new version starts from audio without your text corrections. $PRESERVATION")
                Text("Kiku reuses speaker labels when the timing clearly matches. Review the labels afterward.")
                if (rerun.canChooseLanguage) RerunLanguage(language) { language = it }
            }
        },
        confirmButton = {
            QuietPrimaryButton(
                if (rerun.onDevice) "Create version" else "Review sharing",
                onClick = { onConfirm(language.takeIf { rerun.canChooseLanguage }, audio) }
            )
        },
        dismissButton = { QuietSecondaryButton("Cancel", onDismiss) },
        containerColor = KikuTheme.colors.surfaceRaised,
        titleContentColor = KikuTheme.colors.ink,
        textContentColor = KikuTheme.colors.inkMuted
    )
}

@Composable
private fun RerunLanguage(selected: MeetingLanguage?, onSelect: (MeetingLanguage?) -> Unit) {
    Column(Modifier.selectableGroup()) {
        Text("Language for this run", style = MaterialTheme.typography.titleSmall, color = KikuTheme.colors.ink)
        QuietRadioOption(
            "Auto", selected == null, { onSelect(null) }, detail = "Use for mixed languages, Malay or Tamil."
        )
        for (choice in listOf(MeetingLanguage.ENGLISH, MeetingLanguage.MANDARIN)) {
            QuietRadioOption("${choice.label} only", selected == choice, { onSelect(choice) })
        }
    }
}
