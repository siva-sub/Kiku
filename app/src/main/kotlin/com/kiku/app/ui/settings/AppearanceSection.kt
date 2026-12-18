package com.kiku.app.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.kiku.app.ui.KikuSpacing
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.LocalAppearance
import com.kiku.app.ui.LocalReduceMotion
import com.kiku.app.ui.ThemeMode
import com.kiku.app.ui.ThemePalette
import com.kiku.app.ui.components.QuietRadioOption
import com.kiku.app.ui.dynamicScheme
import com.kiku.app.ui.fixedColors

/** Both controls change the enclosing KikuTheme; no preview-only setting or restart is needed. */
@Composable
fun AppearanceSection() {
    val state = LocalAppearance.current
    val appearance = state.value
    SettingsHeading("Brightness", top = 4.dp)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // Leave room for the selection mark as well as the widest label.
        if (maxWidth < 312.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)) {
            SettingsCard(Modifier.selectableGroup()) {
                ThemeMode.entries.forEach { mode ->
                    QuietRadioOption(
                        label = mode.title, selected = appearance.mode == mode,
                        onSelect = { state.select(appearance.copy(mode = mode)) },
                        modifier = Modifier.testTag("theme-mode-${mode.name}")
                    )
                }
            }
        } else {
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                ThemeMode.entries.forEachIndexed { index, mode ->
                    SegmentedButton(
                        selected = appearance.mode == mode,
                        onClick = { state.select(appearance.copy(mode = mode)) },
                        shape = SegmentedButtonDefaults.itemShape(index, ThemeMode.entries.size),
                        modifier = Modifier.heightIn(min = KikuSpacing.minTarget).testTag("theme-mode-${mode.name}")
                    ) { Text(mode.title) }
                }
            }
        }
    }
    SettingsHeading("Color palette")
    SettingsCard(Modifier.selectableGroup()) {
        ThemePalette.entries.forEach { palette ->
            PaletteOption(palette, selected = appearance.palette == palette) {
                state.select(appearance.copy(palette = palette))
            }
        }
    }
    if (LocalReduceMotion.current) {
        Spacer(Modifier.height(KikuSpacing.medium))
        Text("Motion reduced by Android", style = MaterialTheme.typography.bodyMedium,
            color = KikuTheme.colors.inkMuted)
    }
}

@Composable
private fun PaletteOption(palette: ThemePalette, selected: Boolean, onClick: () -> Unit) {
    val colors = KikuTheme.colors
    val dark = colors.isDark
    val (primary, accent) = if (palette == ThemePalette.DYNAMIC) {
        val scheme = dynamicScheme(dark)
        scheme.primary to scheme.tertiary
    } else {
        val preview = fixedColors(palette, dark)
        preview.live to preview.info
    }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 60.dp).clip(MaterialTheme.shapes.medium)
            .testTag("theme-palette-${palette.name}")
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = KikuSpacing.small, vertical = KikuSpacing.small),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(36.dp).clip(CircleShape).background(primary)) {
            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(14.dp).background(accent))
        }
        Spacer(Modifier.width(KikuSpacing.large))
        Column(Modifier.weight(1f)) {
            Text(palette.title, color = colors.ink, style = MaterialTheme.typography.titleMedium)
            if (palette == ThemePalette.DYNAMIC) {
                Text("Use Android colors", color = colors.inkMuted, style = MaterialTheme.typography.bodyMedium)
            }
        }
        Spacer(Modifier.width(KikuSpacing.small))
        RadioButton(selected = selected, onClick = null)
    }
}
