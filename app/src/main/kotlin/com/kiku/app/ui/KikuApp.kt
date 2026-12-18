package com.kiku.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kiku.app.controller.AppController
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.ui.live.EgressConsentSheet
import com.kiku.app.ui.session.SessionPane

/**
 * The production entry point: one controller projection in, available destinations out. Every control calls a
 * declared [AppController] action; nothing here invents a session, a note, a model or a disabled placeholder.
 *
 * The parent integration supplies the controller (see MainActivity). This composable is also the entry point
 * for instrumented tests, with a test-only fake controller.
 */
@Composable
fun KikuApp(controller: AppController, modifier: Modifier = Modifier) {
    val snapshot by controller.state.collectAsStateWithLifecycle()
    LaunchedEffect(controller) { controller.refresh() }
    KikuTheme {
        KikuRoot(controller, snapshot, modifier)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun KikuRoot(controller: AppController, snapshot: AppSnapshot, modifier: Modifier) {
    val colors = KikuTheme.colors
    var tabName by rememberSaveable { mutableStateOf(KikuTab.NOW.name) }
    var openSessionId by rememberSaveable { mutableStateOf<String?>(null) }
    var openPaneName by rememberSaveable { mutableStateOf(SessionPane.TRANSCRIPT.name) }
    var leaveLiveConfirm by remember { mutableStateOf(false) }
    val aiEnabled = snapshot.aiEnabled
    var chatFocusTicket by remember(aiEnabled) { mutableStateOf<Long?>(null) }
    var suggestionTicket by remember(aiEnabled) { mutableStateOf<Long?>(null) }
    val tab = resolveTab(tabName, aiEnabled)
    val openPane = runCatching { SessionPane.valueOf(openPaneName) }.getOrDefault(SessionPane.TRANSCRIPT)
    val showOnboarding = !snapshot.setupComplete
    val live = snapshot.liveSessionId != null
    LaunchedEffect(snapshot.navigation?.ticket, aiEnabled) {
        if (tabName != tab.name) tabName = tab.name
        snapshot.navigation?.let { request ->
            tabName = resolveTab(request.destination.name, aiEnabled).name
            openSessionId = request.sessionId
            openPaneName = if (request.showNotes) SessionPane.NOTES.name else SessionPane.TRANSCRIPT.name
            if (aiEnabled && request.focusComposer) chatFocusTicket = request.ticket
            if (aiEnabled && request.showSuggestions) suggestionTicket = request.ticket
            controller.consumeNavigation(request.ticket)
        }
    }

    fun openSession(id: String, pane: SessionPane) {
        controller.openSession(id)
        openSessionId = id
        openPaneName = pane.name
    }

    fun closeSession() {
        controller.closeSession()
        openSessionId = null
    }

    // Compose dispatches to the last enabled handler: close a detail, then return to Now, then leave.
    BackHandler(enabled = live && !showOnboarding) { leaveLiveConfirm = true }
    BackHandler(enabled = !showOnboarding && tab != KikuTab.NOW) { tabName = KikuTab.NOW.name }
    BackHandler(enabled = openSessionId != null, onBack = ::closeSession)

    val safe = WindowInsets.systemBars.union(WindowInsets.statusBarsIgnoringVisibility)
        .union(WindowInsets.displayCutout)
    val bottomColor = when {
        showOnboarding -> colors.surface
        openSessionId != null -> colors.surfaceRaised
        else -> MaterialTheme.colorScheme.surfaceContainer
    }
    Box(
        modifier
            .fillMaxSize()
            .background(colors.surface)
            // safeDrawing includes the IME. Only the active editor should move, never the app chrome.
            // Keep the same top safe area when Android temporarily hides the status icons.
            .drawBehind {
                // Continue the bar behind the gesture handle, without moving its hit targets below it.
                val inset = safe.getBottom(this).toFloat()
                drawRect(bottomColor, Offset(0f, size.height - inset), Size(size.width, inset))
            }
            .windowInsetsPadding(safe)
    ) {
        KikuSurface(
            controller = controller,
            snapshot = snapshot,
            showOnboarding = showOnboarding,
            live = live,
            openSessionId = openSessionId,
            openPane = openPane,
            tab = tab,
            onOpenSession = ::openSession,
            onCloseSession = ::closeSession,
            onRequestLeave = { leaveLiveConfirm = true },
            onTab = { tabName = it.name },
            chatFocusTicket = chatFocusTicket,
            suggestionTicket = suggestionTicket
        )
        com.kiku.app.ui.session.ExportHost(controller, snapshot)
        snapshot.pendingEgressRole?.takeIf { it.visibleWithAi(aiEnabled) }?.let { role ->
            EgressConsentSheet(
                role = role,
                description = snapshot.egressDescription,
                onGrant = { controller.grantEgress(role) },
                onRefuse = controller::refuseEgress,
                onDismiss = {}
            )
        }
    }
    LiveLeaveDialog(
        open = leaveLiveConfirm && live,
        importing = snapshot.importingAudio,
        replay = snapshot.reprocessing,
        onStay = { leaveLiveConfirm = false },
        onStop = {
            controller.stop()
            leaveLiveConfirm = false
        }
    )
}
