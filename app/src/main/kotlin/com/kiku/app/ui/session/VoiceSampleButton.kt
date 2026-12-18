package com.kiku.app.ui.session

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.kiku.app.R
import com.kiku.app.controller.ProfileSample
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.QuietSecondaryButton
import kotlinx.coroutines.CancellationException

/** Resolve anew on every tap. Never resume a private clip after leaving the app. */
@Composable
internal fun VoiceSampleButton(enabled: Boolean, load: suspend () -> ProfileSample?) {
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val available = enabled && lifecycle == Lifecycle.State.RESUMED
    var pending by remember { mutableStateOf(false) }
    var missing by remember { mutableStateOf(false) }
    var sample by remember { mutableStateOf<ProfileSample?>(null) }
    val preview = rememberTimingPreview(sample?.file)
    LaunchedEffect(pending, available) {
        if (!available) {
            pending = false
            sample = null
        } else if (pending) {
            sample = try {
                load()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            missing = sample == null
            pending = false
        }
    }
    LaunchedEffect(sample, available) {
        val clip = sample ?: return@LaunchedEffect
        if (available) preview?.toggle(TurnRange(clip.startMs, clip.endMs))
    }
    val playing = preview?.range != null
    SamplePlaybackControl(available, playing, pending) {
        preview?.stop()
        sample = null
        missing = false
        pending = !playing && !pending
    }
    SampleNotice(enabled, missing, preview?.failed == true)
}

@Composable
private fun SamplePlaybackControl(available: Boolean, playing: Boolean, pending: Boolean, onClick: () -> Unit) {
    val label = when {
        playing -> "Stop sample"
        pending -> "Cancel lookup"
        else -> "Play voice sample"
    }
    QuietSecondaryButton(label, onClick, enabled = available, modifier = Modifier.testTag("speaker-sample"),
        icon = if (playing || pending) R.drawable.ic_stop else R.drawable.ic_play)
}

@Composable
private fun SampleNotice(enabled: Boolean, missing: Boolean, failed: Boolean) {
    val message = when {
        !enabled -> "Finish recording or processing before playing a sample."
        missing -> "No clear, linked recording is available. A voiceprint alone can’t be played."
        failed -> "This audio couldn’t be played."
        else -> return
    }
    Text(message, color = KikuTheme.colors.inkMuted, style = MaterialTheme.typography.bodySmall,
        modifier = Modifier.testTag("speaker-sample-missing"))
}
