package com.kiku.app.controller

import com.kiku.app.capture.CaptureEvent
import com.kiku.app.capture.CapturePhase
import com.kiku.app.capture.CaptureRequest
import com.kiku.app.capture.CaptureSink
import com.kiku.app.capture.CommitOutcome
import com.kiku.app.capture.PrepareOutcome
import com.kiku.core.CaptureTier
import com.kiku.core.Stream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.UUID

/**
 * Three ten-second prompts, aligned to the samples delivered by the bounded KikuAudio-me worker.
 * The kiku-enrolment coroutine owns this recorder; no session or meeting file is created.
 */
internal class EnrolmentRecorder(private val env: AppEnvironment) {
    private val id = "enrol-${UUID.randomUUID()}"
    private val root = File(env.context.cacheDir, "enrolment")
    private val sink = SampleSink()

    /** Return only a full take. A stalled, interrupted or cancelled microphone cannot yield a print. */
    suspend fun record(onPrompt: (EnrolmentProgress) -> Unit): FloatArray {
        try {
            start()
            // Preparation already captures pre-roll. Only samples after the first prompt are evidence.
            onPrompt(EnrolmentProgress(prompt(0), env.capture.state.value.micLevel))
            sink.accepting = true
            val complete = withTimeoutOrNull(RECORD_TIMEOUT_MS) {
                while (sink.count < SAMPLE_COUNT) {
                    val state = env.capture.state.value
                    check(state.sessionId == id && state.phase == CapturePhase.RECORDING && !state.micSilenced) {
                        state.error?.message ?: "The microphone stopped during enrolment. Try again."
                    }
                    check(state.droppedBlocks == 0L) { "The microphone lost audio. Please record again." }
                    onPrompt(EnrolmentProgress(prompt(sink.count), state.micLevel))
                    delay(READ_INTERVAL_MS)
                }
                sink.samples
            }
            return checkNotNull(complete) { "Microphone audio was incomplete. Please record again." }
        } finally {
            // The samples are already in memory. Abandon the private tape instead of muxing a second copy.
            withContext(NonCancellable) {
                withContext(Dispatchers.Main.immediate) {
                    if (env.capture.state.value.sessionId == id) {
                        env.capture.cancel()
                        withTimeoutOrNull(STOP_TIMEOUT_MS) { env.capture.awaitFinished() }
                    }
                }
                File(root, id).deleteRecursively()
            }
        }
    }

    private suspend fun start() {
        val availability = env.capture.availability(CaptureTier.MIC_ONLY)
        check(availability.available) { availability.reason ?: "Microphone capture is unavailable" }
        withContext(Dispatchers.Main.immediate) {
            val request = CaptureRequest(id, CaptureTier.MIC_ONLY, sink, root, "enrolment")
            val prepared = env.capture.prepare(request)
            if (prepared is PrepareOutcome.Rejected) error(prepared.error.message)
            val committed = env.capture.commit()
            if (committed is CommitOutcome.Rejected) error(committed.error.message)
        }
        val state = withTimeoutOrNull(START_TIMEOUT_MS) {
            env.capture.state.first {
                it.sessionId == id && (it.phase == CapturePhase.RECORDING || it.phase == CapturePhase.FAILED)
            }
        }
        check(state?.phase == CapturePhase.RECORDING) {
            state?.error?.message ?: "The microphone did not start; nothing was enrolled"
        }
    }

    private fun prompt(count: Int): String {
        val second = count.coerceAtMost(SAMPLE_COUNT - 1) / EnrolmentQuality.SAMPLE_RATE_HZ
        val index = second / PROMPT_SECONDS
        val remaining = PROMPT_SECONDS - second % PROMPT_SECONDS
        return "${index + 1} of ${EnrolmentQuality.PROMPTS} · ${remaining}s left\n\n${PROMPTS[index]}"
    }

    /** One producer. Publishing count after the copy makes the full buffer immutable for the consumer. */
    private class SampleSink : CaptureSink {
        val samples = FloatArray(SAMPLE_COUNT)
        @Volatile var accepting = false
        @Volatile var count = 0
            private set

        override fun onSamples(stream: Stream, samples: FloatArray, startSample: Long) {
            if (!accepting || stream != Stream.ME || count == SAMPLE_COUNT) return
            val length = minOf(samples.size, SAMPLE_COUNT - count)
            samples.copyInto(this.samples, count, 0, length)
            count += length
        }

        override fun onEvent(event: CaptureEvent) = Unit
    }

    private companion object {
        const val PROMPT_SECONDS = EnrolmentQuality.PROMPT_SAMPLES / EnrolmentQuality.SAMPLE_RATE_HZ
        const val SAMPLE_COUNT = EnrolmentQuality.PROMPTS * EnrolmentQuality.PROMPT_SAMPLES
        const val READ_INTERVAL_MS = 200L
        const val START_TIMEOUT_MS = 5_000L
        const val STOP_TIMEOUT_MS = 10_000L
        const val RECORD_TIMEOUT_MS = 35_000L
        val PROMPTS = listOf(
            "Read aloud in either language or translate naturally:\nThe train crosses the river. " +
                "I can see the city from my window.\n火车驶过大桥。我从窗户能看到城市。",
            "Say a date, time and place in full sentences. Switch languages if you often do.\n" +
                "用完整的句子说一个日期、时间和地点。也可以换一种语言。",
            "Describe tomorrow’s plans as you would in a meeting. Use any language.\n" +
                "像开会时那样，用你习惯的语言说说明天的计划。"
        )
    }
}
