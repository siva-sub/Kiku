package com.kiku.app.capture

import com.kiku.app.KikuControllerHost
import com.kiku.app.controller.promptApproval

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.kiku.app.MainActivity
import com.kiku.core.CaptureTier
import java.util.Locale

/**
 * The ongoing-session notification is the reader's guarantee that a meeting is being recorded and their only
 * stop control when the app is not on screen (recording-ux §6, components.md `RecordingNotification`).
 * Elapsed time is text rather than `setUsesChronometer` because the chronometer would count paused time.
 */
object CaptureNotification {

    const val CHANNEL_ID = "kiku.capture"
    const val NOTIFICATION_ID = 41
    const val PROCESSING_TEXT = "Processing meeting · recording stopped"

    fun createChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Recording",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "An ongoing Kiku meeting"
            setShowBadge(false)
            setSound(null, null)
            enableVibration(false)
        }
        manager.createNotificationChannel(channel)
    }

    fun build(context: Context, state: CaptureState): Notification {
        val paused = state.phase == CapturePhase.PAUSED
        val actions = mutableListOf<NotificationCompat.Action>()
        actions += NotificationCompat.Action(
            if (paused) com.kiku.app.R.drawable.ic_capture_play else com.kiku.app.R.drawable.ic_capture_pause,
            if (paused) "Resume" else "Pause",
            actionIntent(context, CaptureService.ACTION_TOGGLE_PAUSE, 1)
        )
        actions += NotificationCompat.Action(
            com.kiku.app.R.drawable.ic_capture_mute,
            if (state.muted) "Unmute" else "Mute",
            actionIntent(context, CaptureService.ACTION_TOGGLE_MUTE, 2)
        )
        actions += NotificationCompat.Action(
            com.kiku.app.R.drawable.ic_capture_stop,
            "Stop & save",
            actionIntent(context, CaptureService.ACTION_STOP, 3, state.sessionId)
        )
        val status = when {
            paused -> "Paused"
            state.muted -> "Microphone muted"
            else -> tierLabel(state.tier)
        }
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(com.kiku.app.R.drawable.ic_capture)
            .setContentTitle("Kiku is recording")
            .setContentText("${formatElapsed(state.elapsedMs)} · $status")
            .setSubText(state.notice ?: KikuControllerHost.controllerOrNull()?.state?.value
                ?.promptApproval(state.sessionId)?.text)
            .setContentIntent(openAppIntent(context))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(actions[0])
            .addAction(actions[1])
            .addAction(actions[2])
            .build()
    }

    /**
     * The post-capture hold's notification. It deliberately has no pause/mute/stop actions: the microphone is
     * closed, so those controls would lie. Its only action is the content intent that opens Kiku.
     */
    fun buildProcessing(context: Context, message: String): Notification {
        val open = openAppIntent(context)
        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(com.kiku.app.R.drawable.ic_capture)
            .setContentTitle("Kiku is processing")
            .setContentText(PROCESSING_TEXT)
            .setSubText(message)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        if (open != null) {
            builder.addAction(com.kiku.app.R.drawable.ic_capture, "Open Kiku", open)
        }
        return builder.build()
    }

    /** Android can hide just the Recording channel even when notifications are enabled for the app. */
    fun areNotificationsEnabled(context: Context): Boolean {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false
        val importance = manager.getNotificationChannel(CHANNEL_ID)?.importance
        return controlsAvailable(manager.areNotificationsEnabled(), importance)
    }

    internal fun controlsAvailable(appEnabled: Boolean, channelImportance: Int?): Boolean =
        appEnabled && channelImportance != null && channelImportance > NotificationManager.IMPORTANCE_NONE

    fun formatElapsed(ms: Long): String {
        val totalSeconds = (ms / 1000L).coerceAtLeast(0L)
        val hours = totalSeconds / 3_600L
        val minutes = (totalSeconds / 60L) % 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0) {
            String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.ROOT, "%02d:%02d", minutes, seconds)
        }
    }

    private fun tierLabel(tier: CaptureTier): String = when (tier) {
        CaptureTier.MIC_ONLY -> "Microphone"
        CaptureTier.PLAYBACK -> "Microphone + app audio"
        CaptureTier.PRIVILEGED -> "Microphone + call downlink"
    }

    private fun actionIntent(context: Context, action: String, requestCode: Int, id: String? = null): PendingIntent {
        val intent = Intent(context, CaptureService::class.java).setAction(action).setIdentifier(id)
        return PendingIntent.getService(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun openAppIntent(context: Context): PendingIntent? {
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return null
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return PendingIntent.getActivity(
            context,
            0,
            launch,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
