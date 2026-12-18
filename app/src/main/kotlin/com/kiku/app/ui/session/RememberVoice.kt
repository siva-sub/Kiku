package com.kiku.app.ui.session

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.kiku.app.controller.AppController
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.controller.ProfileSample
import com.kiku.app.controller.SessionDocument
import com.kiku.app.controller.VoiceHint
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.QuietTextField
import com.kiku.app.ui.components.QuietToggleRow
import com.kiku.core.SpeakerLabel

@Composable
internal fun VoiceReview(
    snapshot: AppSnapshot, document: SessionDocument, controller: AppController, pause: () -> Unit = {}
) {
    if (!snapshot.aiEnabled || snapshot.liveSessionId != null) return
    val hint = snapshot.voiceHints.firstOrNull { item ->
        item.sessionId == document.id && document.transcript.any {
            it.id == item.exampleId && it.speaker == item.speaker && !it.hiddenByUser
        }
    } ?: return
    var review by remember(hint) { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { review = true }, modifier = Modifier.weight(1f).testTag("review-voice")) {
            Text("Remember ${hint.speaker.display} next time?")
        }
        TextButton(onClick = { controller.dismissVoiceHint(hint) }) { Text("Skip", color = KikuTheme.colors.inkMuted) }
    }
    if (review) {
        val example = document.transcript.first { it.id == hint.exampleId }
        val audio = document.audioFile?.takeIf { it.isFile && example.endMs > example.startMs &&
            document.transcript.none { other -> other.id != example.id &&
                other.startMs < example.endMs && other.endMs > example.startMs }
        }?.let { ProfileSample(it, example.startMs, minOf(example.endMs, example.startMs + 5_000L)) }
        VoiceConsent(hint, "${example.stamp} · ${example.displayText.take(125)}", audio, pause,
            hint.speaker is SpeakerLabel.Local && snapshot.profiles.none { it.isOwner },
            onSave = { name, owner -> controller.rememberSpeaker(hint, name, owner); review = false },
            onDismiss = { review = false })
    }
}

@Composable
private fun VoiceConsent(
    hint: VoiceHint, example: String, audio: ProfileSample?, pause: () -> Unit,
    allowOwner: Boolean, onSave: (String, Boolean) -> Unit, onDismiss: () -> Unit
 ) {
    var name by remember(hint) { mutableStateOf("") }
    var owner by remember(hint) { mutableStateOf(false) }
    var allowed by remember(hint) { mutableStateOf(false) }
    val valid = name.trim().length in 1..120 && name.none { it in "*:[]\r\n" }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text("Remember ${hint.speaker.display}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(example)
                if (audio != null) VoiceSampleButton(true) { pause(); audio }
                else Text("No isolated sample available", Modifier.testTag("voice-review-audio-unavailable"))
                Text("Use ${hint.count} clear turns (${hint.speechMs / 1000}s) to recognize this voice in future " +
                    "meetings. The voiceprint stays encrypted on this device. You can delete it in Speakers.",
                    modifier = Modifier.padding(vertical = 12.dp))
                QuietTextField(name, { name = it }, "Name", modifier = Modifier.testTag("voice-name"))
                if (allowOwner) QuietToggleRow("This is my voice", owner, { owner = it },
                    detail = "Identify me as the recorder for live prompts.")
                QuietToggleRow("I have permission to save this voice", allowed, { allowed = it })
                Text("Saving also labels this speaker’s turns in this meeting.")
            }
        },
        confirmButton = {
            TextButton(enabled = allowed && valid, onClick = { onSave(name.trim(), owner) }) { Text("Save voice") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
