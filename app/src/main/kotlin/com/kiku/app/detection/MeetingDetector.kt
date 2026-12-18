package com.kiku.app.detection

import android.Manifest
import android.app.KeyguardManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.kiku.app.MainActivity
import com.kiku.pipeline.meeting.MeetingPrompt
import com.kiku.pipeline.meeting.MeetingPromptPolicy
import com.kiku.pipeline.meeting.MeetingSignal

/** Best-effort while the process lives; observes activation only and never opens a microphone. */
class MeetingDetector(private val context: Context, private val isRecording: () -> Boolean) : AutoCloseable {
    private val worker = HandlerThread("kiku-meeting-detection")
    private lateinit var handler: Handler
    private val audio = context.getSystemService(AudioManager::class.java)
    private val policy = MeetingPromptPolicy()
    private var recordingActive = false
    private var started = false
    private val preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
    private val callback = object : AudioManager.AudioRecordingCallback() {
        override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>) {
            recordingActive = configs.any { !it.isClientSilenced }
            evaluate()
        }
    }
    private val scan = object : Runnable {
        override fun run() { evaluate(); handler.postDelayed(this, 30_000) }
    }

    fun start() {
        if (started) return
        started = true
        worker.start(); handler = Handler(worker.looper)
        val notifications = context.getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(NotificationChannel(CHANNEL, "Meeting prompts", NotificationManager.IMPORTANCE_DEFAULT))
        audio.registerAudioRecordingCallback(callback, handler)
        handler.post(scan)
    }

    override fun close() {
        if (!started) return
        started = false
        audio.unregisterAudioRecordingCallback(callback)
        handler.removeCallbacksAndMessages(null)
        worker.quitSafely()
    }

    private fun evaluate() {
        if (!started) return
        val unlocked = context.getSystemService(PowerManager::class.java).isInteractive &&
            !context.getSystemService(KeyguardManager::class.java).isKeyguardLocked
        val now = System.currentTimeMillis()
        val foreground = foregroundPackage(now)
        if (foreground != null && preferences.getLong("suppress:$foreground", 0) > now) return
        val calendar = CalendarNames(context).current(now)
        val prompt = policy.evaluate(MeetingSignal(foreground, recordingActive, unlocked, isRecording(),
            calendar?.id, calendar?.title), now) ?: return
        val last = preferences.getLong("seen:${prompt.key}", 0)
        if (last > 0 && now - last < 60 * 60_000) return
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        notify(prompt)
        preferences.edit().putLong("seen:${prompt.key}", now).apply()
    }

    private fun foregroundPackage(now: Long): String? {
        val usage = context.getSystemService(UsageStatsManager::class.java)
        val events = usage.queryEvents(now - 90_000, now)
        val event = UsageEvents.Event()
        var foreground: String? = null
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            if (event.eventType == UsageEvents.Event.ACTIVITY_RESUMED) foreground = event.packageName
        }
        return foreground
    }

    private fun notify(prompt: MeetingPrompt) {
        val start = Intent(context, MainActivity::class.java).apply {
            action = ACTION_START
            putExtra("detectedTitle", prompt.title)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val startAction = PendingIntent.getActivity(context, 71, start, flags)
        fun dismissal(action: String): PendingIntent = PendingIntent.getBroadcast(context, action.hashCode(),
            Intent(context, DetectionActionReceiver::class.java).setAction(action)
                .putExtra("package", prompt.packageName), flags)
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Record ${prompt.title}?")
            .setContentText("Nothing is recorded until you open Kiku and tap Start.")
            .setContentIntent(startAction).setAutoCancel(true)
            .addAction(0, "Start", startAction)
            .addAction(0, "Not a meeting", dismissal(ACTION_IGNORE))
            .addAction(0, "Dismiss", dismissal(ACTION_DISMISS)).build()
        context.getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification)
    }

    companion object {
        const val ACTION_START = "com.kiku.app.DETECTED_START"
        const val ACTION_IGNORE = "com.kiku.app.DETECTION_IGNORE"
        const val ACTION_DISMISS = "com.kiku.app.DETECTION_DISMISS"
        const val PREFERENCES = "meeting-detection"
        const val NOTIFICATION_ID = 7401
        private const val CHANNEL = "meeting-prompts"
    }
}
