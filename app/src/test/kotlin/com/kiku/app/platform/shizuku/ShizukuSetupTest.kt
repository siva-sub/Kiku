package com.kiku.app.platform.shizuku

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShizukuSetupTest {

    private class FakeGateway(var current: ShizukuFacts) : ShizukuGateway {
        val received = mutableListOf<ShizukuBinderListener>()
        val dead = mutableListOf<ShizukuBinderListener>()
        val results = mutableListOf<ShizukuPermissionListener>()
        val requested = mutableListOf<Int>()
        var throwOnFacts = false

        override fun facts(): ShizukuFacts {
            if (throwOnFacts) throw IllegalStateException("binder exploded")
            return current
        }

        override fun requestPermission(requestCode: Int) { requested += requestCode }

        override fun addBinderReceivedListener(listener: ShizukuBinderListener): Boolean {
            received += listener
            return true
        }

        override fun addBinderDeadListener(listener: ShizukuBinderListener): Boolean {
            dead += listener
            return true
        }

        override fun addPermissionResultListener(listener: ShizukuPermissionListener): Boolean {
            results += listener
            return true
        }

        override fun removeBinderReceivedListener(listener: ShizukuBinderListener): Boolean =
            received.remove(listener)

        override fun removeBinderDeadListener(listener: ShizukuBinderListener): Boolean = dead.remove(listener)

        override fun removePermissionResultListener(listener: ShizukuPermissionListener): Boolean =
            results.remove(listener)

        fun fireBinderReceived() = received.toList().forEach { it.onBinderEvent() }
        fun fireBinderDead() = dead.toList().forEach { it.onBinderEvent() }
        fun firePermissionResult(requestCode: Int, grantResult: Int) =
            results.toList().forEach { it.onPermissionResult(requestCode, grantResult) }
    }

    private fun facts(
        binderAlive: Boolean = true,
        selfPermissionGranted: Boolean = true,
        captureAudioPermissionGranted: Boolean = true
    ) = ShizukuFacts(
        sdkInt = 34,
        binderAlive = binderAlive,
        managerInstalled = true,
        version = 13,
        selfPermissionGranted = selfPermissionGranted,
        captureAudioPermissionGranted = captureAudioPermissionGranted,
        serverUid = 2000,
        serverIsShell = true
    )

    @Test
    fun `construction neither registers listeners nor requests permission`() {
        val gateway = FakeGateway(facts(selfPermissionGranted = false))
        ShizukuSetup(gateway)
        assertTrue(gateway.received.isEmpty())
        assertTrue(gateway.dead.isEmpty())
        assertTrue(gateway.results.isEmpty())
        assertTrue(gateway.requested.isEmpty())
    }

    @Test
    fun `start registers the result listener without requesting permission`() {
        val gateway = FakeGateway(facts(selfPermissionGranted = false))
        val setup = ShizukuSetup(gateway)
        setup.start()
        assertTrue(setup.status.value is ShizukuStatus.PermissionRequired)
        assertEquals(1, gateway.results.size)
        assertTrue("start requested permission without the reader action", gateway.requested.isEmpty())
    }

    @Test
    fun `start registers each listener once and publishes ready`() {
        val gateway = FakeGateway(facts())
        val setup = ShizukuSetup(gateway)
        setup.start()
        setup.start()

        assertEquals(1, gateway.received.size)
        assertEquals(1, gateway.dead.size)
        assertEquals(1, gateway.results.size)
        assertTrue(setup.status.value is ShizukuStatus.Ready)
    }

    @Test
    fun `binder arrival refreshes a stopped server into ready`() {
        val gateway = FakeGateway(facts(binderAlive = false))
        val setup = ShizukuSetup(gateway)
        setup.start()
        assertTrue(setup.status.value is ShizukuStatus.Unavailable)
        gateway.current = facts()
        gateway.fireBinderReceived()
        assertTrue(setup.status.value is ShizukuStatus.Ready)
    }

    @Test
    fun `binder death refreshes the state`() {
        val gateway = FakeGateway(facts())
        val setup = ShizukuSetup(gateway)
        setup.start()
        gateway.current = facts(binderAlive = false)
        gateway.fireBinderDead()

        assertEquals(
            ShizukuUnavailableReason.SERVER_NOT_RUNNING,
            (setup.status.value as ShizukuStatus.Unavailable).detail
        )
    }

    @Test
    fun `a granted result refreshes a permission-required state`() {
        val gateway = FakeGateway(facts(selfPermissionGranted = false))
        val setup = ShizukuSetup(gateway)
        setup.start()
        assertTrue(setup.status.value is ShizukuStatus.PermissionRequired)

        assertTrue(setup.requestAccess())
        assertEquals(listOf(ShizukuSetup.DEFAULT_REQUEST_CODE), gateway.requested)
        gateway.current = facts()
        gateway.firePermissionResult(ShizukuSetup.DEFAULT_REQUEST_CODE, ShizukuSetup.GRANTED)

        assertTrue(setup.status.value is ShizukuStatus.Ready)
    }

    @Test
    fun `a denied result stays permission required`() {
        val gateway = FakeGateway(facts(selfPermissionGranted = false))
        val setup = ShizukuSetup(gateway)
        setup.start()
        setup.requestAccess()
        gateway.firePermissionResult(ShizukuSetup.DEFAULT_REQUEST_CODE, -1)
        assertTrue(setup.status.value is ShizukuStatus.PermissionRequired)
    }

    @Test
    fun `a result for another request is ignored`() {
        val gateway = FakeGateway(facts(selfPermissionGranted = false))
        val setup = ShizukuSetup(gateway)
        setup.start()
        gateway.current = facts()
        gateway.firePermissionResult(ShizukuSetup.DEFAULT_REQUEST_CODE + 1, ShizukuSetup.GRANTED)
        assertTrue(setup.status.value is ShizukuStatus.PermissionRequired)
    }

    @Test
    fun `request access does nothing when the state is ready`() {
        val gateway = FakeGateway(facts())
        val setup = ShizukuSetup(gateway)
        setup.start()
        assertFalse(setup.requestAccess())
        assertTrue(gateway.requested.isEmpty())
    }

    @Test
    fun `release removes every listener and late events cannot change state`() {
        val gateway = FakeGateway(facts())
        val setup = ShizukuSetup(gateway)
        setup.start()
        val before = setup.status.value
        setup.release()
        setup.release()

        assertTrue(gateway.received.isEmpty())
        assertTrue(gateway.dead.isEmpty())
        assertTrue(gateway.results.isEmpty())
        gateway.current = facts(binderAlive = false)
        gateway.fireBinderDead()
        assertEquals(before, setup.status.value)
    }

    @Test
    fun `a throwing gateway becomes a named check failure`() {
        val gateway = FakeGateway(facts()).apply { throwOnFacts = true }
        val setup = ShizukuSetup(gateway)
        setup.start()
        assertEquals(
            ShizukuUnavailableReason.CHECK_FAILED,
            (setup.status.value as ShizukuStatus.Unavailable).detail
        )
    }
}
