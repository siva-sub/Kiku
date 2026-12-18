package com.kiku.app.ui.session

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kiku.app.controller.AppController
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.fake.FakeAppController
import com.kiku.app.fake.TestData
import com.kiku.app.ui.KikuTheme
import com.kiku.core.SpeakerId
import com.kiku.core.SpeakerLabel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SpeakerMoveUiTest {
    @get:Rule val compose = createComposeRule()
    private val moves = mutableListOf<Triple<String, String, String?>>()

    @Test
    fun mergeWithoutARosterShowsBothCountsAndRequiresConfirmation() {
        openMeeting(SpeakerLabel.Them)
        compose.onNodeWithTag("open-participants").performClick()
        click("speaker-merge-remote_2")
        compose.onNodeWithTag("speaker-target-remote_2").assertDoesNotExist()
        click("speaker-target-them")
        compose.onNodeWithText("Speaker 2 → Them: 2 turns", substring = true).assertExists()
        compose.onNodeWithText("After merge: Them · 3 turns", substring = true).assertExists()
        compose.onNodeWithTag("speaker-move-cancel").performClick()
        compose.runOnIdle { assertTrue(moves.isEmpty()) }
        click("speaker-merge-remote_2")
        click("speaker-target-them")
        confirm("them")
    }

    @Test
    fun removingALabelKeepsTheSpeechAndNeverOffersUncertainVoicesAsPeople() {
        openMeeting(SpeakerLabel.Unknown)
        compose.onNodeWithTag("open-participants").performClick()
        compose.onNodeWithTag("speaker-remove-unknown_speaker").assertDoesNotExist()
        compose.onNodeWithTag("speaker-merge-remote_2").assertDoesNotExist()
        click("speaker-remove-remote_2")
        compose.onNodeWithText("2 turns from Speaker 2 will show as Unknown", substring = true).assertExists()
        compose.onNodeWithText("No speech is deleted", substring = true).assertExists()
        confirm(null)
    }

    @Test
    fun wholeSpeakerFromTranscriptOffersBothNamedTracksAndUnusedParticipants() {
        openMeeting(SpeakerLabel.Named(SpeakerId("alex"), "Alex"), withRoster = true)
        compose.onNodeWithTag("turn-actions-u1", useUnmergedTree = true).performClick()
        click("turn-action-change-speaker")
        compose.onNodeWithTag("speaker-target-person:alex").assertDoesNotExist()
        click("assign-scope-speaker")
        compose.onNodeWithTag("speaker-target-participant:participant-1").assertExists()
        click("speaker-target-person:alex")
        confirm("person:alex")
        compose.onNodeWithTag("assign-speaker-sheet").assertDoesNotExist()
    }

    private fun click(tag: String) {
        compose.onNodeWithTag(tag).performScrollTo().performClick()
    }

    private fun confirm(targetKey: String?) {
        compose.runOnIdle { assertTrue(moves.isEmpty()) }
        compose.onNodeWithTag("speaker-move-confirm").performClick()
        compose.runOnIdle {
            assertEquals(listOf(Triple(TestData.SESSION_ID, "remote_2", targetKey)), moves)
        }
    }

    private fun openMeeting(target: SpeakerLabel, withRoster: Boolean = false) {
        val original = TestData.documentWithRoster()
        val document = original.copy(
            transcript = original.transcript.map {
                it.copy(speaker = if (it.id == "u2") target else SpeakerLabel.Remote(2))
            },
            participants = if (withRoster) original.participants else emptyList()
        )
        val snapshot = AppSnapshot(document = document)
        val controller = object : AppController by FakeAppController(snapshot) {
            override fun moveMeetingSpeaker(sessionId: String, sourceKey: String, targetKey: String?) {
                moves += Triple(sessionId, sourceKey, targetKey)
            }
        }
        compose.setContent {
            KikuTheme {
                SessionDetailScreen(controller, snapshot, document, SessionPane.TRANSCRIPT, onBack = {})
            }
        }
    }
}
