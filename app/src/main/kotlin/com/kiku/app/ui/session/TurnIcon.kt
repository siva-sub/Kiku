package com.kiku.app.ui.session

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.kiku.app.ui.KikuTheme

@Composable
internal fun TurnIcon(
    @DrawableRes icon: Int, label: String, onClick: () -> Unit, modifier: Modifier = Modifier,
    enabled: Boolean = true, tint: Color = KikuTheme.colors.ink
) {
    IconButton(onClick, modifier.size(48.dp), enabled = enabled) {
        Icon(painterResource(icon), label, Modifier.size(22.dp),
            tint = if (enabled) tint else KikuTheme.colors.inkMuted.copy(alpha = 0.42f))
    }
}
