package com.kiku.app.capture

import com.kiku.core.CaptureTier
import com.kiku.core.ResolvedCaptureScope

/**
 * The source facts the parent may persist with a session (ADR-0030). UIDs stay out: they are volatile and would
 * become a stale app identity in the meeting file. What remains is the tier, its honest capability profile, and
 * the package names the reader selected.
 */
data class CaptureSourceMetadata(
    val tier: CaptureTier,
    val profile: CaptureProfile,
    val allEligible: Boolean,
    val selectedPackages: List<String>
)

fun captureSourceMetadata(tier: CaptureTier, scope: ResolvedCaptureScope): CaptureSourceMetadata =
    CaptureSourceMetadata(
        tier = tier,
        profile = CaptureProfiles.of(tier),
        allEligible = scope == ResolvedCaptureScope.AllEligible,
        selectedPackages = (scope as? ResolvedCaptureScope.SelectedApps)?.apps?.map { it.packageName }.orEmpty()
    )

fun CaptureRequest.sourceMetadata(): CaptureSourceMetadata = captureSourceMetadata(tier, captureScope)
