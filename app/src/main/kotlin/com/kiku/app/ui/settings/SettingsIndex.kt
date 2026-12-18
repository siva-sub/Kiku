package com.kiku.app.ui.settings

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.kiku.app.R
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.ui.KikuSpacing
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.LocalAppearance
import com.kiku.app.ui.LocalReduceMotion
import com.kiku.app.ui.captureTierLabel
import com.kiku.app.ui.components.QuietToggleRow

/** Keep the master control on the landing page. Providers, imports and labs run only on their own pages. */
internal fun LazyListScope.settingsIndex(
    snapshot: AppSnapshot,
    onAiEnabled: (Boolean) -> Unit,
    onOpen: (SettingsPage) -> Unit
) {
    item(key = "ai") {
        val scheme = MaterialTheme.colorScheme
        val reduced = LocalReduceMotion.current
        val color by animateColorAsState(
            if (snapshot.aiEnabled) scheme.primary.copy(alpha = 0.14f).compositeOver(KikuTheme.colors.surfaceRaised)
            else KikuTheme.colors.surfaceRaised, tween(if (reduced) 0 else 160), label = "Assistance toggle"
        )
        Surface(color = color, shape = RoundedCornerShape(20.dp)) {
            QuietToggleRow(
                label = "AI features",
                detail = if (snapshot.aiEnabled) "Notes, chat and live prompts" else "Recording still works without AI",
                checked = snapshot.aiEnabled,
                onCheckedChange = onAiEnabled,
                modifier = Modifier.testTag("ai-enabled").padding(horizontal = 12.dp, vertical = 8.dp)
            )
        }
    }
    fun group(title: String, vararg pages: SettingsPage) {
        item(key = title) { SettingsHeading(title, top = KikuSpacing.section) }
        val visible = pages.filter { it.available(snapshot.aiEnabled) }
        itemsIndexed(visible, key = { _, page -> page.name }) { index, page ->
            val gap = if (index == 0) 0.dp else KikuSpacing.medium
            SettingsLink(page, snapshot, Modifier.padding(top = gap)) { onOpen(page) }
        }
    }
    group("Meetings", SettingsPage.RECORDING, SettingsPage.SPEAKERS, SettingsPage.FILES)
    group("Preferences", SettingsPage.APPEARANCE, SettingsPage.SUGGESTIONS)
    group("Advanced", SettingsPage.PROVIDERS, SettingsPage.MODELS, SettingsPage.LAB)
}

@Composable
private fun SettingsLink(page: SettingsPage, snapshot: AppSnapshot, modifier: Modifier, onOpen: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        if (pressed && !LocalReduceMotion.current) 0.985f else 1f,
        tween(if (pressed) 70 else 140), label = "Settings press"
    )
    Surface(
        onClick = onOpen, interactionSource = interaction,
        color = KikuTheme.colors.surfaceRaised, shape = RoundedCornerShape(20.dp),
        modifier = modifier.testTag("settings-${page.name.lowercase()}").graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
    ) {
        SettingsRow(page, snapshot)
    }
}

@Composable
private fun SettingsRow(page: SettingsPage, snapshot: AppSnapshot) {
    val colors = KikuTheme.colors
    val detail = when (page) {
        SettingsPage.RECORDING -> "${captureTierLabel(snapshot.captureTier)} · Controls"
        SettingsPage.SPEAKERS -> "Voices and identity"
        SettingsPage.FILES -> if (snapshot.aiEnabled) "Import, export and knowledge" else "Import, export and notes"
        SettingsPage.APPEARANCE -> with(LocalAppearance.current.value) { "${mode.title} · ${palette.title}" }
        SettingsPage.PROVIDERS -> if (snapshot.aiEnabled) "Speech, notes and chat" else "Speech recognition"
        SettingsPage.SUGGESTIONS -> snapshot.verbosity.name.lowercase().replaceFirstChar { it.uppercase() }
        SettingsPage.MODELS -> "Manage local models"
        SettingsPage.LAB -> "Automation and experiments"
    }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 72.dp).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        PageIcon(page)
        Spacer(Modifier.width(KikuSpacing.medium))
        Column(Modifier.weight(1f).padding(end = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(page.title, color = colors.ink, style = MaterialTheme.typography.titleMedium)
            Text(detail, color = colors.inkMuted, style = MaterialTheme.typography.bodyMedium)
        }
        Icon(
            painterResource(R.drawable.ic_chevron_left), contentDescription = null, tint = colors.inkMuted,
            modifier = Modifier.size(20.dp)
                .rotate(if (LocalLayoutDirection.current == LayoutDirection.Ltr) 180f else 0f)
        )
    }
}

@Composable
private fun PageIcon(page: SettingsPage) {
    val glyph = when (page) {
        SettingsPage.RECORDING -> R.drawable.ic_mic
        SettingsPage.SPEAKERS -> R.drawable.ic_voice_profile
        SettingsPage.FILES -> R.drawable.ic_folder
        SettingsPage.APPEARANCE -> R.drawable.ic_palette
        SettingsPage.PROVIDERS -> R.drawable.ic_settings
        SettingsPage.SUGGESTIONS -> R.drawable.ic_chat
        SettingsPage.MODELS -> R.drawable.ic_download
        SettingsPage.LAB -> R.drawable.ic_lab
    }
    val scheme = MaterialTheme.colorScheme
    Box(Modifier.size(40.dp).background(scheme.primary.copy(alpha = 0.12f), CircleShape),
        contentAlignment = Alignment.Center) {
        Icon(painterResource(glyph), null, Modifier.size(22.dp), tint = scheme.primary)
    }
}
