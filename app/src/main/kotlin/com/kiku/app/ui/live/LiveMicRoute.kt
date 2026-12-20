package com.kiku.app.ui.live

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kiku.app.capture.MicrophoneRoute
import com.kiku.app.ui.KikuTheme

/** The recorder, not the saved preference or the headset output, supplies the active input. */
@Composable
internal fun LiveMicRoute(modifier: Modifier = Modifier) {
    val route by MicrophoneRoute.current.collectAsStateWithLifecycle()
    val mic = route ?: return
    Text(mic.line, modifier = modifier.testTag("live-mic-route"), fontSize = 13.sp,
        color = if (mic.actual == null) KikuTheme.colors.warn else KikuTheme.colors.inkMuted)
}
