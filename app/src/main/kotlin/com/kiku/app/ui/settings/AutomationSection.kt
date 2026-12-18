package com.kiku.app.ui.settings

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.QuietToggleRow

/**
 * Two opt-in integrations, both off by default. Detection prompts and never records (ADR-0017); adb control
 * is a deliberate attack-surface widening and is described as such, not as a convenience.
 */
@Composable
fun AutomationSection(
    snapshot: AppSnapshot,
    onDetection: (Boolean) -> Unit,
    onExternalCommands: (Boolean) -> Unit
) {
    val colors = KikuTheme.colors
    SettingsHeading(
        title = "Automation", top = 4.dp,
        caption = "Both switches are opt-in. Kiku never starts a recording on a guess."
    )
    SettingsCard {
        QuietToggleRow(
            label = "Meeting prompts",
            checked = snapshot.meetingDetectionEnabled,
            onCheckedChange = onDetection,
            detail = "A notification offers Start when audio capture or a calendar event suggests a meeting. " +
                "It never auto-records, and a false positive is silent."
        )
        Text(
            "Detection uses an anonymous audio-capture signal, the foreground app and the calendar; it does " +
                "not read package names from AudioRecordingConfiguration.",
            color = colors.inkMuted,
            fontSize = 13.sp
        )
    }
    SettingsCard(Modifier.padding(top = 12.dp)) {
        QuietToggleRow(
            label = "External adb commands",
            checked = snapshot.externalCommandsEnabled,
            onCheckedChange = onExternalCommands,
            detail = "Allows an adb broadcast to start or stop a meeting. Off by default: anyone with adb " +
                "access to this unlocked device could trigger it."
        )
    }
}
