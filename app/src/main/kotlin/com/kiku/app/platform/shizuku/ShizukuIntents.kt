@file:Suppress("TooGenericExceptionCaught", "SwallowedException")

package com.kiku.app.platform.shizuku

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings

/**
 * Intent factories for the Shizuku setup surface. Returning an Intent is deliberate: the parent decides when the
 * reader opens the manager or app settings. Nothing here starts an activity, grants a permission, or starts the
 * Shizuku server.
 */
object ShizukuIntents {

    /**
     * The official Shizuku Manager application id, verified against the pinned provider AAR
     * (`rikka.shizuku.ShizukuProvider.MANAGER_APPLICATION_ID`, 13.1.5). `moe.shizuku.manager` is the permission
     * namespace declared by that AAR, not the manager package; using it for `getPackageInfo` reports an installed
     * manager as missing.
     */
    const val MANAGER_PACKAGE = "moe.shizuku.privileged.api"

    /** The provider's permission namespace; kept separate so no caller mistakes it for the application id. */
    const val MANAGER_PERMISSION_NAMESPACE = "moe.shizuku.manager"

    /**
     * True only when the manager package is visible to Kiku. The manifest must declare
     * `<package android:name="moe.shizuku.privileged.api" />`; without that query Android reports NameNotFound
     * even on a phone where the manager is installed, so an absent result is [null] (unknown), never [false]
     * (missing). The setup state therefore falls back to "not running", not "install the manager".
     */
    fun isManagerInstalled(context: Context): Boolean? = try {
        context.packageManager.getPackageInfo(MANAGER_PACKAGE, 0)
        true
    } catch (missing: PackageManager.NameNotFoundException) {
        null
    } catch (failure: Exception) {
        null
    }

    /** The manager's launcher intent; null when the manager is not installed or not visible to this app. */
    fun managerLaunchIntent(context: Context): Intent? =
        context.packageManager.getLaunchIntentForPackage(MANAGER_PACKAGE)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** The manager's app-info settings, for a reader who needs to inspect or re-arm Shizuku. */
    fun managerSettingsIntent(context: Context): Intent? {
        if (isManagerInstalled(context) != true) return null
        return Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$MANAGER_PACKAGE"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    /** Kiku's own app settings, where the reader can inspect the installed app and its permissions. */
    fun appSettingsIntent(context: Context): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}
