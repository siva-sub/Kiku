package com.kiku.app.ui.settings

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.sp
import com.kiku.app.controller.CaptureUiState
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.QuietPrimaryButton
import com.kiku.app.ui.components.QuietRadioOption
import com.kiku.app.ui.components.QuietSheet
import com.kiku.app.ui.components.QuietToggleRow
import com.kiku.core.CaptureScope

@Composable
fun CaptureAppsSheet(state: CaptureUiState, onSave: (CaptureScope) -> Unit, onDismiss: () -> Unit) {
    var all by remember(state.scope) { mutableStateOf(state.scope == CaptureScope.AllEligible) }
    var selected by remember(state.scope) { mutableStateOf(state.selectedPackages.toSet()) }
    val colors = KikuTheme.colors
    QuietSheet(title = "Which app's audio?", onDismiss = onDismiss, expanded = true, onExpandedChange = {}) {
        Text("Only capturable media in this Android profile can be included. " +
            "Calls and protected players remain blocked.",
            color = colors.inkMuted, fontSize = 13.sp)
        QuietRadioOption("All eligible apps", all, { all = true },
            detail = "May include media from other apps playing at the same time")
        QuietRadioOption("Selected apps only", !all, { all = false },
            detail = "Choose at least one app; an empty selection never means all")
        if (state.catalog.isEmpty()) Text("No launcher apps are visible. Refresh availability after installing an app.",
            color = colors.warn, fontSize = 13.sp)
        state.catalog.forEach { app ->
            QuietToggleRow(
                label = app.label, checked = app.packageName in selected,
                onCheckedChange = { checked ->
                    all = false
                    selected = if (checked) selected + app.packageName else selected - app.packageName
                }, detail = app.packageName
            )
        }
        val absent = selected - state.catalog.map { it.packageName }.toSet()
        if (absent.isNotEmpty()) Text("A previously selected app is unavailable; " +
            "choose an installed app before starting.",
            color = colors.warn, fontSize = 12.sp)
        val shared = state.catalog.groupBy { it.uid }.values.any { peers ->
            peers.size > 1 && peers.any { it.packageName in selected }
        }
        if (shared) Text("Some selected apps share an Android UID. Android cannot isolate those sibling apps' audio.",
            color = colors.warn, fontSize = 12.sp)
        QuietPrimaryButton("Apply audio scope", {
            onSave(if (all) CaptureScope.AllEligible else CaptureScope.SelectedApps(selected.sorted()))
        }, enabled = all || (selected.isNotEmpty() && absent.isEmpty()))
    }
}
