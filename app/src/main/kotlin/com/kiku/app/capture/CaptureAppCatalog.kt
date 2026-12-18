// Platform boundaries catch OEM-thrown runtime exceptions and map them to a visible empty catalog; Error is not caught.
@file:Suppress("TooGenericExceptionCaught", "SwallowedException")

package com.kiku.app.capture

import android.content.Context
import android.content.Intent

/** A launcher app the reader can choose for per-app playback capture. */
data class CaptureApp(val packageName: String, val label: String, val uid: Int)

/**
 * The real app catalog for the playback scope (ADR-0030). It asks `PackageManager` for MAIN/LAUNCHER activities,
 * so it needs no `QUERY_ALL_PACKAGES`; the manifest `<queries>` entry is the launch intent itself. Apps without a
 * launcher activity, system players and isolated processes are therefore not selectable, which is an honest
 * limitation rather than a reason to list every installed package.
 *
 * Selecting one package whose UID is shared with a sibling captures the sibling too: `addMatchingUid` filters by
 * UID, not by package. [sharedUidPeers] is what the setup surface uses to say so.
 */
object CaptureAppCatalog {

    fun available(context: Context): List<CaptureApp> = try {
        val packageManager = context.packageManager
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val activities = packageManager.queryIntentActivities(launcherIntent, 0)
        val entries = activities.mapNotNull { resolved ->
            val packageName = resolved.activityInfo?.packageName ?: return@mapNotNull null
            val uid = try {
                packageManager.getApplicationInfo(packageName, 0).uid
            } catch (missing: android.content.pm.PackageManager.NameNotFoundException) {
                return@mapNotNull null
            }
            CaptureApp(packageName, resolved.loadLabel(packageManager).toString(), uid)
        }
        normalize(entries, ownPackage = context.packageName)
    } catch (failure: Exception) {
        emptyList()
    }

    /** Package de-duplication and ordering, separated so the catalog contract is testable on the JVM. */
    internal fun normalize(entries: List<CaptureApp>, ownPackage: String? = null): List<CaptureApp> =
        entries
            .filter { it.packageName.isNotBlank() && it.packageName != ownPackage }
            .distinctBy { it.packageName }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.label })

    /** Other visible packages that share [app]'s UID; capturing [app] also captures these. */
    fun sharedUidPeers(apps: List<CaptureApp>, app: CaptureApp): List<CaptureApp> =
        apps.filter { it.uid == app.uid && it.packageName != app.packageName }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.label })
}
