package com.kiku.app.capture

import com.kiku.core.ResolvedCaptureScope

/**
 * The playback filter derived from a frozen scope (ADR-0030): the platform's eligible usages plus include-only
 * UID matches. There is deliberately no exclude field — the platform forbids mixing `addMatchingUid` and
 * `excludeUid`, and an empty UID list means "all eligible", never "no UIDs".
 */
internal data class PlaybackCaptureRules(
    val usages: List<Int>,
    val uids: List<Int>
) {
    val matchesAllUids: Boolean get() = uids.isEmpty()
    val uidCount: Int? get() = if (matchesAllUids) null else uids.size

    companion object {
        fun of(scope: ResolvedCaptureScope, usages: List<Int>): PlaybackCaptureRules =
            PlaybackCaptureRules(usages, (scope as? ResolvedCaptureScope.SelectedApps)?.uids.orEmpty())
    }
}
