package com.kiku.app.capture

import android.media.AudioDeviceInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class MicrophoneRouteTest {
    private val phone = MicrophonePort(1, AudioDeviceInfo.TYPE_BUILTIN_MIC)
    private val usb = MicrophonePort(2, AudioDeviceInfo.TYPE_USB_DEVICE)
    private val headset = MicrophonePort(3, AudioDeviceInfo.TYPE_BLUETOOTH_SCO)
    private val headphones = MicrophonePort(4, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
    private val output = headset.copy(id = 5)
    private val speaker = MicrophonePort(6, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
    private val devices = FakePorts()
    private var started = false
    private var time = 0L
    private var actual: MicrophoneStatus? = null

    private fun route(input: MicrophoneInput) = InputRoute(input, devices, { time }) { actual = it }

    @Test
    fun `only a missing preference defaults to automatic and a corrupt one cannot broaden capture`() {
        assertEquals(MicrophoneInput.AUTOMATIC, MicrophoneInput.decode(null))
        assertEquals(MicrophoneInput.EXTERNAL, MicrophoneInput.decode("EXTERNAL"))
        val invalid = route(MicrophoneInput.decode("not-a-route"))
        assertThrows(InputUnavailable::class.java) { invalid.start { started = true } }
        assertFalse(started)
    }

    @Test
    fun `automatic follows and reports Android without requesting an input or output`() {
        val route = route(MicrophoneInput.AUTOMATIC)
        route.start { started = true }
        assertTrue(started)
        devices.current = phone
        assertEquals(13, route.read { 13 })
        assertEquals(phone.label, actual?.actual)
        devices.current = usb
        assertEquals(12, route.read { 12 })
        assertEquals(usb.label, actual?.actual)
        route.close()
        assertNull(devices.preferred)
        assertTrue(devices.requests.isEmpty())
        assertEquals(0, devices.clears)
    }

    @Test
    fun `only real microphone types are selectable as external or headset inputs`() {
        listOf(AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_USB_ACCESSORY, AudioDeviceInfo.TYPE_USB_DEVICE,
            AudioDeviceInfo.TYPE_LINE_ANALOG, AudioDeviceInfo.TYPE_LINE_DIGITAL).forEach { type ->
            assertEquals(MicrophoneInput.EXTERNAL, MicrophonePort(1, type).input)
        }
        assertEquals(MicrophoneInput.BLUETOOTH, headset.input)
        assertEquals(MicrophoneInput.BLUETOOTH, MicrophonePort(3, AudioDeviceInfo.TYPE_BLE_HEADSET).input)
        assertNull(headphones.input)
        assertNull(speaker.input)
        assertNull(MicrophonePort(9, AudioDeviceInfo.TYPE_TELEPHONY).input)
    }

    @Test
    fun `built-in and wired inputs only change the recorder preference`() {
        devices.inputs = listOf(usb, phone, headset)
        listOf(phone, usb).forEach { port ->
            val route = route(requireNotNull(port.input))
            devices.current = port
            route.start { assertEquals(port, devices.preferred) }
            assertEquals(8, route.read { 8 })
            route.close()
        }
        assertTrue(devices.requests.isEmpty())
        assertEquals(0, devices.clears)
    }

    @Test
    fun `missing ambiguous and rejected external choices never start the phone microphone`() {
        val route = route(MicrophoneInput.EXTERNAL)
        devices.inputs = listOf(phone, headphones)
        assertThrows(InputUnavailable::class.java) { route.start { started = true } }
        devices.inputs = listOf(usb, usb.copy(id = 42))
        assertThrows(InputUnavailable::class.java) { route.start { started = true } }
        devices.inputs = listOf(usb)
        devices.accept = false
        assertThrows(InputUnavailable::class.java) { route.start { started = true } }
        assertFalse(started)
    }

    @Test
    fun `route drift during a blocking read rejects that block even if the replacement is another USB mic`() {
        listOf(phone, null, usb.copy(id = 75)).forEach { replacement ->
            val route = route(MicrophoneInput.EXTERNAL)
            devices.inputs = listOf(usb)
            devices.current = usb
            route.start { started = true }
            assertEquals(12, route.read { 12 })
            assertThrows(InputUnavailable::class.java) { route.read { devices.current = replacement; 12 } }
            route.close()
        }
    }

    @Test
    fun `a recorder ignoring the preferred input fails with a visible mismatch`() {
        devices.inputs = listOf(usb)
        devices.current = phone
        val route = route(MicrophoneInput.EXTERNAL)
        route.start { started = true }
        val failure = assertThrows(InputUnavailable::class.java) { route.read { 12 } }
        assertTrue(failure.message.orEmpty().contains(phone.label))
    }

    @Test
    fun `waiting for Bluetooth never reads phone audio and the input can appear after SCO connects`() {
        val route = route(MicrophoneInput.BLUETOOTH)
        devices.outputs = listOf(speaker, headphones, output)
        route.start { started = true }
        assertEquals(listOf(output), devices.requests)
        assertFalse(started)
        assertEquals(0, route.read { error("cannot read before headset connects") })
        devices.communication = output
        devices.inputs = listOf(phone, headset)
        devices.current = headset
        time += 500
        assertEquals(12, route.read { 12 })
        assertTrue(started)
        assertEquals(headset, devices.preferred)
        assertEquals(headset.label, actual?.actual)
        route.stop()
        route.close()
        assertEquals(1, devices.clears)
        assertEquals(speaker, devices.communication)
        assertEquals(listOf(output), devices.requests)
    }

    @Test
    fun `cancel while connecting releases our request and fences late starts`() {
        val route = route(MicrophoneInput.BLUETOOTH)
        devices.outputs = listOf(output)
        route.start { started = true }
        route.stop()
        devices.communication = output
        assertTrue(route.read { error("closed route") } <= 0)
        assertFalse(started)
        assertEquals(1, devices.clears)
    }

    @Test
    fun `an unavailable or rejected headset is never replaced with A2DP or speaker`() {
        val route = route(MicrophoneInput.BLUETOOTH)
        devices.outputs = listOf(speaker, headphones)
        assertThrows(InputUnavailable::class.java) { route.start { started = true } }
        devices.outputs = listOf(output)
        devices.accept = false
        assertThrows(InputUnavailable::class.java) { route.start { started = true } }
        route.close()
        assertFalse(started)
        assertEquals(listOf(output), devices.requests)
        assertEquals(0, devices.clears)
    }

    @Test
    fun `a headset connection timeout releases the route even if the caller has not closed yet`() {
        val route = route(MicrophoneInput.BLUETOOTH)
        devices.outputs = listOf(output)
        route.start { started = true }
        time += 60_000
        assertThrows(InputUnavailable::class.java) { route.read { error("must not record") } }
        assertFalse(started)
        assertEquals(1, devices.clears)
    }

    @Test
    fun `an existing Bluetooth route belongs to the user and must not be cleared`() {
        val route = route(MicrophoneInput.BLUETOOTH)
        devices.communication = output
        devices.outputs = listOf(output)
        devices.inputs = listOf(headset)
        devices.current = headset
        route.start { started = true }
        assertEquals(12, route.read { 12 })
        route.close()
        assertTrue(devices.requests.isEmpty())
        assertEquals(0, devices.clears)
        assertEquals(output, devices.communication)
    }

    @Test
    fun `a headset input may appear later than the communication sink`() {
        val route = route(MicrophoneInput.BLUETOOTH)
        devices.outputs = listOf(output)
        devices.communication = output
        route.start { started = true }
        assertEquals(0, route.read { error("no microphone available yet") })
        assertFalse(started)
        devices.inputs = listOf(headset)
        devices.current = headset
        time += 100
        assertEquals(12, route.read { 12 })
        assertTrue(started)
        route.close()
    }

    @Test
    fun `a paused session cannot resume onto a replacement of the same type`() {
        val route = route(MicrophoneInput.EXTERNAL)
        devices.inputs = listOf(usb)
        devices.current = usb
        route.start { started = true }
        assertEquals(12, route.read { 12 })
        route.stop()
        devices.inputs = listOf(usb.copy(id = 3))
        assertThrows(InputUnavailable::class.java) { route.start { error("replacement must not start") } }
    }

    @Test
    fun `a stopped read is never handed to the tape even if it returned samples`() {
        devices.inputs = listOf(usb)
        devices.current = usb
        val route = route(MicrophoneInput.EXTERNAL)
        route.start { started = true }
        assertEquals(0, route.read { route.stop(); 12 })
        assertNull(actual)
    }

    @Test
    fun `the first unverified chunk is discarded before an explicit route is accepted`() {
        devices.inputs = listOf(usb)
        val route = route(MicrophoneInput.EXTERNAL)
        route.start { started = true }
        assertEquals(0, route.read { devices.current = usb; 12 })
        assertEquals(12, route.read { 12 })
    }

    @Test
    fun `settings offer Bluetooth before SCO input appears and never offer headphones or ambiguous USB`() {
        val choices = microphoneChoices(listOf(phone, usb), listOf(output, speaker), speaker)
        assertEquals(usb.label, choices[MicrophoneInput.EXTERNAL])
        assertEquals(output.label, choices[MicrophoneInput.BLUETOOTH])
        assertEquals(phone.label, choices[MicrophoneInput.BUILT_IN])
        val ambiguous = microphoneChoices(listOf(usb, usb.copy(id = 42)), listOf(headphones), null)
        assertNull(ambiguous[MicrophoneInput.EXTERNAL])
        assertNull(ambiguous[MicrophoneInput.BLUETOOTH])
    }

    @Test
    fun `two headset choices require a current Android headset selection`() {
        val second = output.copy(id = 99)
        devices.outputs = listOf(output, second)
        val route = route(MicrophoneInput.BLUETOOTH)
        assertNull(microphoneChoices(emptyList(), devices.outputs, speaker)[MicrophoneInput.BLUETOOTH])
        assertThrows(InputUnavailable::class.java) { route.start { started = true } }
        devices.communication = second
        assertEquals(second.label, microphoneChoices(emptyList(), devices.outputs, second)[MicrophoneInput.BLUETOOTH])
        route.start { started = true }
        assertTrue(devices.requests.isEmpty())
        route.close()
    }

    @Test
    fun `an unexpected input between blocks fails before another read even if it could switch back`() {
        val route = route(MicrophoneInput.EXTERNAL)
        devices.inputs = listOf(usb)
        devices.current = usb
        route.start { started = true }
        assertEquals(12, route.read { 12 })
        devices.current = phone
        assertThrows(InputUnavailable::class.java) { route.read { error("must not read the phone microphone") } }
    }

    @Test
    fun `automatic need not know the input class but must not mislabel unknown audio`() {
        val route = route(MicrophoneInput.AUTOMATIC)
        route.start { started = true }
        assertEquals(12, route.read { 12 })
        assertTrue(actual?.line.orEmpty().contains("did not report"))
    }

    private inner class FakePorts : InputPorts {
        override var inputs = emptyList<MicrophonePort>()
        override var outputs = emptyList<MicrophonePort>()
        override var communication: MicrophonePort? = speaker
        override var current: MicrophonePort? = null
        var accept = true
        var preferred: MicrophonePort? = null
        var clears = 0
        val requests = mutableListOf<MicrophonePort>()

        override fun prefer(port: MicrophonePort): Boolean {
            preferred = port
            return accept
        }

        override fun request(port: MicrophonePort): Boolean {
            requests += port
            return accept
        }

        override fun clear() {
            clears++
            communication = speaker
        }
    }
}
