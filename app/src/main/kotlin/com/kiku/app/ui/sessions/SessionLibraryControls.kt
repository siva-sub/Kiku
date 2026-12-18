package com.kiku.app.ui.sessions

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kiku.app.R
import com.kiku.app.ui.KikuSpacing
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.QuietTextAction

private enum class LibraryPopup { DATES, TAGS, ORDER }

/** Reserve an aligned slot for each filter, even when a chosen tag is long. */
@Composable
internal fun SessionLibraryControls(
    range: SessionDateRange, onRange: (SessionDateRange) -> Unit,
    tag: String?, onTag: (String?) -> Unit, counts: List<SessionTagCount>, total: Int,
    sort: SessionSort, onSort: (SessionSort) -> Unit,
    grouping: SessionGrouping, onGroup: (SessionGrouping) -> Unit
) {
    var popup by remember { mutableStateOf<LibraryPopup?>(null) }
    val focus = LocalFocusManager.current
    fun open(target: LibraryPopup) {
        focus.clearFocus()
        popup = target
    }
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(KikuSpacing.small)
    ) {
        Box(Modifier.weight(0.31f)) {
            val all = range == SessionDateRange.ALL
            LibraryChip(if (all) "All dates" else range.label, !all, Modifier.testTag("session-dates")) {
                open(LibraryPopup.DATES)
            }
            DropdownMenu(popup == LibraryPopup.DATES, onDismissRequest = { popup = null }) {
                SessionDateRange.entries.forEach { item ->
                    MenuChoice(item.label, item == range, "date-range-${item.name}") {
                        popup = null
                        onRange(item)
                    }
                }
            }
        }
        LibraryChip(tagLabel(tag), tag != null, Modifier.weight(0.29f).testTag("session-tags")) {
            open(LibraryPopup.TAGS)
        }
        Box(Modifier.weight(0.40f)) {
            val active = sort != SessionSort.NEWEST || grouping != SessionGrouping.NONE
            val orderLabel = when (sort) {
                SessionSort.NEWEST -> "Sort & group"
                SessionSort.MOST_LINES -> "Most lines"
                else -> sort.label
            }
            LibraryChip(orderLabel, active, Modifier.testTag("session-organize").semantics {
                stateDescription = "${sort.label}, group by ${grouping.label}"
            }) { open(LibraryPopup.ORDER) }
            DropdownMenu(popup == LibraryPopup.ORDER, onDismissRequest = { popup = null }) {
                MenuHeading("Sort by")
                SessionSort.entries.forEach { item ->
                    MenuChoice(item.label, item == sort, "session-sort-${item.name}") {
                        popup = null
                        onSort(item)
                    }
                }
                HorizontalDivider(color = KikuTheme.colors.edge)
                MenuHeading("Group by")
                SessionGrouping.entries.forEach { item ->
                    MenuChoice(item.label, item == grouping, "session-group-${item.name}") {
                        popup = null
                        onGroup(item)
                    }
                }
            }
        }
    }
    if (popup == LibraryPopup.TAGS) {
        TagPicker(counts, total, tag, onDismiss = { popup = null }) {
            popup = null
            onTag(it)
        }
    }
}

@Composable
private fun LibraryChip(label: String, active: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val colors = KikuTheme.colors
    val scheme = MaterialTheme.colorScheme
    OutlinedButton(
        onClick = onClick, modifier = modifier.fillMaxWidth().semantics { selected = active },
        contentPadding = PaddingValues(horizontal = 6.dp), shape = MaterialTheme.shapes.small,
        border = BorderStroke(1.dp, if (active) colors.live else colors.controlOutline),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = if (active) scheme.secondaryContainer else colors.surface,
            contentColor = if (active) scheme.onSecondaryContainer else colors.ink
        )
    ) {
        Text(label, Modifier.weight(1f, fill = false).padding(end = 4.dp),
            maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium)
        Icon(painterResource(R.drawable.ic_chevron_left), null, Modifier.size(14.dp).rotate(-90f))
    }
}

@Composable
private fun MenuHeading(label: String) {
    Text(label, color = KikuTheme.colors.info, style = MaterialTheme.typography.labelMedium,
        modifier = Modifier.padding(horizontal = KikuSpacing.large, vertical = KikuSpacing.small)
            .semantics { heading() })
}

@Composable
private fun MenuChoice(label: String, active: Boolean, key: String, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(label) }, onClick = onClick,
        modifier = Modifier.testTag(key).semantics { selected = active },
        trailingIcon = { if (active) ChoiceMark() }
    )
}

@Composable
private fun ChoiceMark() {
    Icon(painterResource(R.drawable.ic_check), null, Modifier.size(18.dp), tint = KikuTheme.colors.info)
}

/** Limit composition to visible tags, including when a library contains hundreds of generated topics. */
@Composable
private fun TagPicker(
    counts: List<SessionTagCount>, total: Int, selected: String?, onDismiss: () -> Unit, onTag: (String?) -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Filter by tag") },
        text = {
            LazyColumn(Modifier.heightIn(max = 360.dp).testTag("session-tag-list")) {
                item { TagRow(null, total, selected == null) { onTag(null) } }
                items(counts, key = { it.name }) { item ->
                    TagRow(item.name, item.count, item.name.equals(selected, ignoreCase = true)) { onTag(item.name) }
                }
            }
        },
        confirmButton = { QuietTextAction("Close", onDismiss) },
        containerColor = KikuTheme.colors.surfaceRaised,
        titleContentColor = KikuTheme.colors.ink
    )
}

@Composable
private fun TagRow(name: String?, count: Int, active: Boolean, onClick: () -> Unit) {
    val colors = KikuTheme.colors
    Row(
        Modifier.fillMaxWidth().heightIn(min = KikuSpacing.minTarget)
            .selectable(active, role = Role.RadioButton, onClick = onClick),
        horizontalArrangement = Arrangement.spacedBy(KikuSpacing.small),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(tagLabel(name), modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge,
            color = if (active) colors.info else colors.ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (active) ChoiceMark()
        Text(count.toString(), style = MaterialTheme.typography.labelLarge, color = colors.inkMuted)
    }
}
