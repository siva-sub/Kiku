package com.kiku.app.files

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.kiku.app.KikuControllerHost
import com.kiku.app.MainActivity
import com.kiku.app.R
import com.kiku.app.controller.AppSnapshot
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch

private const val CHANNEL = "kiku.import"
private const val NOTIFICATION_ID = 42
private const val ACTION_HOLD = "com.kiku.app.files.HOLD_IMPORT"
private const val ACTION_STOP = "com.kiku.app.files.STOP_IMPORT"
private const val WAKE_LIMIT_MS = 6 * 60 * 60 * 1_000L

/** Holds grants and CPU time for one user-confirmed queue. Only the controller reads or processes audio. */
internal class ImportProgressService : Service() {
    private val scope = MainScope()
    private var observer: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var activeBatch: String? = null
    private var latestStartId = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        if (intent?.action == ACTION_HOLD) {
            hold(intent.identifier)
        } else {
            if (intent?.action == ACTION_STOP) stopQueue(intent.identifier)
            if (observer == null) stopSelfResult(startId)
        }
        return START_NOT_STICKY
    }

    @Suppress("TooGenericExceptionCaught") // Android may refuse promotion even after accepting the start.
    private fun hold(batchId: String?) {
        val state = KikuControllerHost.controllerOrNull()?.state
        val progress = ImportProgress.from(state?.value)
        // Each append brings fresh URI grants, but must not reset the clock or create a second observer.
        if (progress.matches(activeBatch)) return
        release()
        try {
            val manager = requireNotNull(getSystemService(NotificationManager::class.java))
            val channel = NotificationChannel(CHANNEL, "Audio imports", NotificationManager.IMPORTANCE_LOW)
            channel.setShowBadge(false)
            manager.createNotificationChannel(channel)
            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            }
            // Promotion is required even if notifications are blocked or a short import already finished.
            startForeground(NOTIFICATION_ID, progress.notification(this), type)
            if (state == null || !progress.matches(batchId)) return finish()
            activeBatch = batchId
            val power = requireNotNull(getSystemService(PowerManager::class.java))
            wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Kiku:AudioImport").apply {
                setReferenceCounted(false)
                acquire(WAKE_LIMIT_MS)
            }
            observer = scope.launch {
                progress.updates(state).collect { updateNotification(manager, it) }
                finish()
            }
        } catch (_: RuntimeException) {
            stopQueue(batchId)
            finish()
        }
    }

    private fun updateNotification(manager: NotificationManager, progress: ImportProgress) {
        try {
            if (manager.areNotificationsEnabled()) manager.notify(NOTIFICATION_ID, progress.notification(this))
        } catch (_: SecurityException) {
            // Losing POST_NOTIFICATIONS must not cancel a confirmed import.
        }
    }

    private fun stopQueue(batchId: String?) {
        val controller = KikuControllerHost.controllerOrNull() ?: return
        if (ImportProgress.from(controller.state.value).matches(batchId)) controller.stop()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        stopQueue(activeBatch)
        release()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun finish() {
        release()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelfResult(latestStartId)
    }

    private fun release() {
        observer?.cancel()
        observer = null
        activeBatch = null
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    override fun onDestroy() {
        release()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        /** Call from a visible request, including appends. A rejected start must fail the caller’s handoff. */
        fun start(context: Context, uris: List<Uri>) {
            val request = Intent(context, ImportProgressService::class.java).apply {
                action = ACTION_HOLD
                identifier = KikuControllerHost.controllerOrNull()?.state?.value?.importBatchId
                if (uris.isNotEmpty()) {
                    val clip = ClipData.newRawUri("Audio", uris.first())
                    uris.drop(1).forEach { clip.addItem(ClipData.Item(it)) }
                    clipData = clip
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            }
            checkNotNull(context.startForegroundService(request))
        }
    }
}

/** Only task type, counts and progress may cross into notifications. No text, names, paths or provider details. */
@ConsistentCopyVisibility
internal data class ImportProgress private constructor(
    private val batchId: String?, val text: String?, val percent: Int?, private val replay: Boolean = false
) {
    fun matches(id: String?): Boolean = id != null && batchId == id

    /** Sample only the notification updates, never the end of the foreground hold. */
    @OptIn(FlowPreview::class)
    fun updates(state: StateFlow<AppSnapshot>): Flow<ImportProgress> = state.map { from(it) }
        .takeWhile { it.matches(batchId) }
        .sample(1_000L)
        .distinctUntilChanged()
        .dropWhile { it == this }

    fun notification(context: Context): Notification {
        val open = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val builder = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notes)
            .setContentTitle("Processing audio")
            .setContentText(text)
            .setProgress(100, percent ?: 0, percent == null)
            .setContentIntent(PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_IMMUTABLE))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        if (batchId != null) {
            // Unlike extras, the identifier participates in PendingIntent identity across queues.
            val stop = Intent(context, ImportProgressService::class.java).setAction(ACTION_STOP).setIdentifier(batchId)
            val action = PendingIntent.getService(context, 0, stop, PendingIntent.FLAG_IMMUTABLE)
            builder.addAction(R.drawable.ic_stop, if (replay) "Cancel rerun" else "Stop queue", action)
        }
        return builder.build()
    }

    companion object {
        fun from(state: AppSnapshot?): ImportProgress {
            if (state == null || !state.importingAudio) return ImportProgress(null, null, null)
            val position = state.importPosition.coerceAtLeast(1)
            val total = position + state.importRemaining.coerceAtLeast(0)
            val percent = state.finalProgress?.let { (it.coerceIn(0.0, 1.0) * 100).toInt() }
            val task = if (state.reprocessing) "New transcript" else "File $position of $total"
            val pending = state.pendingEgressRole == com.kiku.pipeline.gateway.Role.ASR
            val text = if (pending) "Open Kiku to approve audio sharing" else task + (percent?.let { " · $it%" } ?: "")
            return ImportProgress(state.importBatchId, text, percent, state.reprocessing)
        }
    }
}
