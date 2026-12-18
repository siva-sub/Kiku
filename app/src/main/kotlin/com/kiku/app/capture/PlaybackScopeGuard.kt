package com.kiku.app.capture

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import com.kiku.core.CaptureAppIdentity

/**
 * Pure lifecycle check for a frozen selected-app scope. [PlaybackSource] verifies every package once before it
 * opens; this guard answers what happens when the platform later reports a package event while capture is live.
 *
 * Only packages in the frozen selection are interesting. A same-UID update is harmless; a removed package or a
 * replaced UID means the frozen filter can no longer be trusted. The reasons are constant strings: no package
 * name, UID or transcript content is ever returned or logged.
 */
internal class SelectedUidScopeGuard(apps: List<CaptureAppIdentity>) {

    private val expectedUids: Map<String, Int> = apps.associate { it.packageName to it.uid }
    private var violation: String? = null

    fun onPackageEvent(packageName: String, currentUid: Int?): String? {
        val expected = expectedUids[packageName] ?: return null
        if (currentUid != null && currentUid == expected) return null
        if (violation != null) return null
        violation = if (currentUid == null) REASON_PACKAGE_REMOVED else REASON_UID_CHANGED
        return violation
    }

    companion object {
        const val REASON_PACKAGE_REMOVED = "capture-scope-removed"
        const val REASON_UID_CHANGED = "capture-scope-changed"
    }
}

/**
 * Watches package add/remove/replace/change broadcasts only while a selected-scope [PlaybackSource] is open. It is
 * protected to the selected packages by [SelectedUidScopeGuard], so an unrelated install/update never stops the
 * remote stream or widens the filter. [stop] unregisters the receiver on every source exit.
 */
internal class SelectedUidScopeMonitor(
    private val context: Context,
    private val uidLookup: AppUidLookup,
    apps: List<CaptureAppIdentity>,
    private val onViolation: (String) -> Unit
) {
    private val guard = SelectedUidScopeGuard(apps)
    private var registered = false

    fun start() {
        if (registered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        registered = true
    }

    fun stop() {
        if (!registered) return
        registered = false
        runCatching { context.unregisterReceiver(receiver) }
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val packageName = intent?.data?.schemeSpecificPart ?: return
            val removed = intent.action == Intent.ACTION_PACKAGE_REMOVED &&
                !intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)
            val currentUid = if (removed) null else uidLookup.uidOf(packageName)
            guard.onPackageEvent(packageName, currentUid)?.let(onViolation)
        }
    }
}
