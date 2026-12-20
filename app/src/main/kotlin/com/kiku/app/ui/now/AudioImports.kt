package com.kiku.app.ui.now

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.kiku.app.AUDIO_IMPORT_LIMIT
import com.kiku.app.controller.AppController
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.controller.MeetingLanguage
import com.kiku.app.controller.meetingSpeechOptions
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.QuietPrimaryButton
import com.kiku.app.ui.components.QuietSecondaryButton
import com.kiku.app.validatedAudioFiles
import com.kiku.pipeline.gateway.ProviderClass
import com.kiku.pipeline.gateway.Role
import com.kiku.pipeline.gateway.speechEndpoint

/** A null list represents an unreadable request, not a cancelled picker. Each delivery has its own identity. */
internal class PendingAudio(val files: List<Uri>?)

/** Both entry points share the activity's prompt. Survive rotation, but never persist a temporary grant. */
internal class AudioImports : ViewModel() {
    var pickerRequested by mutableStateOf(false)
    var pending by mutableStateOf<PendingAudio?>(null)
        private set

    fun offer(files: List<Uri>?) {
        pending = PendingAudio(files?.validatedAudioFiles())
    }

    fun dismiss(request: PendingAudio) {
        if (pending === request) pending = null
    }

    fun confirm(
        request: PendingAudio, controller: AppController, language: MeetingLanguage? = null, hasGrant: (Uri) -> Boolean
    ) {
        val files = request.files ?: return
        if (pending !== request || controller.state.value.importGate(files.size) != ImportGate.READY) return
        if (!files.all(hasGrant)) return offer(null)
        pending = null
        if (language == null) controller.importAudioFiles(files) else controller.importAudioFiles(files, language)
    }
}

/** Both Now and the progress screen use the same picker, even if the active import finishes mid-selection. */
@Composable
internal fun rememberAudioPicker(): () -> Unit {
    val imports: AudioImports = viewModel()
    return remember(imports) { { imports.pickerRequested = true } }
}

/** Hosted above the current tab so a share delivered to an already open activity is never hidden. */
@Composable
internal fun AudioImportDialog(
    controller: AppController,
    hasGrant: (Uri) -> Boolean,
    imports: AudioImports = viewModel()
) {
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { files ->
        if (files.isNotEmpty()) imports.offer(files)
    }
    if (imports.pickerRequested) {
        LaunchedEffect(imports) {
            imports.pickerRequested = false
            picker.launch(arrayOf("audio/*"))
        }
    }
    val request = imports.pending ?: return
    val snapshot by controller.state.collectAsStateWithLifecycle()
    val count = request.files?.size ?: 1
    val gate = snapshot.importGate(count)
    if (gate == ImportGate.SETUP) return
    val dismiss = { imports.dismiss(request) }
    key(request) {
        KikuTheme {
            when {
                gate == ImportGate.BUSY -> ImportNotice(
                    "Import unavailable",
                    "Finish the current recording or processing task, then share again or use Import audio on Now.",
                    dismiss
                )
                request.files == null -> ImportNotice(
                    "Can’t open audio",
                    "Share up to $AUDIO_IMPORT_LIMIT audio files with read access, or use Import audio on Now.",
                    dismiss
                )
                gate == ImportGate.LIMIT -> ImportNotice(
                    "Not enough room in the queue",
                    "The queue can hold $AUDIO_IMPORT_LIMIT waiting files. Available slots: ${snapshot.importSlots}.",
                    dismiss
                )
                else -> ConfirmAudio(count, snapshot, { imports.confirm(request, controller, it, hasGrant) }, dismiss)
            }
        }
    }
}

@Composable
private fun ConfirmAudio(
    count: Int, current: AppSnapshot, onConfirm: (MeetingLanguage?) -> Unit, dismiss: () -> Unit
) {
    var language by rememberSaveable { mutableStateOf<MeetingLanguage?>(null) }
    var menu by remember { mutableStateOf(false) }
    val target = current.providers.firstOrNull { it.role == Role.ASR }?.providerClass ?: ProviderClass.ON_DEVICE
    val local = target == ProviderClass.ON_DEVICE
    val canChooseLanguage = local && meetingSpeechOptions(current) != null
    val selected = if (current.importingAudio) current.importLanguage else language
    val label = selected?.label?.let { "$it only" } ?: "Auto · mixed languages"
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(if (count == 1) "Import audio?" else "Import $count recordings?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(if (local) "Each file becomes a separate meeting on this device."
                    else if (target.speechEndpoint != null) "Online: ${target.speechEndpoint}. Each file requires " +
                        "separate approval. Files over ten minutes use multiple requests; speaker numbers restart " +
                        "per request. Charges may apply." else "Choose on-device, Deepgram or ElevenLabs for files.")
                Text(
                    "Imports can continue in the background. Keep the originals accessible until they finish. " +
                    "Only import recordings you have permission to use.")
                if (!canChooseLanguage) return@Column
                if (current.importingAudio) Text("Queue language: $label") else Box {
                    TextButton(onClick = { menu = true }) { Text("Language: $label ▾") }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        for (option in listOf(null, MeetingLanguage.ENGLISH, MeetingLanguage.MANDARIN)) {
                            DropdownMenuItem(
                                text = { Text(option?.label?.let { "$it only" } ?: "Auto · mixed languages") },
                                onClick = { language = option; menu = false }
                            )
                        }
                    }
                }
                Text(if (selected == null) "Use Auto for Malay, Tamil or language switches."
                    else "Faster for single-language files. Other languages may be missed.")
            }
        },
        confirmButton = {
            if (local || target.speechEndpoint != null) {
                QuietPrimaryButton(if (current.importingAudio) "Add to queue" else "Import",
                    { onConfirm(selected.takeIf { canChooseLanguage }) })
            }
        },
        dismissButton = { QuietSecondaryButton("Cancel", dismiss) }
    )
}

@Composable
private fun ImportNotice(title: String, message: String, dismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(title) },
        text = { Text(message) },
        confirmButton = { QuietPrimaryButton("OK", dismiss) },
        containerColor = KikuTheme.colors.surfaceRaised
    )
}
