package com.kiku.app.ui.now

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.kiku.app.controller.AppController
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.controller.offersKroko
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.QuietDivider
import com.kiku.app.ui.components.QuietRow
import com.kiku.app.ui.components.QuietSecondaryButton
import com.kiku.app.ui.components.QuietSurface
import com.kiku.app.ui.components.QuietTextAction
import com.kiku.app.ui.components.QuietToggleRow
import com.kiku.core.CaptureTier
import com.kiku.pipeline.gateway.ProviderClass
import com.kiku.pipeline.gateway.Role

private val AppSnapshot.localSpeech: Boolean
    get() = providers.any { it.role == Role.ASR && it.providerClass == ProviderClass.ON_DEVICE }

@Composable
internal fun ProcessingOptions(snapshot: AppSnapshot, controller: AppController, enabled: Boolean) {
    val role = snapshot.providers.firstOrNull { it.role == Role.SUGGESTIONS }
    val route = role?.let { com.kiku.app.ui.providerClassLabel(it.providerClass) } ?: "On device"
    QuietSurface {
        if (snapshot.aiEnabled && !snapshot.recordOnly) {
            QuietRow(title = "Live prompts · $route",
                detail = "Checks questions and blockers against recent speech. Change Live assistance in Settings.")
            QuietDivider()
        }
        QuietToggleRow(
            label = "Record only · queue AI",
            detail = if (snapshot.recordOnly) "No live models. Process each recording here when ready."
                else "Save audio first and transcribe later on this device.",
            checked = snapshot.recordOnly, onCheckedChange = controller::setRecordOnly,
            enabled = enabled, modifier = Modifier.testTag("record-only")
        )
        if (snapshot.aiEnabled && !snapshot.recordOnly) {
            QuietDivider()
            QuietToggleRow(
                label = "Automatic notes",
                detail = if (snapshot.autoNotes) "Starting another meeting stops automatic notes."
                    else "Run notes when you want them from the saved meeting.",
                checked = snapshot.autoNotes, onCheckedChange = controller::setAutoNotes,
                enabled = enabled, modifier = Modifier.testTag("auto-notes")
            )
        }
        snapshot.notesProgress?.let { progress ->
            QuietDivider()
            QuietRow(title = progress) {
                QuietTextAction("Stop notes", controller::cancelNotes, Modifier.testTag("now-cancel-notes"))
            }
        }
    }
}

@Composable
internal fun SpeechQueue(snapshot: AppSnapshot, controller: AppController, enabled: Boolean, open: (String) -> Unit) {
    val id = snapshot.queuedMeetings.firstOrNull() ?: return
    val meeting = snapshot.sessions.firstOrNull { it.sessionId == id } ?: return
    QuietSurface {
        Text("Transcription queue · ${snapshot.queuedMeetings.size}", color = KikuTheme.colors.ink,
            fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        val date = com.kiku.app.ui.formatDate(meeting.startedAtMs)
        QuietRow(title = "${meeting.title} · $date",
            detail = if (!snapshot.localSpeech) "Choose on-device speech first."
            else "Next recording · opens a new transcript version. Earlier turns are kept.",
            onClick = { open(id) })
        QuietSecondaryButton("Transcribe next on device", { controller.processQueuedSpeech(id) },
            Modifier.fillMaxWidth().testTag("queue-transcribe"), enabled = enabled && snapshot.localSpeech)
        QuietTextAction("Remove from queue · keep audio", { controller.removeQueuedSpeech(id) },
            Modifier.testTag("queue-remove"), enabled = enabled)
    }
}

@Composable
internal fun InputProcessing(
    snapshot: AppSnapshot, controller: AppController, enabled: Boolean, personal: Boolean, clearPersonal: () -> Unit
) {
    val dual = snapshot.captureTier != CaptureTier.MIC_ONLY
    val room = dual && snapshot.localSpeech && snapshot.roomRecovery
    QuietDivider()
    QuietToggleRow(
        label = "Room recovery",
        detail = when {
            !snapshot.localSpeech -> "Choose on-device speech to reduce phone echo."
            !dual -> "Choose a source with phone audio above. The mic alone has no playback reference."
            snapshot.recordOnly -> "Reduce phone speaker echo when you run this recording from the queue."
            else -> "Reduce phone speaker echo before transcribing the mic. Keeps both originals. Adds a short delay."
        },
        checked = room, onCheckedChange = { clearPersonal(); controller.setRoomRecovery(it) },
        enabled = enabled && dual && snapshot.localSpeech, modifier = Modifier.testTag("room-recovery")
    )
    EnvironmentSwitch(snapshot, controller, enabled, personal, room)
    if (snapshot.captureUi.communicationEffects && !room) {
        QuietDivider()
        QuietToggleRow("Android voice effects", true, controller::setCommunicationEffects, enabled = enabled,
            detail = "These can suppress room voices in the original. Turn off to preserve distant speech.")
    }
}

@Composable
private fun EnvironmentSwitch(
    snapshot: AppSnapshot, controller: AppController, enabled: Boolean, personal: Boolean, room: Boolean
) {
    QuietDivider()
    QuietToggleRow(
        label = "Environment · noise suppression",
        detail = when {
            room -> "Room recovery replaces noise suppression and Android voice effects."
            personal -> "Personal mic replaces environment processing for this meeting."
            snapshot.recordOnly -> "Record only skips live noise suppression."
            else -> "Reduce background noise with a local filter. Leave off for distant room voices."
        },
        checked = !room && !personal && !snapshot.recordOnly && snapshot.captureUi.noiseSuppression,
        enabled = enabled && !room && !personal && !snapshot.recordOnly,
        onCheckedChange = controller::setNoiseSuppression, modifier = Modifier.testTag("now-environment")
    )
}

@Composable
internal fun OverlapOptions(snapshot: AppSnapshot, controller: AppController, enabled: Boolean) {
    QuietDivider()
    QuietToggleRow(
        label = "Overlapping voices",
        detail = if (snapshot.overlapEnabled) "Try to recover two voices on one input. " +
            "If separation is uncertain, keep the original words."
        else "Skip separation. Enrolled voices still match on screened solo turns. Mic and phone stay separate.",
        checked = snapshot.overlapEnabled, onCheckedChange = controller::setOverlapEnabled,
        enabled = enabled, modifier = Modifier.testTag("overlap-enabled")
    )
    QuietDivider()
    if (snapshot.offersKroko) {
        com.kiku.app.ui.setup.KrokoChoice(snapshot, controller::setKrokoEnabled)
        QuietDivider()
        QuietRow(title = "Mandarin · VoxNexus",
            detail = "SenseVoice checks clear Mandarin turns. Mixed speech can stay on the regional model.")
        QuietDivider()
    }
}
