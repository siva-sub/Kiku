package com.kiku.app.capture

import android.content.SharedPreferences
import com.kiku.core.CaptureScope
import com.kiku.core.CaptureScopeCodec

/** The string slot the capture scope lives in; a narrow seam so persistence is tested without Android. */
interface CaptureScopeStorage {
    fun read(): String?
    fun write(value: String)
}

/** [CaptureScopeCodec] is the only format; this class owns the preference key and the app's settings file. */
class SharedPreferencesCaptureScopeStorage(
    private val preferences: SharedPreferences,
    private val key: String = KEY
) : CaptureScopeStorage {

    override fun read(): String? = preferences.getString(key, null)

    override fun write(value: String) {
        preferences.edit().putString(key, value).apply()
    }

    companion object {
        const val KEY = "capture-scope"
    }
}

/**
 * Reads and writes the explicit capture scope (ADR-0030). Only package names are persisted; the visible activity
 * resolves them to UIDs at prepare. A corrupt value loads as an empty selected scope and is rejected there.
 */
class CaptureScopeSettings(private val storage: CaptureScopeStorage) {

    fun load(): CaptureScope = CaptureScopeCodec.decode(storage.read())

    fun save(scope: CaptureScope) {
        storage.write(CaptureScopeCodec.encode(scope))
    }

    fun selectAll() = save(CaptureScope.AllEligible)

    fun select(packages: Iterable<String>) = save(CaptureScope.SelectedApps.of(packages))

    fun selectedPackages(): List<String> = when (val scope = load()) {
        CaptureScope.AllEligible -> emptyList()
        is CaptureScope.SelectedApps -> scope.packages
    }
}
