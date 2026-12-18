package com.kiku.app.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.kiku.app.R
import com.kiku.app.controller.AppController
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.controller.ProviderSetting
import com.kiku.app.ui.KikuSpacing
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.AppNotice
import com.kiku.app.ui.components.QuietIconAction
import com.kiku.app.ui.screenEntrance
import com.kiku.core.SpeakerProfile

/** One level deep. Android Back and the toolbar return to the same row in the index. */
@Composable
fun SettingsScreen(
    controller: AppController,
    snapshot: AppSnapshot,
    modifier: Modifier = Modifier
) {
    var selected by rememberSaveable { mutableStateOf<SettingsPage?>(null) }
    val page = selected?.takeIf { it.available(snapshot.aiEnabled) }
    var editingProvider by remember(snapshot.aiEnabled) { mutableStateOf<ProviderSetting?>(null) }
    var editingProfile by remember(page) { mutableStateOf<SpeakerProfile?>(null) }
    var reviewSetup by remember(snapshot.aiEnabled) { mutableStateOf(false) }
    val index = rememberLazyListState()
    BackHandler(enabled = page != null) { selected = null }
    Column(modifier.fillMaxSize().background(KikuTheme.colors.surface)) {
        SettingsHeader(page) { selected = null }
        AppNotice(snapshot, Modifier.padding(horizontal = KikuSpacing.large, vertical = 4.dp), controller::refresh)
        LazyColumn(
            state = if (page == null) index else rememberLazyListState(),
            modifier = Modifier.weight(1f).testTag("settings-list")
                .screenEntrance(page?.ordinal ?: -1, live = snapshot.liveSessionId != null),
            contentPadding = PaddingValues(
                start = KikuSpacing.large, end = KikuSpacing.large,
                top = KikuSpacing.small, bottom = KikuSpacing.section
            )
        ) {
            if (page == null) {
                settingsIndex(snapshot, controller::setAiEnabled) { selected = it }
            } else {
                librarySettingsItems(
                    page, controller, snapshot,
                    onEditProvider = { editingProvider = it },
                    onEditProfile = { editingProfile = it },
                    onReviewSetup = { reviewSetup = true }
                )
            }
        }
    }
    // Sheets need the bounded destination viewport, not the unbounded height of a lazy list item.
    editingProfile?.let { profile ->
        val available = snapshot.liveSessionId == null && snapshot.enrolment == null &&
            !snapshot.importingAudio && !snapshot.reprocessing && snapshot.profiles.any { it.id == profile.id }
        SpeakerProfileEditor(profile, available, sample = { controller.speakerSample(profile.id.value) },
            onSave = { name, tags ->
                controller.updateSpeakerProfile(profile.id.value, name, tags)
                editingProfile = null
            }, onDismiss = { editingProfile = null })
    }
    editingProvider?.let { setting ->
        ProviderEditor(
            setting = setting,
            loadModels = controller::listProviderModels,
            onSave = { updated, key ->
                controller.configureProvider(updated, key)
                editingProvider = null
            },
            onDismiss = { editingProvider = null }
        )
    }
    if (reviewSetup) {
        ReviewSetupSheet(
            snapshot = snapshot,
            onInstall = controller::installModel,
            onCancel = controller::cancelModel,
            onConfigure = { setting ->
                reviewSetup = false
                editingProvider = setting
            },
            onDismiss = { reviewSetup = false }
        )
    }
}

@Composable
private fun SettingsHeader(page: SettingsPage?, onBack: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).testTag("settings-header")
            .padding(start = if (page == null) KikuSpacing.screen else 4.dp, end = KikuSpacing.screen,
                top = KikuSpacing.small, bottom = KikuSpacing.small),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (page != null) {
            QuietIconAction(
                "Back to settings", onBack, icon = R.drawable.ic_chevron_left,
                modifier = Modifier.testTag("settings-back")
                    .rotate(if (LocalLayoutDirection.current == LayoutDirection.Ltr) 0f else 180f)
            )
        }
        Text(
            page?.title ?: "Settings", color = KikuTheme.colors.ink, modifier = Modifier.semantics { heading() },
            style = if (page == null) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleLarge,
            fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold
        )
    }
}
