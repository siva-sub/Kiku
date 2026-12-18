package com.kiku.app.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import com.kiku.app.controller.ProfileSample
import com.kiku.app.fake.TestData
import com.kiku.app.ui.settings.SpeakerProfileEditor
import java.io.File
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/** Public English fixture only. No recording, enrolled profile, or provider is needed. */
class SpeakerPlaybackTest {
    @get:Rule val compose = createComposeRule()

    @Test fun playsOnlyTheRequestedIntervalAndSupportsReplayAndStop() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val source = File(context.filesDir, "public-en.wav")
        assumeTrue(source.isFile)
        val bytes = source.readBytes()
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        assertEquals("6bc58a4efdf20daac252b6b1502632601a71efe0308f6757dc1eda34891a7e4f", hash)
        // Exercise real decoding, seeking and Ended without changing the phone volume or playing aloud.
        val data = bytes.decodeToString(0, 96).indexOf("data")
        check(data >= 12)
        bytes.fill(0, data + 8)
        val file = File(context.cacheDir, "silent-playback.wav").apply { writeBytes(bytes) }
        var requests = 0
        compose.setContent {
            FixtureWindow {
                SpeakerProfileEditor(TestData.profile(), true, sample = {
                    requests++
                    ProfileSample(file, 2_000, 4_500)
                }, onSave = { _, _ -> }, onDismiss = {})
            }
        }
        val button = compose.onNodeWithTag("speaker-sample")
        val start = android.os.SystemClock.elapsedRealtime()
        button.performClick()
        compose.onNodeWithText("Stop sample").assertIsDisplayed()
        button.fixturePhoto("playing")
        compose.waitUntil(6_000) {
            compose.onAllNodesWithText("Play voice sample").fetchSemanticsNodes().isNotEmpty()
        }
        val elapsed = android.os.SystemClock.elapsedRealtime() - start
        check(elapsed in 2_200L..5_500L) { "Unexpected playback duration: $elapsed ms" }
        compose.onNodeWithTag("speaker-sample-missing").assertDoesNotExist()
        button.performClick()
        compose.onNodeWithText("Stop sample").performClick()
        compose.onNodeWithText("Play voice sample").assertIsDisplayed()
        compose.runOnIdle { assertEquals(2, requests) }
    }
}
