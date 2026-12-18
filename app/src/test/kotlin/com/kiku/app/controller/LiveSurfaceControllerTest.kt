package com.kiku.app.controller

import com.kiku.core.SessionPhase
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Test

class LiveSurfaceControllerTest {
    @Test
    fun `the send path drops a stop for a replaced session and keeps the current one`() {
        val sent = mutableListOf<LiveSurfaceAction>()
        val controller = object : LiveSurfaceController {
            override val state = MutableStateFlow(
                LiveSurfaceState(sessionId = "session-b", phase = SessionPhase.RECORDING)
            )

            override fun dispatch(action: LiveSurfaceAction) {
                sent += action
            }
        }

        controller.dispatchIfAccepted(LiveSurfaceAction.Stop("session-a"))
        controller.dispatchIfAccepted(LiveSurfaceAction.Stop("session-b"))

        assertEquals(listOf(LiveSurfaceAction.Stop("session-b")), sent)
    }
}
