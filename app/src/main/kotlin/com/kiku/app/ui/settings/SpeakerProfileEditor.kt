package com.kiku.app.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.kiku.app.controller.ProfileSample
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.QuietPrimaryButton
import com.kiku.app.ui.components.QuietSheet
import com.kiku.app.ui.components.QuietTextField
import com.kiku.app.ui.session.VoiceSampleButton
import com.kiku.core.SpeakerProfile

/** Metadata edits never create or retrain a voiceprint. */
@Composable
internal fun SpeakerProfileEditor(
    profile: SpeakerProfile,
    canListen: Boolean,
    sample: suspend () -> ProfileSample?,
    onSave: (String, Set<String>) -> Unit,
    onDismiss: () -> Unit
) {
    var name by remember(profile.id) { mutableStateOf(profile.displayName) }
    var tagsText by remember(profile.id) { mutableStateOf(profile.tags.sorted().joinToString(", ")) }
    val tags = tagsText.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
    val validName = name.trim().isNotEmpty() && name.trim().length <= 120 && name.none { it in "*:[]\r\n" }
    val validTags = tags.size <= 32 && tags.all { it.length <= 40 && '\r' !in it && '\n' !in it }
    QuietSheet(title = "Edit speaker profile", onDismiss = onDismiss, expanded = true, footer = {
        QuietPrimaryButton("Save profile", { onSave(name.trim(), tags) }, enabled = validName && validTags,
            modifier = Modifier.fillMaxWidth().testTag("speaker-profile-save"))
    }) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            VoiceSampleButton(canListen, sample)
            QuietTextField(name, { name = it }, "Name", modifier = Modifier.testTag("speaker-profile-name"))
            QuietTextField(tagsText, { tagsText = it }, "Tags, separated by commas",
                modifier = Modifier.testTag("speaker-profile-tags"))
            Text("Editing this profile won’t change the voiceprint or names in past meetings.",
                color = KikuTheme.colors.inkMuted, style = MaterialTheme.typography.bodySmall)
        }
    }
}
