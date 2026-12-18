package com.kiku.core

/**
 * Which other apps' playback the playback tier may capture (ADR-0030). The choice is explicit and immutable:
 * [AllEligible] keeps the platform's broad media filter, and [SelectedApps] names the packages once. UIDs are
 * not persisted; they are resolved when the visible activity prepares a session, because an app's UID can change
 * across uninstall/reinstall and shared UIDs cover more than one package.
 */
sealed interface CaptureScope {
    /** Every player the platform's `AudioPlaybackCapture` policy makes eligible. */
    data object AllEligible : CaptureScope

    /**
     * Only these packages. An empty list is representable so a corrupt or cleared preference can be rejected
     * later; it must never be widened to [AllEligible] (ADR-0030).
     */
    data class SelectedApps(val packages: List<String>) : CaptureScope {
        init {
            require(packages.none { it.isBlank() }) { "a selected package name must not be blank" }
        }

        companion object {
            /** Trimmed, blank-free and de-duplicated, preserving order. */
            fun of(packages: Iterable<String>): SelectedApps =
                SelectedApps(packages.map(String::trim).filter(String::isNotEmpty).distinct())
        }
    }
}

/** One package and the UID it resolved to when the visible activity prepared the session. */
data class CaptureAppIdentity(val packageName: String, val uid: Int) {
    init {
        require(packageName.isNotBlank()) { "a captured app needs a package name" }
        require(uid >= 0) { "a captured app needs a non-negative uid" }
    }
}

/**
 * The frozen scope a prepared session runs with. [SelectedApps] cannot be empty: the resolver rejects an empty
 * preference before a request is built, so a session can never silently widen to all eligible players.
 */
sealed interface ResolvedCaptureScope {
    data object AllEligible : ResolvedCaptureScope

    data class SelectedApps(val apps: List<CaptureAppIdentity>) : ResolvedCaptureScope {
        init {
            require(apps.isNotEmpty()) { "a selected capture scope needs at least one resolved app" }
        }

        /** Distinct UIDs: repeated `addMatchingUid` calls are OR, and shared UIDs must not be counted twice. */
        val uids: List<Int> get() = apps.map { it.uid }.distinct()
    }
}
