package com.kiku.app.ui.settings

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.kiku.app.controller.AppController
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.controller.ProviderSetting
import com.kiku.app.ui.components.QuietSecondaryButton
import com.kiku.app.ui.visibleWithAi
import com.kiku.core.SpeakerProfile

/** Only compose the current page, including any activity-result launchers and provider or model controls. */
internal fun LazyListScope.librarySettingsItems(
    page: SettingsPage,
    controller: AppController,
    snapshot: AppSnapshot,
    onEditProvider: (ProviderSetting) -> Unit,
    onEditProfile: (SpeakerProfile) -> Unit,
    onReviewSetup: () -> Unit
) {
    when (page) {
        SettingsPage.RECORDING -> {
            item { CaptureSettingsSection(controller, snapshot) }
            item { SilenceSection(snapshot.silenceTimeoutSeconds, controller::setSilenceTimeout) }
        }
        SettingsPage.SPEAKERS -> item {
            PrivacySection(
                snapshot = snapshot,
                onEnrol = controller::enrolSpeaker,
                onDelete = controller::deleteSpeaker,
                onChooseOwner = controller::chooseOwnerProfile,
                onEditProfile = onEditProfile,
                onReEnrol = controller::reEnrolSpeaker,
                onCancelEnrolment = controller::cancelEnrolment
            )
        }
        SettingsPage.FILES -> item {
            FilesSection(
                snapshot = snapshot,
                onChooseKnowledgeFolder = controller::chooseKnowledgeFolder,
                onChooseNotesFolder = controller::chooseNotesFolder,
                onImportMeeting = controller::importMeeting,
                onRefreshKnowledge = controller::refreshKnowledge,
                onIndexWithVoyage = controller::indexWithVoyage,
                onExport = controller::exportSession
            )
        }
        SettingsPage.APPEARANCE -> item { AppearanceSection() }
        SettingsPage.SUGGESTIONS -> item { SuggestionsSection(snapshot, controller::setVerbosity) }
        SettingsPage.PROVIDERS -> {
            if (snapshot.aiEnabled) item { ThinkingSettings(snapshot, controller) }
            item { ProviderSettings(snapshot, controller, onEditProvider, onReviewSetup) }
        }
        SettingsPage.MODELS -> item {
            ModelsSection(
                snapshot = snapshot.visibleModelSettings(),
                onInstall = controller::installModel,
                onInstallGated = controller::installGatedModel,
                onCancel = controller::cancelModel,
                onVerify = controller::verifyModel,
                onCheckRuntime = controller::checkModelRuntime,
                onCancelRuntimeCheck = controller::cancelModelRuntimeCheck,
                onDelete = controller::deleteModel,
                onSelect = controller::selectModel,
                onRefresh = controller::refresh,
                onKroko = controller::setKrokoEnabled
            )
        }
        SettingsPage.LAB -> {
            item {
                AutomationSection(
                    snapshot = snapshot,
                    onDetection = controller::setMeetingDetectionEnabled,
                    onExternalCommands = controller::setExternalCommandsEnabled
                )
            }
            if (snapshot.optionalEngines.any { it.available }) item {
                OptionalEnginesSection(
                    rows = snapshot.optionalEngines,
                    onToggle = controller::setOptionalEngine,
                    onDownload = controller::downloadOptionalEngine
                )
            }
        }
    }
}

private fun AppSnapshot.visibleModelSettings(): AppSnapshot = if (aiEnabled) this else copy(
    models = models.filter { it.pack.slot.visibleWhileAiOff }
)

@Composable
private fun ProviderSettings(
    snapshot: AppSnapshot,
    controller: AppController,
    onEdit: (ProviderSetting) -> Unit,
    onReviewSetup: () -> Unit
) {
    var checks by rememberSaveable(snapshot.aiEnabled) { mutableStateOf(false) }
    if (snapshot.aiEnabled) {
        QuietSecondaryButton(
            if (checks) "Show provider setup" else "Provider connection tests",
            onClick = { checks = !checks },
            modifier = Modifier.fillMaxWidth().testTag("providers-expand")
        )
    }
    if (snapshot.aiEnabled && !checks) {
        SetupOverview(snapshot, onConfigure = onEdit, onReviewSetup = onReviewSetup)
    } else {
        val providers = snapshot.providers.filter { it.role.visibleWithAi(snapshot.aiEnabled) }
        ProvidersSection(snapshot.copy(providers = providers), onEdit, controller::checkProviderConnection)
    }
}
