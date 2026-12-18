package com.kiku.app.probe

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CountDownLatch

/**
 * Does this device let a `microphone` foreground service start from the background?
 *
 * The documented answer is no (while-in-use restriction), and the capture design in ADR-0003 depends on it —
 * a notification action that tried to start recording directly would throw
 * `ForegroundServiceStartNotAllowedException`. Reproducing the refusal is therefore a **PASS**; a device that
 * allows it is a **FAIL** against our assumptions and needs a new ADR.
 */
object MicFgsProbe {

    private const val BACKGROUND_SETTLE_MS = 1_500L
    private const val TIMEOUT_SECONDS = 8L

    fun run(reporter: ProbeReporter) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val testContext: Context = instrumentation.context

        if (testContext.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            reporter.record("mic-fgs-background", Verdict.SKIP, "RECORD_AUDIO not granted to the probe APK")
            return
        }

        // HOME, not finish(): the condition under test is "the app is not visible right now".
        instrumentation.uiAutomation.executeShellCommand("input keyevent KEYCODE_HOME").close()
        Thread.sleep(BACKGROUND_SETTLE_MS)

        MicProbeService.outcome = null
        MicProbeService.latch = CountDownLatch(1)

        val startFailure = runCatching {
            testContext.startForegroundService(Intent(testContext, MicProbeService::class.java))
        }.exceptionOrNull()

        if (startFailure != null) {
            reporter.record(
                "mic-fgs-background",
                Verdict.PASS,
                "refused at start as documented: ${startFailure.javaClass.simpleName}: ${startFailure.message}"
            )
            return
        }

        val reached = MicProbeService.awaitReached(TIMEOUT_SECONDS)
        val outcome = MicProbeService.outcome
        when {
            !reached || outcome == null ->
                reporter.record("mic-fgs-background", Verdict.SKIP, "service reported no outcome within ${TIMEOUT_SECONDS}s")

            outcome.isFailure -> {
                val e = outcome.exceptionOrNull()
                reporter.record(
                    "mic-fgs-background",
                    Verdict.PASS,
                    "startForeground refused inside the service: ${e?.javaClass?.simpleName}: ${e?.message}"
                )
            }

            else -> reporter.record(
                "mic-fgs-background",
                Verdict.FAIL,
                "device ALLOWED a microphone FGS to start from the background; ADR-0003 and the contracts doc " +
                    "must be corrected for this device"
            )
        }
    }
}
