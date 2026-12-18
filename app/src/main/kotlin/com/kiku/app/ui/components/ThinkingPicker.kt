package com.kiku.app.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.controller.allowedThinkingLevels
import com.kiku.app.controller.usesDeepSeek
import com.kiku.pipeline.gateway.Role
import com.kiku.pipeline.gateway.ThinkingLevel

/** A single-use choice, consumed by the caller on send, never written to the provider profile. */
@Composable
internal fun ThinkingPicker(
    snapshot: AppSnapshot, role: Role, selected: ThinkingLevel?, onSelect: (ThinkingLevel?) -> Unit
 ) {
    if (!snapshot.usesDeepSeek(role)) return
    EffortMenu("Thinking", role, selected, snapshot.thinkingFor(role), snapshot.allowedThinkingLevels(role), onSelect)
}

@Composable
internal fun EffortMenu(
    label: String, role: Role, selected: ThinkingLevel?, inherit: ThinkingLevel?,
    allowed: List<ThinkingLevel>, onSelect: (ThinkingLevel?) -> Unit
 ) {
    var opened by remember(role) { mutableStateOf(false) }
    val current = selected?.label() ?: "Default · ${inherit?.label()}"
    Box {
        TextButton(onClick = { opened = true }, modifier = Modifier.testTag("thinking-$role")) {
            Text("$label: $current ▾")
        }
        DropdownMenu(expanded = opened, onDismissRequest = { opened = false }) {
            if (inherit != null) DropdownMenuItem(text = { Text("Task default · ${inherit.label()}") },
                onClick = { opened = false; onSelect(null) })
            allowed.forEach { level ->
                DropdownMenuItem(text = { Text(level.label()) },
                    onClick = { opened = false; onSelect(level) }, modifier = Modifier.testTag("thinking-$role-$level"))
            }
        }
    }
}

private fun ThinkingLevel.label() = name.lowercase().replaceFirstChar { it.uppercase() }
