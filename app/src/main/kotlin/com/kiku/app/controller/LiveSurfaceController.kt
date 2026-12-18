package com.kiku.app.controller

import kotlinx.coroutines.flow.StateFlow

/**
 * The only backend seam the overlay host may use.
 *
 * [state] must be a narrow immutable projection (see [LiveSurfaceState]); implementations must never expose
 * `AppSnapshot`, a transcript store, provider configuration or a model secret through it.
 *
 * [dispatch] implementations must re-check [LiveSurfaceAction.accepts] against [state] before doing anything;
 * the overlay also checks before calling, but the session can end between that check and this call. Stop must
 * route to the same production `AppController.stop` callback bound to [LiveSurfaceAction.expectedSessionId],
 * never to whichever session happens to be current.
 */
interface LiveSurfaceController {
    val state: StateFlow<LiveSurfaceState>

    fun dispatch(action: LiveSurfaceAction)

    /** Drops a session-bound action that no longer names the current session before it reaches [dispatch]. */
    fun dispatchIfAccepted(action: LiveSurfaceAction) {
        if (action.accepts(state.value)) dispatch(action)
    }
}
