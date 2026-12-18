package com.kiku.app.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.controller.EnrolmentProgress
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.ChipTone
import com.kiku.app.ui.components.EnrolSpeakerDialog
import com.kiku.app.ui.components.QuietChip
import com.kiku.app.ui.components.QuietDivider
import com.kiku.app.ui.components.QuietPrimaryButton
import com.kiku.app.ui.components.QuietSecondaryButton
import com.kiku.app.ui.nameSourceLabel
import com.kiku.core.SpeakerProfile

/** Speaker profiles, the biometric statement, explicit enrolment and per-person deletion (ADR-0021). */
@Composable
fun PrivacySection(
    snapshot: AppSnapshot,
    onEnrol: (name: String, isOwner: Boolean) -> Unit,
    onDelete: (String) -> Unit,
    onChooseOwner: (String?) -> Unit,
    onEditProfile: (SpeakerProfile) -> Unit,
    onReEnrol: (String) -> Unit,
    onCancelEnrolment: () -> Unit
) {
    var enrolOpen by remember { mutableStateOf(false) }
    var replacing by remember { mutableStateOf<SpeakerProfile?>(null) }
    var deleteProfile by remember { mutableStateOf<SpeakerProfile?>(null) }
    BiometricStatement(onEnrol = { enrolOpen = true })
    Spacer(Modifier.height(12.dp))
    OwnerSelectionSummary(snapshot.profiles, onChooseOwner)
    ProfileList(snapshot.profiles, { deleteProfile = it }, onEditProfile, onChooseOwner, { replacing = it })
    if (enrolOpen || replacing != null) {
        val target = replacing
        EnrolSpeakerDialog(
            replacing = target,
            ownerExists = snapshot.profiles.any { it.isOwner },
            onEnrol = { name, isOwner ->
                if (target == null) onEnrol(name, isOwner) else onReEnrol(target.id.value)
                enrolOpen = false
                replacing = null
            },
            onDismiss = { enrolOpen = false; replacing = null }
        )
    }
    snapshot.enrolment?.let { EnrolmentProgressDialog(it, onCancelEnrolment) }
    deleteProfile?.let { profile ->
        AlertDialog(
            onDismissRequest = { deleteProfile = null },
            title = { Text("Delete ${profile.displayName}?") },
            text = {
                Text(
                    "This deletes the profile and all ${profile.enrolledSegments} enrolled voice segments derived " +
                        "from their audio. Past transcripts keep the name they showed at the time. " +
                            "This cannot be undone."
                )
            },
            confirmButton = {
                QuietPrimaryButton("Delete", {
                    onDelete(profile.id.value)
                    deleteProfile = null
                })
            },
            dismissButton = { QuietSecondaryButton("Cancel", { deleteProfile = null }) },
            containerColor = KikuTheme.colors.surfaceRaised,
            titleContentColor = KikuTheme.colors.ink,
            textContentColor = KikuTheme.colors.inkMuted
        )
    }
}

@Composable
internal fun EnrolmentProgressDialog(progress: EnrolmentProgress, onCancel: () -> Unit) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("Voice enrolment") },
        text = {
            Column {
                Text(progress.prompt, modifier = Modifier.testTag("enrol-prompt"))
                progress.micLevel?.let { level ->
                    Spacer(Modifier.height(16.dp))
                    Text("Microphone level", fontSize = 12.sp)
                    LinearProgressIndicator(
                        progress = { level.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                        color = KikuTheme.colors.live, trackColor = KikuTheme.colors.edge
                    )
                }
            }
        },
        confirmButton = {
            QuietSecondaryButton("Cancel enrolment", onCancel,
                modifier = Modifier.testTag("enrol-cancel"))
        },
        containerColor = KikuTheme.colors.surfaceRaised,
        titleContentColor = KikuTheme.colors.ink,
        textContentColor = KikuTheme.colors.inkMuted
    )
}

@Composable
private fun BiometricStatement(onEnrol: () -> Unit) {
    val colors = KikuTheme.colors
    SettingsCard {
        Text(
            "Voice data is biometric",
            color = colors.warn,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold
        )
        Text(
            "Voiceprints are stored encrypted at rest in this app's private storage. They are never exported, " +
                "never written into a meeting file, and never sent anywhere. Deleting a person deletes every " +
                "voiceprint and embedding derived from their audio. If you change the speaker model, " +
                "re-enrol each person to use it.",
            color = colors.inkMuted,
            fontSize = 13.sp
        )
        Text("Enrolment is explicit. There is no silent learning from meeting audio.",
            color = colors.ink, fontSize = 13.sp)
        Text("Automatic voice suggestions", color = colors.ink, fontWeight = FontWeight.SemiBold)
        Text("With AI on, look for “Remember” in the transcript after a meeting. " +
            "Kiku needs several clear turns from the same speaker. Listen and confirm permission before " +
            "leaving the meeting. Saved voices are matched automatically on this device.",
            color = colors.inkMuted, fontSize = 13.sp, modifier = Modifier.testTag("voice-suggestions-info"))
        QuietPrimaryButton(
            "Enrol a person",
            onClick = onEnrol,
            modifier = Modifier.fillMaxWidth().testTag("enrol-person")
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProfileList(
    profiles: List<SpeakerProfile>,
    onDelete: (SpeakerProfile) -> Unit,
    onEdit: (SpeakerProfile) -> Unit,
    onChooseOwner: (String?) -> Unit,
    onReEnrol: (SpeakerProfile) -> Unit
) {
    if (profiles.isEmpty()) {
        SettingsCard(Modifier.padding(top = 12.dp)) {
            Text("No voices enrolled", color = KikuTheme.colors.ink, fontSize = 15.sp)
            Text(
                "Without an enrolled owner, microphone speakers stay unverified. " +
                    "The first voice is never automatically you.",
                color = KikuTheme.colors.inkMuted,
                fontSize = 13.sp
            )
        }
        return
    }
    profiles.forEach { profile ->
        SettingsCard(Modifier.padding(top = 12.dp).testTag("profile-${profile.id.value}")) {
            Text(profile.displayName, color = KikuTheme.colors.ink, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            Text(
                "Name from ${nameSourceLabel(profile.nameSource)} · " +
                    if (profile.enrolledSegments >= 2) "${profile.enrolledSegments} enrolled segments" else "name only",
                color = KikuTheme.colors.inkMuted, fontSize = 12.sp
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                QuietChip(
                    if (profile.canBeIdentifiedByVoice) "voiceprint" else "not enrolled",
                    tone = if (profile.canBeIdentifiedByVoice) ChipTone.SUCCESS else ChipTone.NEUTRAL
                )
                if (profile.isOwner) QuietChip("You · selected owner", tone = ChipTone.INFO)
            }
            if (profile.tags.isNotEmpty()) Text(profile.tags.sorted().joinToString(" · "),
                color = KikuTheme.colors.inkMuted, fontSize = 12.sp)
            QuietSecondaryButton("Use as You", { onChooseOwner(profile.id.value) },
                enabled = profile.canBeIdentifiedByVoice && !profile.isOwner,
                modifier = Modifier.fillMaxWidth().testTag("owner-select-${profile.id.value}"))
            QuietSecondaryButton("Edit name and tags", { onEdit(profile) },
                modifier = Modifier.fillMaxWidth().testTag("profile-edit-${profile.id.value}"))
            QuietSecondaryButton("Re-enrol voice", { onReEnrol(profile) },
                modifier = Modifier.fillMaxWidth().testTag("profile-reenrol-${profile.id.value}"))
            QuietDivider()
            QuietSecondaryButton(
                "Delete person",
                onClick = { onDelete(profile) },
                modifier = Modifier.fillMaxWidth().testTag("delete-profile-${profile.id.value}")
            )
        }
    }
}
