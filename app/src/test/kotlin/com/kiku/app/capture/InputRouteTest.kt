package com.kiku.app.capture

import android.media.AudioDeviceInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class InputRouteTest {
    private val phone = MicrophonePort(1, AudioDeviceInfo.TYPE_BUILTIN_MIC)
    private val output = MicrophonePort(2, AudioDeviceInfo.TYPE_BLUETOOTH_SCO)
    private val headset = output.copy(id = 3)
    private val ports = Devices()
    private var now = 0L
    private fun route(input: MicrophoneInput) = InputRoute(input, ports, { now }) {}

    @Test fun `wrong Bluetooth communication endpoint invalidates stale mic metadata during a read`() {
        val route = route(MicrophoneInput.BLUETOOTH)
        route.start {}
        assertEquals(320, route.read { 320 })
        assertThrows(InputUnavailable::class.java) {
            route.read { ports.communication = output.copy(id = 42); 320 }
        }
    }

    @Test fun `resume must not start on a different headset even if Android reuses the generic SCO input`() {
        val route = route(MicrophoneInput.BLUETOOTH)
        route.start {}
        assertEquals(320, route.read { 320 })
        route.stop()
        ports.outputs = listOf(output.copy(id = 77))
        ports.communication = ports.outputs.single()
        var restarted = false
        assertThrows(InputUnavailable::class.java) {
            route.start { restarted = true }
            route.read { 320 }
        }
        assertFalse(restarted)
    }

    @Test fun `strict route waits briefly for initial metadata and discards unverified blocks`() {
        ports.current = null
        val route = route(MicrophoneInput.BUILT_IN)
        route.start {}
        assertEquals(0, route.read { 320 })
        now += 40
        assertEquals(0, route.read { ports.current = phone; 320 })
        assertEquals(320, route.read { 320 })
        ports.current = null
        assertThrows(InputUnavailable::class.java) { route.read { error("must not read") } }
    }

    @Test fun `a microphone with no initial route fails instead of silently dropping forever`() {
        ports.current = null
        val route = route(MicrophoneInput.BUILT_IN)
        route.start {}
        now += 2_000
        assertThrows(InputUnavailable::class.java) { route.read { 320 } }
    }

    @Test fun `an empty or failed read cannot establish the actual recorder input`() {
        ports.current = phone
        var reported = false
        val route = InputRoute(MicrophoneInput.BUILT_IN, ports, { now }) { reported = true }
        route.start {}
        reported = false
        assertEquals(0, route.read { 0 })
        assertFalse(reported)
        assertEquals(-1, route.read { -1 })
        assertFalse(reported)
    }

    @Test fun `setup excludes ambiguous SCO microphones even with a selected communication device`() {
        val choices = microphoneChoices(ports.inputs + headset.copy(id = 32), ports.outputs, output)
        assertFalse(MicrophoneInput.BLUETOOTH in choices)
        assertEquals(phone.label, choices[MicrophoneInput.BUILT_IN])
    }

    @Test fun `requested is only verified on a stable nonempty read and status resets on mute`() {
        val events = mutableListOf<MicrophoneStatus?>()
        val route = InputRoute(MicrophoneInput.BLUETOOTH, ports, { now }) { events += it }
        ports.current = null
        route.start {}
        assertTrue(events.single()?.pending == true)
        assertEquals(0, route.read { ports.current = headset; 320 })
        assertTrue(events.single()?.pending == true)
        repeat(3) { assertEquals(320, route.read { 320 }) }
        assertEquals(2, events.size)
        assertEquals(MicrophoneInput.BLUETOOTH, events.last()?.requested)
        assertEquals("Mic · Bluetooth headset · Verified", events.last()?.line)
        route.stop()
        assertTrue(events.last() == null)
        route.start {}
        assertTrue(events.last()?.pending == true)
    }

    @Test fun `automatic never implies the requested device was pinned and follows input changes`() {
        var status: MicrophoneStatus? = null
        val route = InputRoute(MicrophoneInput.AUTOMATIC, ports, { now }) { status = it }
        route.start {}
        route.read { 320 }
        assertEquals("Mic · Bluetooth headset · Automatic", status?.line)
        route.read { ports.current = phone; 320 }
        assertEquals("Mic · Built-in microphone · Automatic", status?.line)
        route.read { ports.current = null; 320 }
        assertTrue(status?.line.orEmpty().contains("did not report"))
    }

    private inner class Devices : InputPorts {
        override val inputs = listOf(phone, headset)
        override var outputs = listOf(output)
        override var communication: MicrophonePort? = output
        override var current: MicrophonePort? = headset
        override fun prefer(port: MicrophonePort) = true
        override fun request(port: MicrophonePort) = error("No route change authorized")
        override fun clear() = error("Existing headset selection belongs to Android")
    }
}
