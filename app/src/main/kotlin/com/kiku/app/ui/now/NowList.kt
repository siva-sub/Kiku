package com.kiku.app.ui.now

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.controller.MeetingSpeechOptions
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.captureTierConsequence
import com.kiku.app.ui.captureTierLabel
import com.kiku.app.ui.components.PermissionRow
import com.kiku.app.ui.components.PermissionState
import com.kiku.app.ui.components.QuietDivider
import com.kiku.app.ui.components.AppNotice
import com.kiku.app.ui.components.QuietRecoveryCard
import com.kiku.app.ui.components.QuietRow
import com.kiku.app.ui.components.QuietSecondaryButton
import com.kiku.app.ui.components.QuietSurface

/** The live/idle start region: disc, chosen tier, permission fixes, and the named failure states. */
internal fun LazyListScope.nowStartItems(
    snapshot: AppSnapshot,
    speech: MeetingSpeechOptions?,
    onShowLanguages: () -> Unit,
    onFastOverlapChange: (Boolean) -> Unit,
    microphone: PermissionState,
    notifications: PermissionState,
    label: String,
    armed: Boolean,
    canStart: Boolean,
    startError: String?,
    onStart: () -> Unit,
    onCommit: () -> Unit,
    onCancelStart: () -> Unit,
    onAccessibilityStart: () -> Unit,
    onImportAudio: () -> Unit,
    onShowTier: () -> Unit,
    onDismissError: () -> Unit,
    onRefresh: () -> Unit
) {
    item {
        StartDisc(
            label = label,
            enabled = canStart,
            armed = armed,
            needsMicrophone = !microphone.granted,
            onPress = onStart,
            onRelease = onCommit,
            onCancel = onCancelStart,
            onAccessibilityClick = onAccessibilityStart
        )
    }
    item {
        QuietSecondaryButton(
            label = "Import audio",
            onClick = onImportAudio,
            enabled = !armed && snapshot.importGate() == ImportGate.READY,
            modifier = Modifier.fillMaxWidth().testTag("now-import-audio")
        )
    }
    item {
        QuietSurface {
            QuietRow(
                title = captureTierLabel(snapshot.captureTier),
                detail = captureTierConsequence(snapshot.captureTier),
                onClick = onShowTier,
                modifier = Modifier.testTag("capture-tier-row")
            ) {
                Text("Change", color = KikuTheme.colors.info, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            }
            if (speech != null) {
                QuietDivider()
                MeetingSpeechRows(speech.languages, onShowLanguages, speech.fastOverlap, onFastOverlapChange)
            }
            MissingSpeechNotice(snapshot)
        }
    }
    if (!microphone.granted) {
        item {
            PermissionRow(
                title = "Microphone access",
                why = "Allow Kiku to record meetings.",
                state = microphone,
                required = true
            )
        }
    }
    if (!notifications.granted) {
        item {
            PermissionRow(
                title = "Notifications are off",
                why = "Enable notifications to stop recording from the notification panel.",
                state = notifications,
                required = false
            )
        }
    }
    if (startError != null || snapshot.error != null || snapshot.status !in listOf("", "Ready")) {
        item(key = "notice") {
            AppNotice(snapshot, onRefresh = onRefresh, startError = startError, onDismissStart = onDismissError)
        }
    }
}

/** Recovery first, then the one-line resume affordance and the honest empty state. */
internal fun LazyListScope.nowHistoryItems(snapshot: AppSnapshot, onOpenSession: (String) -> Unit) {
    if (snapshot.recoverySessionIds.isNotEmpty()) {
        item {
            Text(
                "Recovery",
                color = KikuTheme.colors.ink,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
        items(snapshot.recoverySessionIds, key = { "recovery-$it" }) { id ->
            QuietRecoveryCard(
                title = "A meeting ended unexpectedly",
                detail = "Open the saved transcript to check what was recorded.",
                primaryLabel = "Open transcript",
                onPrimary = { onOpenSession(id) }
            )
        }
    }
    item {
        val colors = KikuTheme.colors
        val last = snapshot.sessions.firstOrNull()
        if (last != null) {
            QuietSurface {
                Text("Last meeting", color = colors.ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                SessionResumeRow(last) { onOpenSession(last.sessionId) }
            }
        } else if (snapshot.recoverySessionIds.isEmpty()) {
            Text("Your first meeting will appear here.", color = colors.inkMuted, fontSize = 14.sp)
        }
    }
}
