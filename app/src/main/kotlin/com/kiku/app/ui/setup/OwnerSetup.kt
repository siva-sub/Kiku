package com.kiku.app.ui.setup

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.kiku.app.controller.AppController
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.EnrolSpeakerDialog
import com.kiku.app.ui.components.QuietTextAction
import com.kiku.app.ui.settings.EnrolmentProgressDialog
import com.kiku.core.SlotName

@Composable
internal fun OwnerSetup(controller: AppController, snapshot: AppSnapshot, permission: Boolean) {
    if (!snapshot.aiEnabled) return
    val profile = snapshot.profiles.firstOrNull { it.isOwner }
    val ready = setOf(SlotName.SPEAKER_EMBEDDING, SlotName.VAD).all { slot ->
        snapshot.models.any { it.installed && it.pack.slot == slot }
    }
    var open by remember { mutableStateOf(false) }
    if (profile != null) {
        Text("Your voice: ${profile.displayName}", color = KikuTheme.colors.ink)
    } else if (permission && ready) {
        QuietTextAction("Set up my voice for personal prompts (optional)", onClick = { open = true })
        if (open) EnrolSpeakerDialog(
            onEnrol = { name, owner -> open = false; controller.enrolSpeaker(name, owner) },
            onDismiss = { open = false }, defaultOwner = true
        )
    }
    snapshot.enrolment?.let { EnrolmentProgressDialog(it, controller::cancelEnrolment) }
    snapshot.error?.let { Text(it, color = KikuTheme.colors.error) }
}
