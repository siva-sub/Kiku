package com.kiku.app.ui

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiku.pipeline.gateway.Role

internal fun Role.visibleWithAi(aiEnabled: Boolean): Boolean = aiEnabled || this == Role.ASR

internal fun visibleTabs(aiEnabled: Boolean): List<KikuTab> =
    if (aiEnabled) KikuTab.entries else KikuTab.entries.filterNot { it == KikuTab.CHAT }

/** Also validate restored destinations and one-shot navigation requests, not just taps. */
internal fun resolveTab(name: String, aiEnabled: Boolean): KikuTab =
    visibleTabs(aiEnabled).firstOrNull { it.name == name } ?: KikuTab.NOW

/** The root already consumes system bars. Each item has a single accessible name and selection target. */
@Composable
internal fun KikuTabBar(selected: KikuTab, onSelect: (KikuTab) -> Unit, aiEnabled: Boolean = true) {
    val scheme = MaterialTheme.colorScheme
    // Fit labels to the available tab width without cutting words in half at large font scales.
    val minLabel = with(LocalDensity.current) { 9.dp.toSp().value.coerceAtMost(12f).sp }
    NavigationBar(
        modifier = Modifier.testTag("tab-bar"),
        containerColor = scheme.surfaceContainer,
        windowInsets = WindowInsets(0, 0, 0, 0)
    ) {
        visibleTabs(aiEnabled).forEach { tab ->
            NavigationBarItem(
                selected = tab == selected,
                onClick = { onSelect(tab) },
                icon = { Icon(painterResource(tab.icon), contentDescription = null, modifier = Modifier.size(24.dp)) },
                label = {
                    BasicText(
                        tab.label, modifier = Modifier.padding(horizontal = 4.dp), maxLines = 1, softWrap = false,
                        style = MaterialTheme.typography.labelMedium.copy(color = LocalContentColor.current),
                        autoSize = TextAutoSize.StepBased(minLabel, 12.sp, 0.5.sp)
                    )
                },
                colors = NavigationBarItemDefaults.colors(
                    indicatorColor = scheme.primaryContainer,
                    selectedIconColor = scheme.onPrimaryContainer,
                    selectedTextColor = scheme.primary
                )
            )
        }
    }
}
