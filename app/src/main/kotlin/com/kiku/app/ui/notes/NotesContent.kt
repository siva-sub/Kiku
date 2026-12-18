package com.kiku.app.ui.notes

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.QuietIconAction
import com.kiku.app.ui.components.QuietPrimaryButton
import com.kiku.app.ui.sessions.LibraryTab

@Composable
internal fun NotesHeader(onCreate: (() -> Unit)?, onSettings: (() -> Unit)?) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("Notes", style = MaterialTheme.typography.headlineSmall, color = KikuTheme.colors.ink,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f))
        if (onSettings != null) {
            QuietIconAction(
                "AI notes settings", onSettings, Modifier.testTag("notes-open-settings"),
                icon = com.kiku.app.R.drawable.ic_settings
            )
        }
        if (onCreate != null) QuietPrimaryButton("New note", onCreate, Modifier.testTag("create-note"))
    }
}

@Composable
internal fun NoteFilters(selected: NotesFilter, summaries: Boolean, onChange: (NotesFilter) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        NotesFilter.entries.filter { summaries || it != NotesFilter.SUMMARIES }.forEach { filter ->
            val weight = if (summaries && filter == NotesFilter.ALL) 0.62f else 1f
            LibraryTab(filter.label, selected == filter, Modifier.weight(weight).testTag("notes-${filter.name}")) {
                onChange(filter)
            }
        }
    }
}
