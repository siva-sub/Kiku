package com.kiku.app.capture

import android.content.Context
import android.content.SharedPreferences
import com.kiku.core.CaptureScope

/**
 * The visible-activity seam the controller calls at prepare (ADR-0030): read the persisted package names, resolve
 * them to UIDs now, and freeze the result into [CaptureRequest.captureScope]. Nothing in the service resolves a
 * package later, so a long recording cannot drift onto a replaced app's UID.
 */
class CaptureScopePreparation(
    private val context: Context,
    preferences: SharedPreferences
) {
    private val settings = CaptureScopeSettings(SharedPreferencesCaptureScopeStorage(preferences))

    fun load(): CaptureScope = settings.load()

    fun save(scope: CaptureScope) = settings.save(scope)

    fun catalog(): List<CaptureApp> = CaptureAppCatalog.available(context)

    fun resolve(): ScopeResolution =
        CaptureScopeResolver.resolve(settings.load(), AndroidAppUidLookup(context))
}
