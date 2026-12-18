package com.kiku.ml.speech

import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.Debug
import android.os.Process
import android.os.SystemClock
import android.system.Os
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kiku.core.SlotStatus
import com.kiku.pipeline.asr.AsrOptions
import com.kiku.pipeline.transcript.TimedTranscription
import java.io.Closeable
import java.io.DataInputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Opt-in r205 proof of the production JNI bridge on a physical arm64 handset, not a WER or timing-accuracy test.
 * `matmulParakeetPhone205=true` requires `stagingDir` under target `filesDir` or `cacheDir`, containing only
 * the three self-contained graphs, tokens and a short, real 16 kHz mono `speech.f32le`. For each of `encoder`,
 * `decoder`, `joiner`, `tokens` and `pcm`, pass `<key>Sha256` and `<key>Bytes` from independent pins.
 * The operator must leave the staged files unchanged throughout the test.
 */
@RunWith(AndroidJUnit4::class)
class MatMulParakeetPhone205Test {
    @Test
    fun candidateProducesNativeWordClocksOnPhysicalArm64() = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val optIn = args.getString(OPT_IN)
        assumeTrue("r205 phone test is disabled", optIn != null && optIn != "false")
        check(optIn == "true") { "$OPT_IN must be true or false" }

        val machine = requirePhysicalArm64()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val stage = requirePrivateStage(instrumentation.targetContext, requiredArg(args, "stagingDir"))
        val pins = requirePins(stage, args)
        val modelPins = pins.filterKeys { it != "pcm" }
        modelPins.forEach { (key, pin) -> verifyFile(key, pin) }
        val samples = readSealedPcm(pins.getValue("pcm"))

        val sampler = ProcessPssSampler()
        val run = sampler.use {
            it.start()
            decode(modelPins.mapValues { entry -> entry.value.file }, samples, it)
        }
        check(run.untimed.value.isNotBlank()) { "Real speech produced a blank raw transcript" }
        // Compare booleans rather than JUnit string assertions, which print private hypotheses on failure.
        check(run.untimed.value == run.timed.value.text) { "Timed decoding changed the raw transcript" }
        val clocks = clockEvidence(run.timed.value, samples.size)
        val receipt = JSONObject()
            .put("protocol", "parakeet-matmul-phone205-v1")
            .put("device", deviceMetadata(machine))
            .put("files", fileMetadata(pins))
            .put("model_type", "nemo_transducer")
            .put("provider", "cpu")
            .put("threads", 2)
            .put("decoder", "greedy_search")
            .put("sample_rate_hz", SherpaOfflineAsr.SAMPLE_RATE)
            .put("pcm_samples", samples.size)
            .put("prepare_ms_after_file_verification", run.prepareMs)
            .put("untimed_inference_ms", run.untimed.ms)
            .put("timed_inference_ms_after_untimed", run.timed.ms)
            .put("process_pss", sampler.receipt())
            .put("untimed_and_timed_raw_equal_nonblank", true)
            .put("word_clock_evidence", clocks)
        instrumentation.sendStatus(METRICS_STATUS, Bundle().apply { putString(RESULT, receipt.toString()) })
    }

    private suspend fun decode(files: Map<String, File>, samples: FloatArray, sampler: ProcessPssSampler): DecodeRun {
        // The instrumentation test thread owns the slot throughout, just as the final-pass worker does.
        val slot = SherpaOfflineAsr(files, displayName = "Parakeet MatMul r205")
        return try {
            val prepareMs = sampler.measure(Phase.PREPARE) { slot.prepare({}, {}) }.ms
            check(slot.status() == SlotStatus.Ready) { "SherpaOfflineAsr did not become ready" }
            val untimed = sampler.measure(Phase.UNTIMED) { slot.transcribe(samples, null, AsrOptions.FOR_MEETING) }
            val timed = sampler.measure(Phase.TIMED) { slot.transcribeTimed(samples, AsrOptions.FOR_MEETING) }
            DecodeRun(prepareMs, untimed, timed)
        } finally {
            slot.close()
        }
    }

    private fun clockEvidence(timed: TimedTranscription, sampleCount: Int): JSONObject {
        val observations = checkNotNull(timed.wordClockObservations) { "No original word-clock observations" }
        check(observations.joinToString("") { it.text.filterNot(Char::isWhitespace) } ==
            timed.text.filterNot(Char::isWhitespace)) { "Observed word surfaces did not account for the raw transcript" }
        val samplesPerMs = SherpaOfflineAsr.SAMPLE_RATE / 1_000
        val maxEndMs = sampleCount.toLong() / samplesPerMs
        val clocks = observations.mapNotNull { it.time }
        check(clocks.all { it.startMs >= 0 && it.endMs > it.startMs && it.endMs <= maxEndMs }) {
            "A model clock was nonpositive or outside the sealed waveform"
        }
        check(clocks.zipWithNext().all { (first, next) -> first.startMs <= next.startMs }) {
            "Model word starts regressed"
        }
        val lexical = clocks.filter { it.text.any(Char::isLetterOrDigit) }
        val distinctLexicalStarts = lexical.map { it.startMs }.toSet().size
        check(distinctLexicalStarts >= 2) { "Expected multiple bounded lexical word clocks at distinct starts" }
        val unknownCount = observations.size - clocks.size
        check(if (unknownCount == 0) timed.words == clocks else timed.words.isEmpty()) {
            "An incomplete observation lane must not fabricate a complete word clock"
        }
        // Only aggregate native-derived extent is disclosed. Unknown observations get no time.
        return JSONObject()
            .put("observations", observations.size)
            .put("timed_observations", clocks.size)
            .put("untimed_observations", unknownCount)
            .put("distinct_lexical_start_samples", distinctLexicalStarts)
            .put("first_start_sample", clocks.first().startMs * samplesPerMs)
            .put("last_end_sample_exclusive", clocks.maxOf { it.endMs } * samplesPerMs)
    }

    private fun requirePhysicalArm64(): String {
        val machine = Os.uname().machine
        check(Process.is64Bit() && Build.SUPPORTED_ABIS.firstOrNull() == "arm64-v8a" && machine == "aarch64") {
            "The r205 test requires a native arm64-v8a process on an aarch64 device"
        }
        val identity = listOf(Build.HARDWARE, Build.FINGERPRINT, Build.MODEL, Build.PRODUCT, Build.DEVICE).joinToString(" ")
        check(EMULATOR_MARKERS.none { identity.contains(it, ignoreCase = true) } &&
            !Build.FINGERPRINT.startsWith("generic", ignoreCase = true)) { "An emulator does not qualify" }
        return machine
    }

    private fun deviceMetadata(machine: String): JSONObject = JSONObject()
        .put("manufacturer", Build.MANUFACTURER)
        .put("model", Build.MODEL)
        .put("device", Build.DEVICE)
        .put("build_fingerprint", Build.FINGERPRINT)
        .put("android_release", Build.VERSION.RELEASE)
        .put("android_sdk", Build.VERSION.SDK_INT)
        .put("android_security_patch", Build.VERSION.SECURITY_PATCH)
        .put("abi", Build.SUPPORTED_ABIS.first())
        .put("kernel_machine", machine)
        .put("process_64_bit", Process.is64Bit())

    private fun requirePrivateStage(context: Context, path: String): File {
        val requested = File(path)
        check(requested.isAbsolute) { "stagingDir must be an absolute device path" }
        val stage = requested.canonicalFile
        val roots = listOf(context.filesDir, context.cacheDir).map { it.canonicalFile }
        check(roots.any { stage.toPath().startsWith(it.toPath()) && stage != it } && stage.isDirectory) {
            "stagingDir must be a dedicated directory inside target filesDir or cacheDir"
        }
        check(stage.list()?.toSet() == INPUT_FILES.values.toSet()) { "Unexpected or missing staged files" }
        return stage
    }

    private fun requirePins(stage: File, args: Bundle): Map<String, FilePin> = INPUT_FILES.mapValues { (key, name) ->
        val file = File(stage, name)
        val size = requiredArg(args, "${key}Bytes").toLongOrNull()
        val sha = requiredArg(args, "${key}Sha256")
        check(size != null && size > 0 && SHA256.matches(sha)) { "Invalid byte count or SHA-256 pin for $key" }
        check(file == file.canonicalFile && file.isFile && file.length() == size) {
            "Missing, linked or byte-count-mismatched staged $key"
        }
        FilePin(file, size, sha.lowercase())
    }

    private fun requiredArg(args: Bundle, key: String): String =
        checkNotNull(args.getString(key)?.takeIf { it.isNotBlank() }) { "Missing instrumentation argument $key" }

    private fun verifyFile(key: String, pin: FilePin) {
        val hash = MessageDigest.getInstance("SHA-256")
        var bytes = 0L
        pin.file.inputStream().use { input ->
            val buffer = ByteArray(HASH_BUFFER_BYTES)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                bytes += count
                check(bytes <= pin.bytes) { "Staged $key grew during verification" }
                hash.update(buffer, 0, count)
            }
        }
        check(bytes == pin.bytes && hash.digest().hex() == pin.sha256) { "Staged $key byte count or SHA-256 mismatch" }
    }

    private fun readSealedPcm(pin: FilePin): FloatArray {
        val maxBytes = MAX_FIXTURE_SECONDS.toLong() * SherpaOfflineAsr.SAMPLE_RATE * Float.SIZE_BYTES
        check(pin.bytes <= maxBytes && pin.bytes % Float.SIZE_BYTES == 0L) { "Invalid f32 PCM fixture size" }
        val bytes = ByteArray(pin.bytes.toInt())
        DataInputStream(pin.file.inputStream()).use { input ->
            input.readFully(bytes)
            check(input.read() == -1) { "PCM fixture grew during verification" }
        }
        check(MessageDigest.getInstance("SHA-256").digest(bytes).hex() == pin.sha256) { "PCM fixture SHA-256 mismatch" }
        val samples = FloatArray(bytes.size / Float.SIZE_BYTES)
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(samples)
        check(samples.all { it.isFinite() && it in -1f..1f } && samples.any { it != 0f }) {
            "PCM fixture must be finite, normalized and non-silent"
        }
        return samples
    }

    private fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }

    private fun fileMetadata(pins: Map<String, FilePin>): JSONObject = JSONObject().apply {
        for ((key, pin) in pins) put(key, JSONObject()
            .put("filename", pin.file.name)
            .put("bytes", pin.bytes)
            .put("sha256", pin.sha256))
    }

    private data class FilePin(val file: File, val bytes: Long, val sha256: String)
    private data class Measured<T>(val value: T, val ms: Double)
    private data class DecodeRun(val prepareMs: Double, val untimed: Measured<String>, val timed: Measured<TimedTranscription>)
    private enum class Phase { PREPARE, UNTIMED, TIMED }

    /** One bounded-lifetime worker samples only this process; short-lived memory spikes can be missed. */
    private class ProcessPssSampler : Closeable {
        private val phase = AtomicReference<Phase?>()
        private val baselineReady = CountDownLatch(1)
        private val stop = CountDownLatch(1)
        private val windows = Phase.entries.associateWith { Window() }
        private var baselineKiB = 0L
        private val worker = Thread(::sample, "matmul-parakeet-pss").apply { isDaemon = true }

        fun start() {
            worker.start()
            check(baselineReady.await(SAMPLER_TIMEOUT_MS, TimeUnit.MILLISECONDS) && baselineKiB > 0) {
                "No process PSS baseline available"
            }
        }

        suspend fun <T> measure(stage: Phase, action: suspend () -> T): Measured<T> {
            phase.set(stage)
            val start = SystemClock.elapsedRealtimeNanos()
            return try {
                val value = action()
                Measured(value, (SystemClock.elapsedRealtimeNanos() - start) / 1_000_000.0)
            } finally {
                phase.set(null)
            }
        }

        private fun sample() {
            baselineKiB = Debug.getPss()
            baselineReady.countDown()
            while (!stop.await(PSS_POLL_DELAY_MS, TimeUnit.MILLISECONDS)) {
                val active = phase.get() ?: continue
                val pssKiB = Debug.getPss()
                // A capture straddling boundaries cannot be attributed to either phase.
                if (pssKiB > 0 && phase.get() == active) windows.getValue(active).observe(pssKiB)
            }
        }

        fun receipt(): JSONObject {
            check(!worker.isAlive && windows.values.all { it.samples > 0 }) {
                "Missing in-phase process PSS samples"
            }
            val highWaterKiB = windows.values.maxOf { it.highWaterKiB }
            return JSONObject()
                .put("baseline_kib", baselineKiB)
                .put("active_sampled_high_water_kib", highWaterKiB)
                .put("poll_delay_ms", PSS_POLL_DELAY_MS)
                .put("is_exact_peak", false)
                .apply {
                    for ((phase, window) in windows) put(phase.name.lowercase(), JSONObject()
                        .put("samples", window.samples)
                        .put("sampled_high_water_kib", window.highWaterKiB))
                }
        }

        override fun close() {
            stop.countDown()
            worker.join(SAMPLER_TIMEOUT_MS)
            check(!worker.isAlive) { "Process PSS sampler did not stop" }
        }

        private class Window(var samples: Int = 0, var highWaterKiB: Long = 0L) {
            fun observe(pssKiB: Long) {
                samples++
                highWaterKiB = maxOf(highWaterKiB, pssKiB)
            }
        }
    }

    private companion object {
        const val OPT_IN = "matmulParakeetPhone205"
        const val RESULT = "matmulParakeetPhone205Result"
        const val METRICS_STATUS = 2
        const val HASH_BUFFER_BYTES = 256 * 1024
        const val MAX_FIXTURE_SECONDS = 60
        const val PSS_POLL_DELAY_MS = 50L
        const val SAMPLER_TIMEOUT_MS = 5_000L
        val SHA256 = Regex("[0-9a-fA-F]{64}")
        val INPUT_FILES = mapOf(
            "encoder" to "encoder.onnx",
            "decoder" to "decoder.onnx",
            "joiner" to "joiner.onnx",
            "tokens" to "tokens.txt",
            "pcm" to "speech.f32le"
        )
        val EMULATOR_MARKERS = listOf(
            "goldfish", "ranchu", "qemu", "sdk_gphone", "emulator", "cuttlefish", "vsoc", "aosp_cf", "vbox", "genymotion"
        )
    }
}
