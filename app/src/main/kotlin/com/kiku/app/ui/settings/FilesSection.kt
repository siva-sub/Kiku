package com.kiku.app.ui.settings

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.QuietDivider
import com.kiku.app.ui.components.QuietPrimaryButton
import com.kiku.app.ui.components.QuietSecondaryButton
import com.kiku.app.ui.components.VoyageConsent
import com.kiku.app.ui.components.VoyagePermission
import com.kiku.app.ui.now.rememberAudioPicker
import com.kiku.app.ui.providerClassLabel
import com.kiku.core.SessionPhase
import com.kiku.pipeline.gateway.ProviderClass
import com.kiku.pipeline.gateway.Role
import com.kiku.pipeline.gateway.speechEndpoint

/**
 * SAF is the whole file surface: no broad storage permission, no private path in an intent. Folders keep
 * persistable read grants; imports hand the controller a real document URI.
 */
@Composable
fun FilesSection(
    snapshot: AppSnapshot,
    onChooseKnowledgeFolder: (Uri) -> Unit,
    onChooseNotesFolder: (Uri) -> Unit,
    onImportMeeting: (Uri) -> Unit,
    onRefreshKnowledge: () -> Unit,
    onIndexWithVoyage: (String?) -> Unit,
    onExport: (String) -> Unit
) {
    val context = LocalContext.current
    var notesFolderName by remember { mutableStateOf<String?>(null) }

    fun persist(uri: Uri) {
        runCatching {
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    val knowledgeLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        uri?.takeIf { snapshot.canUpdateKnowledge() }?.let {
            persist(it)
            onChooseKnowledgeFolder(it)
        }
    }
    val notesLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        uri?.let {
            persist(it)
            notesFolderName = it.lastPathSegment
            onChooseNotesFolder(it)
        }
    }
    val meetingLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(onImportMeeting)
    }

    Text(
        "Kiku can only open files and folders you choose.",
        color = KikuTheme.colors.inkMuted, style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.padding(top = 4.dp, bottom = 12.dp)
    )
    if (snapshot.aiEnabled) {
        KnowledgeCard(snapshot, onRefreshKnowledge, onIndexWithVoyage) { knowledgeLauncher.launch(null) }
        Spacer(Modifier.height(12.dp))
    }
    NotesFolderCard(notesFolderName) { notesLauncher.launch(null) }
    ImportCard(
        snapshot = snapshot,
        onImportAudio = rememberAudioPicker(),
        onImportMeeting = { meetingLauncher.launch(arrayOf("text/*", "application/octet-stream")) }
    )
    ExportCard(snapshot.document, onExport)
}

private fun AppSnapshot.canUpdateKnowledge(): Boolean = aiEnabled && !voyageIndexing &&
    liveSessionId == null && enrolment == null && !importingAudio &&
    (phase == SessionPhase.IDLE || phase == SessionPhase.DONE || phase == SessionPhase.FAILED)

@Composable
private fun KnowledgeCard(
    state: AppSnapshot, onRefresh: () -> Unit, onIndex: (String?) -> Unit, onChoose: () -> Unit
) {
    val colors = KikuTheme.colors
    val available = state.canUpdateKnowledge()
    var consent by remember(available, state.knowledgeLinked) { mutableStateOf(false) }
    SettingsCard {
        Text("Knowledge base", color = colors.ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Text(state.kbStatus, color = colors.inkMuted, fontSize = 13.sp)
        if (!state.knowledgeLinked) {
            Text("Choose a folder of .md or .txt files for local search in live suggestions and Ask. " +
                "Refresh on this phone after editing your files. Voyage AI is optional.",
                color = colors.inkMuted, fontSize = 13.sp)
        }
        QuietSecondaryButton(
            "Choose knowledge folder",
            onChoose, enabled = available,
            modifier = Modifier.fillMaxWidth().testTag("choose-knowledge-folder")
        )
        if (state.knowledgeLinked) {
            QuietSecondaryButton("Refresh on this phone", onRefresh, enabled = available,
                modifier = Modifier.fillMaxWidth().testTag("refresh-knowledge"))
            QuietDivider()
            Text("Voyage AI · optional", color = colors.ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Text("Send changed passages to Voyage for a separate search index. " +
                "Meetings still require your permission.", color = colors.inkMuted, fontSize = 13.sp)
            state.voyageStatus?.let { Text(it, color = colors.ink, fontSize = 13.sp) }
            QuietSecondaryButton(
                if (state.voyageIndexing) "Cancel Voyage indexing" else "Index with Voyage…",
                { if (state.voyageIndexing) onIndex(null) else consent = true },
                enabled = available || state.voyageIndexing,
                modifier = Modifier.fillMaxWidth().testTag("voyage-index")
            )
        }
        if (!available && !state.voyageIndexing) {
            Text("Update the folder after recording or processing ends.", color = colors.inkMuted, fontSize = 13.sp)
        }
    }
    if (consent) {
        VoyageConsent(VoyagePermission.INDEX_ONCE, onDismiss = { consent = false }) { key, _ -> onIndex(key) }
    }
}

@Composable
private fun NotesFolderCard(selectedName: String?, onChoose: () -> Unit) {
    val colors = KikuTheme.colors
    SettingsCard {
        Text("Notes folder", color = colors.ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Text(
            selectedName?.let { "Selected: $it" }
                ?: "Choose a destination for full meeting Markdown. Nothing is exported automatically.",
            color = colors.inkMuted,
            fontSize = 13.sp
        )
        QuietSecondaryButton(
            "Choose notes folder",
            onChoose,
            modifier = Modifier.fillMaxWidth().testTag("choose-notes-folder")
        )
    }
}

internal fun ProviderClass.importSpeechNotice(): String = when {
    this == ProviderClass.ON_DEVICE -> "Kiku transcribes audio on this device."
    speechEndpoint != null -> "Audio: ${providerClassLabel(this)}. Kiku asks for consent before uploading each file."
    else -> "Choose on-device speech, Deepgram or ElevenLabs in Setup & providers to import audio."
}

@Composable
private fun ImportCard(snapshot: AppSnapshot, onImportAudio: () -> Unit, onImportMeeting: () -> Unit) {
    val colors = KikuTheme.colors
    val speech = snapshot.providers.firstOrNull { it.role == Role.ASR }?.providerClass ?: ProviderClass.ON_DEVICE
    val canImport = !snapshot.reprocessing && (speech == ProviderClass.ON_DEVICE || speech.speechEndpoint != null)
    SettingsCard(Modifier.padding(top = 12.dp)) {
        Text("Import files", color = colors.ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Text(
            speech.importSpeechNotice(),
            color = if (speech == ProviderClass.ON_DEVICE) colors.inkMuted else colors.warn,
            fontSize = 13.sp
        )
        QuietSecondaryButton("Import audio", onImportAudio, enabled = canImport,
            modifier = Modifier.fillMaxWidth().testTag("import-audio"))
        QuietDivider()
        Text("Kiku reads openoats/v1 meeting files locally.", color = colors.inkMuted, fontSize = 13.sp)
        QuietSecondaryButton("Import meeting file", onImportMeeting,
            modifier = Modifier.fillMaxWidth().testTag("import-meeting"))
    }
}

@Composable
private fun ExportCard(document: com.kiku.app.controller.SessionDocument?, onExport: (String) -> Unit) {
    val colors = KikuTheme.colors
    SettingsCard(Modifier.padding(top = 12.dp)) {
        Text("Export", color = colors.ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        if (document == null) {
            Text(
                "Choose Export or share from a meeting’s actions to save a copy or share a file.",
                color = colors.inkMuted,
                fontSize = 13.sp
            )
        } else {
            Text(
                "Choose what to include when saving or sharing “${document.title}”.",
                color = colors.inkMuted,
                fontSize = 13.sp
            )
            QuietPrimaryButton(
                "Export open meeting",
                { onExport(document.id) },
                modifier = Modifier.fillMaxWidth().testTag("export-meeting")
            )
        }
    }
}
