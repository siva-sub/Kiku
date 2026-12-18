package com.kiku.app.ui.session

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.QuietSecondaryButton
import com.kiku.core.NoteVersion
import com.kiku.pipeline.notes.NoteTemplates

const val GENERIC_TEMPLATE = "generic"

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TemplatePicker(selected: String, disclosure: String, onSelect: (String) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Text("AI notes template", color = KikuTheme.colors.ink, style = MaterialTheme.typography.titleSmall)
        Text(disclosure, color = KikuTheme.colors.inkMuted, style = MaterialTheme.typography.bodySmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NoteTemplates.all.forEach { template ->
                FilterChip(
                    selected = selected == template.id,
                    onClick = { onSelect(template.id) },
                    label = { Text(template.name) }
                )
            }
        }
    }
}

@Composable
fun VersionPicker(
    versions: List<NoteVersion>,
    selected: Int,
    viewed: Int,
    onView: (Int) -> Unit,
    onRestore: (Int) -> Unit
) {
    Column(Modifier.fillMaxWidth().padding(top = 8.dp).testTag("version-picker")) {
        Text("Saved versions", color = KikuTheme.colors.ink, style = MaterialTheme.typography.titleSmall)
        Row(
            Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            versions.indices.reversed().forEach { index ->
                val label = if (index == selected) "v${index + 1} · current" else "v${index + 1}"
                FilterChip(
                    selected = index == viewed,
                    onClick = { onView(index) },
                    label = { Text(label) },
                    modifier = Modifier.testTag("version-$index")
                )
            }
        }
        if (viewed != selected) {
            QuietSecondaryButton(
                "Restore this version",
                onClick = { onRestore(viewed) },
                modifier = Modifier.testTag("restore-version")
            )
        }
    }
}
