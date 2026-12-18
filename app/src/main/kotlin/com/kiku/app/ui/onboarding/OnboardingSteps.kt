package com.kiku.app.ui.onboarding

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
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
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.ChipTone
import com.kiku.app.ui.components.PermissionRow
import com.kiku.app.ui.components.PermissionState
import com.kiku.app.ui.components.QuietChip
import com.kiku.app.ui.components.QuietPrimaryButton
import com.kiku.app.ui.components.QuietSurface
import com.kiku.app.ui.components.QuietToggleRow

@Composable
fun ConsentStep(onAcknowledge: () -> Unit) {
    val colors = KikuTheme.colors
    var acknowledged by remember { mutableStateOf(false) }
    QuietSurface(Modifier.testTag("consent-card")) {
        QuietChip("Recording consent", tone = ChipTone.WARN)
        Spacer(Modifier.height(8.dp))
        Text(
            "Many jurisdictions require all-party consent before recording a conversation.",
            color = colors.ink,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(Modifier.height(8.dp))
        Text(
            "Kiku records the microphone and, when you choose it, app audio. By using Kiku you acknowledge that:",
            color = colors.inkMuted,
            fontSize = 14.sp
        )
        Spacer(Modifier.height(8.dp))
        ConsentBullet("You are responsible for obtaining any consent required by law before recording.")
        ConsentBullet("You will comply with the recording and wiretapping laws that apply to you.")
        ConsentBullet("The developers accept no liability for an unlawful recording.")
        Spacer(Modifier.height(12.dp))
        QuietToggleRow(
            label = "I understand and accept these obligations",
            checked = acknowledged,
            onCheckedChange = { acknowledged = it }
        )
        Spacer(Modifier.height(12.dp))
        QuietPrimaryButton(
            "I agree and continue",
            onClick = onAcknowledge,
            enabled = acknowledged,
            modifier = Modifier.testTag("consent-agree")
        )
    }
}

@Composable
fun PermissionsStep(
    microphone: PermissionState,
    notifications: PermissionState,
    onContinue: () -> Unit
) {
    val colors = KikuTheme.colors
    QuietSurface(Modifier.testTag("permissions-card")) {
        Text("Before your first meeting", color = colors.ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(4.dp))
        Text(
            "The microphone is required to record. Notifications are how the ongoing session stays stoppable " +
                "from outside the app.",
            color = colors.inkMuted,
            fontSize = 13.sp
        )
    }
    Spacer(Modifier.height(12.dp))
    PermissionRow(
        title = "Microphone",
        why = "Captures your side of the meeting. Required for any recording.",
        state = microphone,
        required = true
    )
    Spacer(Modifier.height(12.dp))
    PermissionRow(
        title = "Notifications",
        why = "Shows the ongoing-session control. Recording still works without it, less visibly.",
        state = notifications,
        required = false
    )
    Spacer(Modifier.height(16.dp))
    QuietSurface {
        Text("How capture works", color = colors.ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(4.dp))
        Text(
            "The microphone is always you. To hear the other side, choose Microphone + playback before starting; " +
                "Android asks for screen-capture consent once per session. Playback stops if you lock the screen.",
            color = colors.inkMuted,
            fontSize = 13.sp
        )
        Spacer(Modifier.height(4.dp))
        Text(
            "Kiku works on this device by default. If you choose a cloud provider in Settings, " +
                "Kiku asks before sharing meeting content.",
            color = colors.inkMuted,
            fontSize = 13.sp
        )
    }
    Spacer(Modifier.height(16.dp))
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        QuietPrimaryButton(
            "Continue to models",
            onClick = onContinue,
            modifier = Modifier.testTag("onboarding-continue")
        )
        Text(
            if (microphone.granted) {
                "Microphone granted. You can start from Now."
            } else {
                "You can browse saved sessions without the microphone; recording will ask again."
            },
            color = colors.inkMuted,
            fontSize = 12.sp
        )
    }
}

@Composable
private fun ConsentBullet(text: String) {
    Text("•  $text", color = KikuTheme.colors.inkMuted, fontSize = 13.sp)
}
