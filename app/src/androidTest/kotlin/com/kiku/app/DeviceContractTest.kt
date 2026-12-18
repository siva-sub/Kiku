package com.kiku.app

import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kiku.app.probe.MicFgsProbe
import com.kiku.app.probe.OwnRecognitionServiceProbe
import com.kiku.app.probe.ProbeReporter
import com.kiku.app.probe.RecognizerProbe
import com.kiku.app.probe.StorageProbe
import com.kiku.app.probe.Verdict
import com.kiku.app.probe.WordTimingProbe
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Asks this device the questions the architecture cannot answer on paper. Each probe lives in
 * `com.kiku.app.probe`; this class is only the runner, so every probe stays readable and under the
 * 300-line rule in CODING_STANDARDS.md.
 *
 * `scripts/probe-device-contracts.sh` builds, installs, grants the permissions the probes need, runs this,
 * then renders the collected `KIKU_PROBE|…` lines as a table.
 *
 * Probes never fail on a surprising answer — a surprising answer is the point. They fail only if the harness
 * itself breaks.
 */
@RunWith(AndroidJUnit4::class)
class DeviceContractTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val testContext = instrumentation.context
    private val appContext = instrumentation.targetContext
    private lateinit var reporter: ProbeReporter

    @Before
    fun setUp() {
        reporter = ProbeReporter(appContext)
    }

    @After
    fun flush() {
        reporter.flush()
    }

    @Test
    fun platform() {
        val projection = appContext.getSystemService(MediaProjectionManager::class.java)
        val hasMic = appContext.packageManager.hasSystemFeature(PackageManager.FEATURE_MICROPHONE)
        reporter.record(
            "platform",
            Verdict.PASS,
            "sdk=${Build.VERSION.SDK_INT} release=${Build.VERSION.RELEASE} soc=${Build.SOC_MODEL} " +
                "abi=${Build.SUPPORTED_ABIS.firstOrNull()} mediaProjection=${projection != null} microphone=$hasMic"
        )
    }

    @Test
    fun micForegroundServiceFromBackground() = MicFgsProbe.run(reporter)

    @Test
    fun systemRecognizer() = RecognizerProbe.run(appContext, reporter)

    @Test
    fun ownRecognitionService() = OwnRecognitionServiceProbe.run(appContext, reporter)

    @Test
    fun wordTiming() = WordTimingProbe.run(appContext, testContext, reporter)

    @Test
    fun storageAssumptions() = StorageProbe.run(appContext, reporter)

    /**
     * Not automatable: a `MediaProjection` needs a consent tap. The script drives the tap and then reads the
     * capture layer's `KikuCapture` markers; this probe keeps the question visible in the table meanwhile.
     */
    @Test
    fun playbackCaptureAcrossScreenLock() {
        reporter.record(
            "playback-lock",
            Verdict.NEEDS_TAP,
            "start a playback-tier session, then run the script's guided lock step; it reads KikuCapture markers"
        )
    }
}
