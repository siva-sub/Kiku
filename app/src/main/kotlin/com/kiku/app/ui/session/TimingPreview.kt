package com.kiku.app.ui.session

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import java.io.File
import kotlinx.coroutines.delay

/** A short local playback item, not a timer. Never moves the meeting cursor or spills past the clip. */
internal class TimingPreview(context: Context, private val file: File) : Player.Listener {
    // First play and disposal both run on main. Typing or stepping through turns needs no decoder.
    private val playback = lazy(LazyThreadSafetyMode.NONE) {
        ExoPlayer.Builder(context).build().also { it.addListener(this) }
    }
    private val player by playback

    var range by mutableStateOf<TurnRange?>(null)
        private set
    var position by mutableStateOf<Long?>(null)
        private set
    var failed by mutableStateOf(false)
        private set

    fun toggle(clip: TurnRange) {
        if (range == clip) {
            stop()
            return
        }
        failed = false
        range = clip
        position = clip.start
        val bounds = MediaItem.ClippingConfiguration.Builder()
            .setStartPositionMs(clip.start).setEndPositionMs(clip.end).build()
        val item = MediaItem.Builder().setUri(file.toURI().toString()).setClippingConfiguration(bounds).build()
        player.setMediaItem(item)
        player.prepare()
        player.play()
    }

    suspend fun follow() {
        while (range != null) {
            position = range?.let { (it.start + player.currentPosition).coerceIn(it.start, it.end) }
            delay(45)
        }
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        if (playbackState == Player.STATE_ENDED) clear()
    }

    override fun onPlayerError(error: PlaybackException) {
        failed = true
        clear()
    }

    private fun clear() {
        range = null
        position = null
    }

    fun stop() {
        if (range != null) {
            clear()
            player.stop()
        }
    }

    fun close() {
        if (!playback.isInitialized()) return
        player.removeListener(this)
        player.release()
    }
}

@Composable
internal fun rememberTimingPreview(file: File?): TimingPreview? {
    if (file == null) return null
    val owner = LocalLifecycleOwner.current
    val context = LocalContext.current
    val preview = remember(owner, file) { TimingPreview(context, file) }
    DisposableEffect(preview) {
        val stop = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) preview.stop()
        }
        owner.lifecycle.addObserver(stop)
        onDispose {
            owner.lifecycle.removeObserver(stop)
            preview.close()
        }
    }
    LaunchedEffect(preview, preview.range) { preview.follow() }
    return preview
}
