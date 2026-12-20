package com.kiku.app.ui.live

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiku.app.controller.AppController
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.AppNotice
import com.kiku.app.ui.components.QuietIconAction
import com.kiku.app.ui.components.QuietTextAction
import com.kiku.app.ui.components.RenameSpeakerDialog
import com.kiku.app.ui.phaseLabel
import com.kiku.core.Utterance

/**
 * The transcript destination while recording. The shell owns the shared 64 dp peek, 88 dp dock and 55 %
 * suggestion sheet, so this pane never draws a second one; Ask is a call back into that shared sheet.
 */
@Composable
fun LiveTranscriptPane(
    controller: AppController,
    snapshot: AppSnapshot,
    onRequestLeave: () -> Unit,
    onOpenAsk: () -> Unit,
    modifier: Modifier = Modifier
) {
    var renameLine by remember { mutableStateOf<Utterance?>(null) }
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(KikuTheme.colors.surface)
            .testTag("live-screen")
    ) {
        if (snapshot.importingAudio) {
            Text(if (snapshot.reprocessing) "New transcript" else "Audio import",
                color = KikuTheme.colors.ink, modifier = Modifier.padding(16.dp),
                fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        } else LiveTopBar(snapshot, onRequestLeave, onOpenAsk)
        AppNotice(snapshot, Modifier.padding(horizontal = 16.dp, vertical = 4.dp), controller::refresh)
        if (!snapshot.importingAudio) LiveMicRoute(Modifier.padding(horizontal = 16.dp))
        SpeechDetails(snapshot)
        if (!snapshot.speechQueued) {
            // Share one row even with large fonts. The recording dock stays outside this scroll area.
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically) {
                if (snapshot.canQueueSpeech) {
                    val compact = snapshot.knowledgeLinked && snapshot.searchAvailable != null
                    QuietTextAction(if (compact) "Pause AI" else "Pause AI · transcribe later",
                        controller::queueCurrentSpeech, Modifier.testTag("queue-current-speech"))
                }
                LiveVoyageConsent(snapshot, controller::setVoyage)
                LiveWebConsent(snapshot, controller)
            }
        } else {
            Text("AI paused · audio saved as you record. Process it later from Now.",
                modifier = Modifier.padding(horizontal = 16.dp), color = KikuTheme.colors.info)
        }
        snapshot.finalProgress?.let { progress ->
            LinearProgressIndicator(
                progress = { progress.coerceIn(0.0, 1.0).toFloat() },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .testTag("final-pass-progress"),
                color = KikuTheme.colors.live,
                trackColor = KikuTheme.colors.edge
            )
        }
        Box(Modifier.weight(1f)) {
            LiveTranscript(snapshot) { renameLine = it }
        }
    }
    renameLine?.let { line ->
        RenameSpeakerDialog(
            speaker = line.speaker,
            onRename = { name ->
                snapshot.liveSessionId?.let { controller.renameSpeaker(it, line.speaker.storageKey, name) }
                renameLine = null
            },
            onDismiss = { renameLine = null }
        )
    }
}

@Composable
private fun LiveTopBar(snapshot: AppSnapshot, onRequestLeave: () -> Unit, onOpenAsk: () -> Unit) {
    val colors = KikuTheme.colors
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.width(8.dp).height(8.dp).clip(CircleShape).background(colors.live))
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text("Live meeting", color = colors.ink, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            Text(
                when {
                    snapshot.paused -> "Paused"
                    snapshot.muted -> "Microphone muted"
                    else -> snapshot.speechBacklog ?: phaseLabel(snapshot.phase)
                },
                color = colors.inkMuted, fontSize = 12.sp, lineHeight = 16.sp
            )
        }
        if (snapshot.aiEnabled && !snapshot.speechQueued) {
            QuietIconAction("Ask about this meeting", onOpenAsk, icon = com.kiku.app.R.drawable.ic_chat)
        }
        QuietTextAction("Leave", onRequestLeave)
    }
}

@Composable
private fun SpeechDetails(snapshot: AppSnapshot) {
    val label = snapshot.lastDecoder?.let { "Last turn · $it" }
    val prompt = when {
        snapshot.speechQueued || !snapshot.aiEnabled || snapshot.importingAudio -> null
        snapshot.pendingEgressRole == com.kiku.pipeline.gateway.Role.SUGGESTIONS -> "Approve sharing to get prompts"
        else -> snapshot.promptStatus
    }
    val web = snapshot.searchStatus.takeIf { snapshot.searchEnabled }
    val voyage = snapshot.voyageStatus.takeIf { snapshot.voyageActive && snapshot.aiEnabled }
    val detail = listOfNotNull(voyage, label, prompt, web).joinToString("   /   ")
    if (detail.isNotEmpty()) {
        Text(detail, color = KikuTheme.colors.inkMuted, fontSize = 12.sp, lineHeight = 16.sp,
            maxLines = if (voyage == null) Int.MAX_VALUE else 2,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 16.dp).testTag("speech-details"))
    }
}
