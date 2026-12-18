package com.kiku.app.ui.settings

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiku.app.controller.AppController
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.controller.allowedThinkingLevels
import com.kiku.app.controller.textRoles
import com.kiku.app.controller.usesDeepSeek
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.EffortMenu
import com.kiku.pipeline.gateway.Role

@Composable
internal fun ThinkingSettings(snapshot: AppSnapshot, controller: AppController) {
    val roles = textRoles.filter { snapshot.usesDeepSeek(it) }
    if (roles.isEmpty()) return
    SettingsCard(Modifier.padding(bottom = 12.dp)) {
        Text("DeepSeek thinking", color = KikuTheme.colors.ink, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
        Text("Off gives the fastest replies. Higher levels can use more time and tokens. " +
            "You can override the default for a single request.", color = KikuTheme.colors.inkMuted, fontSize = 14.sp)
        roles.forEach { role ->
            val label = when (role) {
                Role.SUGGESTIONS -> "Live prompts & Ask"
                Role.NOTES -> "Notes"
                else -> "Library chat"
            }
            EffortMenu(label, role, snapshot.thinkingFor(role), null, snapshot.allowedThinkingLevels(role)) { level ->
                if (level != null) controller.setThinkingLevel(role, level)
            }
        }
    }
}
