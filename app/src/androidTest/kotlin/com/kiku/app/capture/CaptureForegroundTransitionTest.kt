package com.kiku.app.capture

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kiku.app.MainActivity
import com.kiku.core.CaptureTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Tests real Android FGS types, not speech quality; the emulator's virtual microphone is stopped before processing. */
@RunWith(AndroidJUnit4::class)
class CaptureForegroundTransitionTest {
    @Test fun stoppedRecordingBecomesMediaProcessingAndThenReleasesForeground() {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val automation = instrumentation.uiAutomation
        val granted = runCatching {
            automation.grantRuntimePermission(context.packageName, Manifest.permission.RECORD_AUDIO)
        }.isSuccess
        if (!granted) {
            automation.executeShellCommand(
                "pm grant ${context.packageName} ${Manifest.permission.RECORD_AUDIO}"
            ).close()
        }
        org.junit.Assume.assumeTrue(
            "microphone permission cannot be granted on this OEM",
            context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
        )
        val coordinator = CaptureCoordinator(context)
        val root = File(context.cacheDir, "fgs-transition-${System.nanoTime()}")
        val connected = CountDownLatch(1)
        var service: CaptureService? = null
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder?) {
                service = (binder as? CaptureService.LocalBinder)?.service()
                connected.countDown()
            }
            override fun onServiceDisconnected(name: ComponentName) { service = null }
        }
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        assertTrue(context.bindService(Intent(context, CaptureService::class.java), connection, Context.BIND_AUTO_CREATE))
        try {
            assertTrue(connected.await(5, TimeUnit.SECONDS))
            val active = requireNotNull(service)
            val id = "fgs-transition"
            coordinator.prepare(CaptureRequest(id, CaptureTier.MIC_ONLY, outputRoot = root))
            await("prepare") { coordinator.state.value.phase == CapturePhase.PREPARED }
            coordinator.keepProcessing(id, true, "Checking real foreground handoff")
            var outcome: CommitOutcome? = null
            instrumentation.runOnMainSync { outcome = coordinator.commit() }
            assertTrue("visible-side commit was rejected", outcome is CommitOutcome.Committed)
            await("recording") { coordinator.state.value.phase == CapturePhase.RECORDING }
            assertTrue(active.foregroundServiceType and ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE != 0)
            SystemClock.sleep(600)
            coordinator.stop()
            await("capture finished") { coordinator.state.value.phase == CapturePhase.FINISHED }
            await("mediaProcessing handoff") {
                active.foregroundServiceType == ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
            }
            assertEquals(0, active.foregroundServiceType and ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            assertEquals(0, active.foregroundServiceType and ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            coordinator.keepProcessing(id, false)
            await("foreground release") { active.foregroundServiceType == 0 }
        } finally {
            instrumentation.runOnMainSync {
                coordinator.stop()
                coordinator.keepProcessing("fgs-transition", false)
                coordinator.release()
            }
            context.unbindService(connection)
            scenario.close()
            root.deleteRecursively()
        }
        // The calling script restores RECORD_AUDIO after instrumentation, without killing its own test runner.
    }

    private fun await(step: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 10_000
        while (!condition() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(25)
        assertTrue("FGS transition failed at $step", condition())
    }
}
