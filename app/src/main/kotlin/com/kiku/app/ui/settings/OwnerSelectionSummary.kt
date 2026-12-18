package com.kiku.app.ui.settings

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.sp
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.QuietSecondaryButton
import com.kiku.core.SpeakerProfile

/** Selecting the coaching identity is separate from correcting an already transcribed turn. */
@Composable
internal fun OwnerSelectionSummary(profiles: List<SpeakerProfile>, onChooseOwner: (String?) -> Unit) {
    val owner = profiles.singleOrNull { it.isOwner }
    SettingsCard(Modifier.testTag("owner-selection")) {
        Text(owner?.let { "You = ${it.displayName}" } ?: "Who is You? No owner selected",
            color = KikuTheme.colors.ink, fontSize = 15.sp)
        Text("Choose an enrolled profile below. You can switch during a meeting; " +
            "new speech uses that choice and old coaching cards are cleared. " +
            "Correct earlier turns separately in the transcript speaker editor.",
            color = KikuTheme.colors.inkMuted, fontSize = 12.sp)
        if (owner != null) QuietSecondaryButton("Clear owner selection", { onChooseOwner(null) },
            modifier = Modifier.testTag("owner-clear"))
    }
}
