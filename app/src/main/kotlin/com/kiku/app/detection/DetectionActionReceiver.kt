package com.kiku.app.detection

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Only suppresses/dismisses prompts. A broadcast can never acquire the microphone. */
class DetectionActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == MeetingDetector.ACTION_IGNORE) {
            intent.getStringExtra("package")?.takeIf { it.isNotBlank() }?.let { name ->
                context.getSharedPreferences(MeetingDetector.PREFERENCES, Context.MODE_PRIVATE).edit()
                    .putLong("suppress:$name", System.currentTimeMillis() + 60 * 60_000).apply()
            }
        }
        context.getSystemService(NotificationManager::class.java).cancel(MeetingDetector.NOTIFICATION_ID)
    }
}
