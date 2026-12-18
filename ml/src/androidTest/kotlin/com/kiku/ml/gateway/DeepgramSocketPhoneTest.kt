package com.kiku.ml.gateway

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kiku.pipeline.gateway.DeepgramEvent
import com.kiku.pipeline.gateway.DeepgramLiveSession
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * End-to-end socket path on the phone against a mock Deepgram server reached through `adb reverse`.
 * Run: adb reverse tcp:8765 tcp:8765, host server on 8765, then this class.
 */
@RunWith(AndroidJUnit4::class)
class DeepgramSocketPhoneTest {

    @Test
    fun liveSocketRoundTrip() = runBlocking {
        val finalLatch = CountDownLatch(1)
        val transcript = StringBuilder()
        val session = DeepgramLiveSession(
            url = "ws://127.0.0.1:8765/v1/listen?model=nova-3&encoding=linear16&diarize_model=latest",
            token = "phone-test",
            onEvent = { event ->
                if (event is DeepgramEvent.Results && event.isFinal) {
                    transcript.append(event.transcript)
                    finalLatch.countDown()
                }
            }
        )
        try {
            assertTrue("socket should open through adb reverse", session.open(10_000))
            assertTrue(session.send(FloatArray(320) { 0.1f }))
            session.finalize()
            assertTrue("expected a final result", finalLatch.await(10, TimeUnit.SECONDS))
            assertEquals("phone-e2e", transcript.toString())
        } finally {
            session.close()
        }
    }
}
