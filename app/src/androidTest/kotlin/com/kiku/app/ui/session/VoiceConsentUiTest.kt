package com.kiku.app.ui.session

import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kiku.app.controller.AppController
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.controller.VoiceHint
import com.kiku.app.fake.FakeAppController
import com.kiku.app.fake.TestData
import com.kiku.app.ui.FixtureWindow
import com.kiku.core.SpeakerLabel
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VoiceConsentUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun savingAndOwnerDesignationRequireExplicitActions() {
        val sample = TestData.documentWithRoster()
        val label = SpeakerLabel.Local(3)
        val document = sample.copy(transcript = sample.transcript.map { it.copy(speaker = label) })
        val prompt = VoiceHint(document.id, label, 2, 7000L, document.transcript.first().id)
        val snapshot = AppSnapshot(document = document, voiceHints = listOf(prompt))
        val saved = mutableListOf<Pair<String, Boolean>>()
        val controller = object : AppController by FakeAppController(snapshot) {
            override fun rememberSpeaker(hint: VoiceHint, name: String, isOwner: Boolean) {
                assertEquals(prompt, hint)
                saved += name to isOwner
            }
        }
        compose.setContent { FixtureWindow { VoiceReview(snapshot, document, controller) } }
        compose.onNodeWithTag("review-voice").performClick()
        compose.onNodeWithTag("voice-review-audio-unavailable").assertExists()
        compose.onNodeWithTag("voice-name").performTextInput("Lee")
        compose.onNodeWithText("Save voice").assertIsNotEnabled()
        compose.onNodeWithText("This is my voice").performScrollTo().performClick()
        compose.onNodeWithText("Save voice").assertIsNotEnabled()
        compose.onNodeWithText("I have permission to save this voice").performScrollTo().performClick()
        compose.onNodeWithText("Save voice").performClick()
        compose.runOnIdle { assertEquals(listOf("Lee" to true), saved) }
    }
}
