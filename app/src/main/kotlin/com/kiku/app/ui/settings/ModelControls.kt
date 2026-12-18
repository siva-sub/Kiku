package com.kiku.app.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.QuietSecondaryButton
import com.kiku.pipeline.gateway.ModelTuning

/** A cap, never an instruction to spend the whole context. Keep task budgets smaller where appropriate. */
@Composable
internal fun ModelControls(settings: ModelTuning, change: (ModelTuning) -> Unit) {
    val max = settings.context ?: Int.MAX_VALUE
    val limits = listOf(2048, 4096, 8192, 16384, 32768, 65536, 131072, 262144, 524288)
        .filter { it < max }.map(Int::toString)
    Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(settings.model, style = MaterialTheme.typography.titleMedium, color = KikuTheme.colors.ink)
        Text(settings.summary(),
            modifier = Modifier.testTag("model-limits"), style = MaterialTheme.typography.bodyMedium,
            color = KikuTheme.colors.info)
        if (limits.isNotEmpty()) {
            ChoiceMenu("Context cap", "budget", settings.budget?.toString(), limits, "Automatic") {
                change(settings.copy(budget = it?.toInt()))
            }
        }
        if (settings.efforts.isNotEmpty()) {
            val fallback = if (settings.endpoint.startsWith("https://opencode.ai/")) "Provider default" else "Off"
            ChoiceMenu("Thinking", "effort", settings.effort, settings.efforts, fallback) {
                change(settings.copy(effort = it))
            }
        }
        ModelDetail("The context cap includes input and reply tokens. Kiku estimates input conservatively. " +
            "Automatic keeps the task’s normal limits. More thinking can take longer and cost more.")
    }
}

@Composable
private fun ChoiceMenu(
    title: String, tag: String, selected: String?, options: List<String>, default: String, select: (String?) -> Unit
) {
    var open by remember { mutableStateOf(false) }
    fun label(value: String?): String = when {
        value == null -> default
        tag == "budget" -> value.toInt().tokens()
        value == "enabled" -> "On"
        else -> value.replaceFirstChar { it.uppercase() }
    }
    Box {
        QuietSecondaryButton("$title: ${label(selected)}  ▾", { open = true },
            Modifier.fillMaxWidth().testTag("model-$tag"))
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            (listOf(null) + options).forEach { value ->
                DropdownMenuItem(text = { Text(label(value)) }, onClick = { open = false; select(value) },
                    modifier = Modifier.testTag("$tag-${value ?: "default"}"))
            }
        }
    }
}
