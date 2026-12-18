package com.kiku.app.ui.settings

import com.kiku.app.models.OfflineSpeech
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.controller.ProviderSetting
import com.kiku.app.ui.KikuSpacing
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.QuietSecondaryButton
import com.kiku.app.ui.components.QuietSheet
import com.kiku.app.ui.setup.SetupModelsStep
import com.kiku.app.ui.setup.SetupReadinessLine
import com.kiku.app.ui.setup.SetupTaskRows
import com.kiku.app.ui.setup.requiredModelRows
import com.kiku.app.ui.storageLabel

/**
 * Task-first settings: which provider answers each task and which pack stands behind on-device work. The
 * full catalogue follows below, so a reader changing a meeting task does not scroll past every model first.
 */
@Composable
fun SetupOverview(
    snapshot: AppSnapshot,
    onConfigure: (ProviderSetting) -> Unit,
    onReviewSetup: () -> Unit
) {
    val colors = KikuTheme.colors
    Spacer(Modifier.height(KikuSpacing.medium))
    SettingsCard(Modifier.testTag("setup-summary")) {
        Column {
            Text("Your meeting setup", color = colors.ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            SetupReadinessLine(snapshot)
            snapshot.modelStorage?.let {
                Spacer(Modifier.height(KikuSpacing.hairline))
                Text(storageLabel(it), color = colors.inkMuted, fontSize = 13.sp)
            }
        }
        QuietSecondaryButton(
            "Review setup",
            onReviewSetup,
            modifier = Modifier.fillMaxWidth().testTag("review-setup")
        )
    }
    SettingsHeading("Providers by task", caption = "Choose where each task runs. Online services require approval.")
    SetupTaskRows(snapshot = snapshot, onConfigure = onConfigure)
}

/** The non-destructive setup review opened from Settings; its actions are the production controller's. */
@Composable
fun ReviewSetupSheet(
    snapshot: AppSnapshot,
    onInstall: (String) -> Unit,
    onCancel: (String) -> Unit,
    onConfigure: (ProviderSetting) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = KikuTheme.colors
    QuietSheet(
        title = "Review setup",
        onDismiss = onDismiss,
        expanded = true,
        onExpandedChange = {},
        modifier = Modifier.testTag("review-setup-sheet")
    ) {
        if (OfflineSpeech.bundled) {
            SetupModelsStep(snapshot = snapshot, onInstall = onInstall, onCancel = onCancel)
            return@QuietSheet
        }
        Text(
            "Nothing is downloaded or reset by opening this. Each action below is the same explicit control " +
                "as in setup.",
            color = colors.inkMuted,
            fontSize = 13.sp
        )
        Spacer(Modifier.height(KikuSpacing.medium))
        SetupReadinessLine(snapshot)
        val missing = requiredModelRows(snapshot).filterNot { it.installed }
        Text(
            if (missing.isEmpty()) {
                "No required download is outstanding."
            } else {
                "${missing.size} required pack${if (missing.size == 1) "" else "s"} still missing."
            },
            color = if (missing.isEmpty()) colors.success else colors.warn,
            fontSize = 12.sp
        )
        Spacer(Modifier.height(KikuSpacing.medium))
        SetupModelsStep(snapshot = snapshot, onInstall = onInstall, onCancel = onCancel)
        Spacer(Modifier.height(KikuSpacing.large))
        Text("Providers", color = colors.ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        SetupTaskRows(snapshot = snapshot, onConfigure = onConfigure)
        Spacer(Modifier.height(KikuSpacing.large))
        QuietSecondaryButton("Close", onDismiss, modifier = Modifier.fillMaxWidth())
    }
}
