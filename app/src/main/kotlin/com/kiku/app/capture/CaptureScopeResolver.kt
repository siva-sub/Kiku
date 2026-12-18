@file:Suppress("SwallowedException")

package com.kiku.app.capture

import android.content.Context
import android.content.pm.PackageManager
import com.kiku.core.CaptureAppIdentity
import com.kiku.core.CaptureScope
import com.kiku.core.ResolvedCaptureScope

/** Resolves a package to its current UID; absent or invisible packages return null rather than a guess. */
fun interface AppUidLookup {
    fun uidOf(packageName: String): Int?
}

/**
 * The production lookup. It uses the same `PackageManager` visibility the rest of the app has; no
 * `QUERY_ALL_PACKAGES` permission exists. A package selected from the launcher catalog stays visible because the
 * catalog's MAIN/LAUNCHER query exposes it (see CaptureAppCatalog and ADR-0030).
 */
class AndroidAppUidLookup(private val context: Context) : AppUidLookup {

    override fun uidOf(packageName: String): Int? = try {
        context.packageManager.getApplicationInfo(packageName, 0).uid
    } catch (missing: PackageManager.NameNotFoundException) {
        null
    }
}

sealed interface ScopeResolution {
    data class Resolved(val scope: ResolvedCaptureScope) : ScopeResolution
    data class Rejected(val error: CaptureError) : ScopeResolution
}

/**
 * Turns the persisted choice into the frozen scope a prepared request carries (ADR-0030). This runs from the
 * visible activity, when package visibility and UIDs are current. Nothing here widens an empty or unavailable
 * selection to [ResolvedCaptureScope.AllEligible].
 */
object CaptureScopeResolver {

    fun resolve(scope: CaptureScope, lookup: AppUidLookup): ScopeResolution = when (scope) {
        CaptureScope.AllEligible -> ScopeResolution.Resolved(ResolvedCaptureScope.AllEligible)
        is CaptureScope.SelectedApps -> resolveSelected(scope, lookup)
    }

    /**
     * Re-checks a frozen selection immediately before a playback source opens. A package that was uninstalled,
     * hidden, or reinstalled with a new UID is a named failure; the frozen UID is never reused for the replacement.
     */
    fun verify(scope: ResolvedCaptureScope, lookup: AppUidLookup): CaptureError? = when (scope) {
        ResolvedCaptureScope.AllEligible -> null
        is ResolvedCaptureScope.SelectedApps -> scope.apps.firstNotNullOfOrNull { app ->
            when (lookup.uidOf(app.packageName)) {
                null -> CaptureError(
                    CaptureErrorCode.CAPTURE_SCOPE_UNAVAILABLE,
                    "A selected app is no longer available; choose the apps again"
                )
                app.uid -> null
                else -> CaptureError(
                    CaptureErrorCode.CAPTURE_SCOPE_CHANGED,
                    "A selected app changed identity since it was selected; choose the apps again"
                )
            }
        }
    }

    private fun resolveSelected(scope: CaptureScope.SelectedApps, lookup: AppUidLookup): ScopeResolution {
        val packages = scope.packages.distinct()
        if (packages.isEmpty()) {
            return ScopeResolution.Rejected(
                CaptureError(
                    CaptureErrorCode.CAPTURE_SCOPE_EMPTY,
                    "Choose at least one app to capture; an empty selection never records every app"
                )
            )
        }
        val apps = mutableListOf<CaptureAppIdentity>()
        packages.forEach { packageName ->
            val uid = lookup.uidOf(packageName)
                ?: return ScopeResolution.Rejected(
                    CaptureError(
                        CaptureErrorCode.CAPTURE_SCOPE_UNAVAILABLE,
                        "A selected app is not available; choose the apps again"
                    )
                )
            apps += CaptureAppIdentity(packageName, uid)
        }
        return ScopeResolution.Resolved(ResolvedCaptureScope.SelectedApps(apps))
    }
}
