package com.kiku.app.probe

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * A microphone-typed foreground service that exists only so the device can be asked whether it will let one
 * start from the background (ADR-0003, `docs/design/android-api-contracts.md`).
 *
 * It never records anything. [outcome] records what happened, because the interesting failure surfaces either
 * at `startForegroundService()` (background restriction) or inside `startForeground()` (permission/type), and
 * the two mean different things.
 */
class MicProbeService : Service() {

    override fun onCreate() {
        super.onCreate()
        val result = runCatching {
            val manager = getSystemService(NotificationManager::class.java)
            if (manager.getNotificationChannel(CHANNEL) == null) {
                manager.createNotificationChannel(
                    NotificationChannel(CHANNEL, "Contract probe", NotificationManager.IMPORTANCE_LOW)
                )
            }
            val notification: Notification = Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle("Contract probe")
                .setContentText("Measuring microphone foreground-service rules")
                .build()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            } else {
                startForeground(NOTIF_ID, notification)
            }
        }
        outcome = result.fold(
            onSuccess = { Result.success(Unit) },
            onFailure = { Result.failure(it) }
        )
        latch.countDown()
        stopSelf()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "kiku-contract-probe"
        private const val NOTIF_ID = 4711

        @Volatile
        var outcome: Result<Unit>? = null

        /** Reset before each attempt; the service counts it down when it has either started or thrown. */
        @Volatile
        var latch: CountDownLatch = CountDownLatch(1)

        fun awaitReached(seconds: Long): Boolean = latch.await(seconds, TimeUnit.SECONDS)
    }
}
