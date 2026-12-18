package com.kiku.app.ui.live

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.ChipTone
import com.kiku.app.ui.components.QuietChip
import com.kiku.app.ui.components.QuietPrimaryButton
import com.kiku.app.ui.components.QuietSecondaryButton
import com.kiku.app.ui.components.QuietSheet
import com.kiku.app.ui.roleLabel
import com.kiku.pipeline.gateway.Role

/**
 * ADR-0022's per-session consent. It names the role and what would leave, and offers exactly two actions.
 * There is deliberately no "remember" affordance: a standing consent is consent nobody remembers.
 */
@Composable
fun EgressConsentSheet(
    role: Role,
    description: String,
    onGrant: () -> Unit,
    onRefuse: () -> Unit,
    onDismiss: () -> Unit
) {
    val colors = KikuTheme.colors
    QuietSheet(
        title = "Allow this request to leave the phone?",
        onDismiss = {
            onRefuse()
            onDismiss()
        },
        modifier = Modifier.testTag("egress-sheet")
    ) {
        QuietChip(roleLabel(role), tone = ChipTone.WARN)
        Spacer(Modifier.height(8.dp))
        Text(description, color = colors.ink, fontSize = 15.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(8.dp))
        Text(
            "This consent is for this meeting only. The role, provider, bytes and duration are written to the " +
                "session file as x_kiku_egress so you can audit it afterwards.",
            color = colors.inkMuted,
            fontSize = 13.sp
        )
        Spacer(Modifier.height(8.dp))
        Text(
            "No key is shown, no request is retried on another host, and refusing keeps the request on this " +
                "device or lets it fail with a named reason.",
            color = colors.inkMuted,
            fontSize = 12.sp
        )
        Spacer(Modifier.height(16.dp))
        QuietPrimaryButton(
            "Allow for this meeting",
            onClick = {
                onGrant()
                onDismiss()
            },
            modifier = Modifier.testTag("egress-allow")
        )
        Spacer(Modifier.height(8.dp))
        QuietSecondaryButton(
            "Keep on device",
            onClick = {
                onRefuse()
                onDismiss()
            },
            modifier = Modifier.testTag("egress-refuse")
        )
    }
}
