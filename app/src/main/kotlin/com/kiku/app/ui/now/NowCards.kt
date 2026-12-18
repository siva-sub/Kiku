package com.kiku.app.ui.now

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.controller.missingSpeechPack
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.ChipTone
import com.kiku.app.ui.components.QuietChip
import com.kiku.app.ui.formatDate
import com.kiku.app.ui.providerClassLabel
import com.kiku.core.SlotName
import com.kiku.pipeline.gateway.ProviderClass
import com.kiku.pipeline.gateway.ProviderReadiness
import com.kiku.pipeline.gateway.Role
import com.kiku.pipeline.session.SessionSummary

/** Only identify the speech route here. A local recognizer does not imply that every task is offline. */
@Composable
internal fun SpeechBadge(snapshot: AppSnapshot) {
    when (val speech = snapshot.providers.firstOrNull { it.role == Role.ASR }?.providerClass) {
        ProviderClass.ON_DEVICE -> QuietChip("On-device speech")
        ProviderClass.SYSTEM_RECOGNIZER -> QuietChip("Speech may use internet", tone = ChipTone.WARN)
        ProviderClass.LOCAL_SERVER -> QuietChip("Speech via local server", tone = ChipTone.WARN)
        ProviderClass.NETWORK -> QuietChip("Online speech", tone = ChipTone.WARN)
        ProviderClass.DEEPGRAM, ProviderClass.ELEVENLABS -> QuietChip(providerClassLabel(speech), tone = ChipTone.WARN)
        null -> Unit
    }
}

/** Keep a missing prerequisite actionable without filling Home with unrelated model counts. */
@Composable
internal fun MissingSpeechNotice(snapshot: AppSnapshot) {
    val speech = snapshot.providers.firstOrNull { it.role == Role.ASR } ?: return
    if (speech.configuration?.readiness is ProviderReadiness.NotReady) {
        Text("Finish speech setup in Settings → Setup & providers before recording.",
            color = KikuTheme.colors.warn, fontSize = 13.sp)
        return
    }
    val missing = snapshot.models.firstOrNull { row ->
        val slot = row.pack.slot
        (slot == SlotName.VAD || (slot == SlotName.LIVE_ASR && speech.providerClass == ProviderClass.ON_DEVICE)) &&
            row.pack.id == snapshot.selectedModels[slot.name] && !row.installed
    } ?: return
    Text(missingSpeechPack(missing.pack.displayName), color = KikuTheme.colors.warn, fontSize = 13.sp)
}

@Composable
fun SessionResumeRow(session: SessionSummary, onClick: () -> Unit) {
    val colors = KikuTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .testTag("last-session")
            .heightIn(min = 56.dp)
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                session.title,
                color = colors.ink,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                "${formatDate(session.startedAtMs)} · ${session.utteranceCount} lines",
                color = colors.inkMuted,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Text("Open", color = colors.info, fontWeight = FontWeight.Medium, fontSize = 14.sp)
    }
}
