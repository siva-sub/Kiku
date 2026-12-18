/*
 * QuietToggleRow and the row-shaped radio option follow the patterns in ShizuCallRecorder's
 * ui/common/ToggleListItem.kt (GPL-3.0), reimplemented for Kiku's tokens. Kiku is AGPL-3.0, so the
 * combination is permitted; the provenance is kept where a reviewer can diff it.
 */
package com.kiku.app.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiku.app.ui.KikuTheme

/** Whole-row toggle: the switch is visual only, and TalkBack sees one merged switch target. */
@Composable
fun QuietToggleRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    detail: String? = null,
    enabled: Boolean = true
) {
    val colors = KikuTheme.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .semantics(mergeDescendants = true) {}
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange
            )
            .padding(vertical = 6.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, color = if (enabled) colors.ink else colors.inkMuted,
                style = MaterialTheme.typography.titleMedium)
            if (detail != null) {
                Text(detail, color = colors.inkMuted, style = MaterialTheme.typography.bodyMedium)
            }
        }
        Spacer(Modifier.size(12.dp))
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

/** A radio row used for capture tier, verbosity, and provider class. */
@Composable
fun QuietRadioOption(
    label: String,
    selected: Boolean,
    onSelect: () -> Unit,
    modifier: Modifier = Modifier,
    detail: String? = null,
    enabled: Boolean = true
) {
    val colors = KikuTheme.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clip(RoundedCornerShape(8.dp))
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onSelect)
            .padding(vertical = 8.dp, horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Spacer(Modifier.size(12.dp))
        Column(Modifier.weight(1f)) {
            Text(label, color = if (enabled) colors.ink else colors.inkMuted,
                style = MaterialTheme.typography.titleMedium)
            if (detail != null) {
                Text(detail, color = colors.inkMuted, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
fun QuietTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    singleLine: Boolean = true,
    minLines: Int = 1,
    enabled: Boolean = true,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    placeholder: String? = null,
    @DrawableRes leadingIcon: Int? = null,
    imeAction: ImeAction = ImeAction.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default
) {
    val colors = KikuTheme.colors
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        placeholder = placeholder?.let { { Text(it) } },
        leadingIcon = leadingIcon?.let { icon ->
            { Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(20.dp)) }
        },
        textStyle = MaterialTheme.typography.bodyLarge,
        singleLine = singleLine,
        minLines = minLines,
        enabled = enabled,
        keyboardOptions = visualTransformation.keyboardOptions().copy(imeAction = imeAction),
        keyboardActions = keyboardActions,
        visualTransformation = visualTransformation,
        modifier = modifier.fillMaxWidth().heightIn(min = 56.dp),
        shape = MaterialTheme.shapes.medium,
        colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors(
            focusedBorderColor = colors.info,
            unfocusedBorderColor = colors.controlOutline,
            focusedLabelColor = colors.info,
            unfocusedLabelColor = colors.inkMuted,
            cursorColor = colors.live,
            errorBorderColor = colors.error
        )
    )
}

/** Masking on screen alone does not tell the keyboard that an API key is sensitive. */
internal fun VisualTransformation.keyboardOptions(): KeyboardOptions =
    if (this is PasswordVisualTransformation) {
        KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false)
    } else KeyboardOptions.Default

/** A read-only label/value pair used in settings rows; the value is monospaced when it is an identity. */
@Composable
fun QuietValueRow(label: String, value: String, modifier: Modifier = Modifier, mono: Boolean = false) {
    val colors = KikuTheme.colors
    Row(
        modifier = modifier.fillMaxWidth().heightIn(min = 32.dp).padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, color = colors.inkMuted, fontSize = 12.sp, modifier = Modifier.weight(1f))
        Text(
            value,
            color = colors.ink,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            fontFamily = if (mono) androidx.compose.ui.text.font.FontFamily.Monospace else null
        )
    }
}
