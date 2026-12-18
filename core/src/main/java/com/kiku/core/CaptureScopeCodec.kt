package com.kiku.core

/**
 * The persisted form of [CaptureScope] (ADR-0030). Only package names are stored; UIDs are resolved at prepare.
 * A value that is not understood decodes to an empty [CaptureScope.SelectedApps], never to [CaptureScope.AllEligible],
 * because corrupt state must fail closed rather than record every app.
 */
object CaptureScopeCodec {

    const val ALL_ELIGIBLE = "all-eligible"
    const val SELECTED_PREFIX = "selected-apps:"

    fun encode(scope: CaptureScope): String = when (scope) {
        CaptureScope.AllEligible -> ALL_ELIGIBLE
        is CaptureScope.SelectedApps -> SELECTED_PREFIX + scope.packages.joinToString(",")
    }

    fun decode(value: String?): CaptureScope = when {
        value == null -> CaptureScope.AllEligible
        value == ALL_ELIGIBLE -> CaptureScope.AllEligible
        value.startsWith(SELECTED_PREFIX) ->
            CaptureScope.SelectedApps.of(value.removePrefix(SELECTED_PREFIX).split(','))
        else -> CaptureScope.SelectedApps(emptyList())
    }
}
