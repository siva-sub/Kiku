package com.kiku.app.controller

import com.kiku.app.capture.AppUidLookup
import com.kiku.app.capture.CaptureApp
import com.kiku.app.capture.CaptureErrorCode
import com.kiku.app.capture.CaptureScopeResolver
import com.kiku.app.capture.CaptureState
import com.kiku.app.capture.ScopeResolution
import com.kiku.app.capture.TierAvailability
import com.kiku.app.platform.shizuku.ShizukuBinderListener
import com.kiku.app.platform.shizuku.ShizukuFacts
import com.kiku.app.platform.shizuku.ShizukuGateway
import com.kiku.app.platform.shizuku.ShizukuPermissionListener
import com.kiku.app.platform.shizuku.ShizukuSetup
import com.kiku.app.platform.shizuku.ShizukuStatus
import com.kiku.core.CaptureScope
import com.kiku.core.CaptureTier
import com.kiku.core.ResolvedCaptureScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureSettingsActionsTest {

    private class MemoryScopes(
        var stored: CaptureScope = CaptureScope.AllEligible,
        val uids: MutableMap<String, Int> = mutableMapOf("com.example.a" to 10_001)
    ) : CaptureScopeAccess {
        var catalogReads = 0
        override fun load(): CaptureScope = stored
        override fun save(scope: CaptureScope) { stored = scope }
        override fun catalog(): List<CaptureApp> {
            catalogReads++
            return listOf(CaptureApp("com.example.a", "Example", 10_001))
        }
        override fun resolve(): ScopeResolution =
            CaptureScopeResolver.resolve(stored, AppUidLookup { uids[it] })
    }

    private class FakeGateway(var current: ShizukuFacts) : ShizukuGateway {
        val received = mutableListOf<ShizukuBinderListener>()
        val dead = mutableListOf<ShizukuBinderListener>()
        val results = mutableListOf<ShizukuPermissionListener>()
        val requested = mutableListOf<Int>()

        override fun facts(): ShizukuFacts = current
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
    }

    private fun permissionRequiredFacts() = ShizukuFacts(
        sdkInt = 34,
        binderAlive = true,
        managerInstalled = true,
        version = 13,
        selfPermissionGranted = false,
        captureAudioPermissionGranted = false,
        serverUid = 2000,
        serverIsShell = true
    )

    private fun actions(
        scopes: MemoryScopes = MemoryScopes(),
        gateway: FakeGateway = FakeGateway(permissionRequiredFacts()),
        setup: ShizukuSetup = ShizukuSetup(gateway),
        capture: MutableStateFlow<CaptureState> = MutableStateFlow(CaptureState()),
        availabilityOf: (CaptureTier) -> TierAvailability = { tier -> TierAvailability(tier, true, null) }
    ): Triple<CaptureSettingsActions, MemoryScopes, FakeGateway> {
        val actions = CaptureSettingsActions(
            scopes = scopes,
            availabilityOf = availabilityOf,
            setup = setup,
            flowScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            capture = capture,
            managerIntentFactory = { null },
            settingsIntentFactory = { null }
        )
        return Triple(actions, scopes, gateway)
    }

    @Test
    fun `noise suppression and irreversible communication processing are independent opt ins`() {
        val (actions, _, _) = actions()
        assertFalse(actions.state.value.noiseSuppression)
        assertFalse(actions.state.value.communicationEffects)
        actions.setNoiseSuppression(true)
        val prepared = actions.state.value
        assertTrue(prepared.noiseSuppression)
        assertFalse(prepared.communicationEffects)
        actions.setCommunicationEffects(true)
        actions.setNoiseSuppression(false)
        actions.refresh()
        assertFalse(actions.state.value.noiseSuppression)
        assertTrue(actions.state.value.communicationEffects)
        assertFalse(prepared.communicationEffects)
    }

    @Test
    fun `construction neither registers setup listeners nor requests access`() {
        val (actions, _, gateway) = actions()

        assertTrue(gateway.received.isEmpty())
        assertTrue(gateway.dead.isEmpty())
        assertTrue(gateway.results.isEmpty())
        assertTrue(gateway.requested.isEmpty())
        assertEquals(CaptureScope.AllEligible, actions.loadScope())
    }

    @Test
    fun `start registers listeners and publishes availability without asking for access`() {
        val (actions, _, gateway) = actions()
        actions.start()

        assertEquals(1, gateway.received.size)
        assertEquals(1, gateway.dead.size)
        assertEquals(1, gateway.results.size)
        assertTrue("start must not request Shizuku access", gateway.requested.isEmpty())
        assertTrue(actions.state.value.shizukuStatus is ShizukuStatus.PermissionRequired)
        assertEquals(CaptureTier.entries, actions.state.value.availability.map { it.tier })
        assertTrue(actions.state.value.availability.all { it.available })
        actions.close()
    }

    @Test
    fun `permission changes update both microphone tiers without scanning apps or requesting access`() {
        var granted = false
        val (actions, scopes, gateway) = actions { tier ->
            when {
                tier == CaptureTier.PRIVILEGED -> TierAvailability(tier, false, "Shizuku unavailable")
                !granted -> TierAvailability(tier, false, "Microphone permission required")
                else -> TierAvailability(tier, true, null)
            }
        }
        actions.start()
        val reads = scopes.catalogReads
        assertTrue(actions.state.value.catalog.isNotEmpty())
        val selected = CaptureScope.SelectedApps.of(listOf("com.example.a"))
        actions.saveScope(selected)
        assertFalse(actions.state.value.availability(CaptureTier.PLAYBACK).available)

        granted = true
        actions.refresh()
        assertTrue(actions.state.value.availability(CaptureTier.MIC_ONLY).available)
        assertTrue(actions.state.value.availability(CaptureTier.PLAYBACK).available)
        assertFalse(actions.state.value.availability(CaptureTier.PRIVILEGED).available)

        granted = false
        actions.refresh()
        assertFalse(actions.state.value.availability(CaptureTier.MIC_ONLY).available)
        assertFalse(actions.state.value.availability(CaptureTier.PLAYBACK).available)
        assertEquals(selected, actions.state.value.scope)
        assertEquals(reads, scopes.catalogReads)
        actions.refresh(includeCatalog = true)
        assertEquals(reads + 1, scopes.catalogReads)
        assertTrue(gateway.requested.isEmpty())
        actions.close()
    }

    @Test
    fun `an empty selected scope is rejected and never widened to all eligible`() {
        val (actions, scopes, _) = actions()

        val error = actions.saveScope(CaptureScope.SelectedApps(emptyList()))

        assertEquals(CaptureErrorCode.CAPTURE_SCOPE_EMPTY, error?.code)
        assertEquals(CaptureScope.AllEligible, scopes.stored)
        assertEquals(CaptureScope.AllEligible, actions.state.value.scope)
        assertNotNull(actions.state.value.error)
    }

    @Test
    fun `a selected scope is persisted without uids`() {
        val (actions, scopes, _) = actions()
        val selected = CaptureScope.SelectedApps.of(listOf("com.example.a", "com.example.a"))

        assertNull(actions.saveScope(selected))

        assertEquals(selected, scopes.stored)
        assertEquals(listOf("com.example.a"), actions.state.value.selectedPackages)
        assertNull(actions.state.value.error)
    }

    @Test
    fun `playback freezes selected uids at the visible prepare`() {
        val scopes = MemoryScopes(stored = CaptureScope.SelectedApps.of(listOf("com.example.a")))
        val (actions, _, _) = actions(scopes = scopes)

        val decision = actions.frozenScope(CaptureTier.PLAYBACK)

        assertTrue(decision is CaptureScopeDecision.Use)
        val resolved = (decision as CaptureScopeDecision.Use).scope as ResolvedCaptureScope.SelectedApps
        assertEquals(listOf(10_001), resolved.uids)
    }

    @Test
    fun `microphone and privileged tiers never honor the selected playback filter`() {
        val scopes = MemoryScopes(stored = CaptureScope.SelectedApps.of(listOf("com.example.a")))
        val (actions, _, _) = actions(scopes = scopes)

        assertEquals(CaptureScopeDecision.NotApplicable, actions.frozenScope(CaptureTier.MIC_ONLY))
        assertEquals(CaptureScopeDecision.NotApplicable, actions.frozenScope(CaptureTier.PRIVILEGED))
    }

    @Test
    fun `playback rejects an unavailable selected app rather than widening`() {
        val scopes = MemoryScopes(stored = CaptureScope.SelectedApps.of(listOf("com.example.gone")))
        val (actions, _, _) = actions(scopes = scopes)

        val decision = actions.frozenScope(CaptureTier.PLAYBACK)

        assertTrue(decision is CaptureScopeDecision.Rejected)
        assertEquals(CaptureErrorCode.CAPTURE_SCOPE_UNAVAILABLE, (decision as CaptureScopeDecision.Rejected).error.code)
    }

    @Test
    fun `request access is the explicit user action`() {
        val gateway = FakeGateway(permissionRequiredFacts())
        val (actions, _, _) = actions(gateway = gateway)
        actions.start()
        assertTrue(gateway.requested.isEmpty())

        val requested = actions.requestAccess()

        assertTrue(requested)
        assertEquals(listOf(ShizukuSetup.DEFAULT_REQUEST_CODE), gateway.requested)
        actions.close()
        assertTrue(gateway.results.isEmpty())
    }

    @Test
    fun `availability is read from the injected platform availability`() {
        val (actions, _, _) = actions()

        assertTrue(actions.availability(CaptureTier.MIC_ONLY).available)
    }
}
