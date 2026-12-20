package com.kiku.app.ui.now

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiku.app.controller.MeetingLanguage
import com.kiku.app.controller.QualityOverlap
import com.kiku.app.controller.languageSummary
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.QuietDivider
import com.kiku.app.ui.components.QuietPrimaryButton
import com.kiku.app.ui.components.QuietRadioOption
import com.kiku.app.ui.components.QuietRow
import com.kiku.app.ui.components.QuietSheet
import com.kiku.app.ui.components.QuietToggleRow

@Composable
internal fun MeetingSpeechRows(
    languages: Set<MeetingLanguage>,
    onPick: () -> Unit,
    fastOverlap: Boolean?,
    onFastOverlapChange: (Boolean) -> Unit
) {
    val colors = KikuTheme.colors
    QuietRow(
        title = "Meeting languages",
        detail = if (languages.isEmpty()) "Auto · Detect as people speak" else languageSummary(languages),
        onClick = onPick,
        modifier = Modifier.testTag("meeting-languages-row")
    ) {
        Text("Change", color = colors.info, fontSize = 14.sp, fontWeight = FontWeight.Medium)
    }
    if (fastOverlap != null) {
        QuietDivider()
        QuietToggleRow(
            label = "Fast overlap · short clips",
            detail = if (fastOverlap) "DiariZen checks timing. Try Conv-TasNet before SepFormer. Noncommercial only."
                else "Use SepFormer directly. This can take longer.",
            checked = fastOverlap,
            onCheckedChange = onFastOverlapChange,
            modifier = Modifier.testTag("fast-overlap")
        )
        if (fastOverlap && com.kiku.app.BuildConfig.AUDIO_QUALITY) {
            val app = LocalContext.current.applicationContext
            var quality by remember(app) { mutableStateOf(QualityOverlap.enabled(app)) }
            QuietDivider()
            QuietToggleRow(
                label = "Precise overlap · FLA",
                detail = "Try FLA before fast separation for short overlaps. Slower. " +
                    "iic · CC BY-NC 4.0 · noncommercial academic research only. No voice identification.",
                checked = quality,
                onCheckedChange = { quality = it; QualityOverlap.select(app, it) },
                modifier = Modifier.testTag("quality-overlap")
            )
        }
    }
}

/** Dismissing the sheet leaves the last saved selection intact. Clearing the last check means Auto. */
@Composable
internal fun MeetingLanguagesSheet(
    current: Set<MeetingLanguage>,
    amberNet: Boolean?,
    onSave: (Set<MeetingLanguage>, Boolean?) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = KikuTheme.colors
    var selected by remember(current) { mutableStateOf(current) }
    var checkLanguage by remember(amberNet) { mutableStateOf(amberNet) }
    var expanded by remember { mutableStateOf(false) }
    QuietSheet(
        title = "Meeting languages", onDismiss = onDismiss,
        fraction = 0.82f, expanded = expanded, onExpandedChange = { expanded = it },
        modifier = Modifier.testTag("meeting-languages-sheet")
    ) {
        Text(
            "Choose the languages you expect. Kiku loads their models when the meeting starts " +
                "and can still switch to other languages as people speak.",
            color = colors.inkMuted, fontSize = 14.sp
        )
        Spacer(Modifier.height(8.dp))
        QuietRadioOption(
            label = "Auto", detail = "Load models only as needed.", selected = selected.isEmpty(),
            onSelect = { selected = emptySet() }, modifier = Modifier.testTag("meeting-languages-auto")
        )
        QuietDivider()
        MeetingLanguage.entries.forEach { language ->
            val checked = language in selected
            Row(
                Modifier.fillMaxWidth().heightIn(min = 52.dp)
                    .testTag("meeting-language-${language.code}")
                    .toggleable(value = checked, role = Role.Checkbox) { enabled ->
                        selected = if (enabled) selected + language else selected - language
                    }
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Checkbox(checked, onCheckedChange = null)
                Spacer(Modifier.width(12.dp))
                Text(language.label, color = colors.ink, fontWeight = FontWeight.Medium, fontSize = 15.sp)
            }
        }
        Spacer(Modifier.height(12.dp))
        checkLanguage?.let { enabled ->
            QuietDivider()
            QuietToggleRow(
                label = "AmberNet language check",
                detail = "Double-check uncertain speech on this device before finalizing the text.",
                checked = enabled,
                onCheckedChange = { checkLanguage = it },
                modifier = Modifier.testTag("ambernet-language-check")
            )
        }
        Spacer(Modifier.height(12.dp))
        QuietPrimaryButton(
            label = "Save languages", onClick = { onSave(selected, checkLanguage); onDismiss() },
            modifier = Modifier.fillMaxWidth().testTag("meeting-languages-save")
        )
    }
}
