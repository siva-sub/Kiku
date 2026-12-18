package com.kiku.app.ui

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.fake.FakeAppController
import com.kiku.app.ui.settings.SettingsScreen
import com.kiku.core.NameSource
import com.kiku.core.SessionPhase
import com.kiku.core.SpeakerId
import com.kiku.core.SpeakerProfile
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Synthetic profiles only; no microphone, enrolment, model inference or stored personal biometrics. */
@RunWith(AndroidJUnit4::class)
class SpeakerProfilesUiTest {
    @get:Rule val compose = createComposeRule()
    private val ana = SpeakerProfile(SpeakerId("ana"), "Ana", NameSource.TYPED,
        enrolledSegments = 3, createdAtMs = 1, isOwner = true)
    private val ben = ana.copy(id = SpeakerId("ben"), displayName = "Ben", isOwner = false)

    @Test fun ownerCanSwitchAndClearDuringALiveMeetingWithoutEnrolment() {
        val controller = show()
        compose.onNodeWithTag("owner-select-ben").performScrollTo().performClick()
        compose.onNodeWithText("You = Ben").assertExists()
        compose.onNodeWithTag("owner-clear").performScrollTo().performClick()
        compose.onNodeWithText("Who is You? No owner selected").assertExists()
        compose.runOnIdle {
            assertTrue(controller.actions.contains("chooseOwner:ben"))
            assertTrue(controller.state.value.profiles.none { it.isOwner })
            assertFalse(controller.actions.any { it.startsWith("enrolSpeaker") || it == "prepareStart" })
        }
    }

    @Test fun profileNameAndTagsCanBeEditedIndependentlyOfOwnerChoice() {
        val controller = show()
        compose.onNodeWithTag("profile-edit-ben").performScrollTo().performClick()
        compose.onNodeWithTag("speaker-profile-name").performTextReplacement("Ben Rivera")
        compose.onNodeWithTag("speaker-profile-tags").performTextReplacement("customer, Acme")
        compose.onNodeWithTag("speaker-profile-save").performClick()
        compose.onNodeWithText("Ben Rivera").assertExists()
        compose.runOnIdle {
            assertTrue(controller.state.value.profiles.single { it.id == ben.id }.tags.contains("customer"))
            assertTrue(controller.state.value.profiles.single { it.isOwner }.id == ana.id)
            assertFalse(controller.actions.any { it.startsWith("enrolSpeaker") })
        }
    }

    @Test fun updatingAnOwnerRequiresConfirmationAndCanBeCancelled() {
        val controller = show(live = false)
        compose.onNodeWithTag("profile-reenrol-ana").performScrollTo().performClick()
        compose.onNodeWithText("Re-enrol Ana?").assertExists()
        compose.runOnIdle { assertFalse(controller.actions.any { it.startsWith("reEnrolSpeaker") }) }
        compose.onNodeWithTag("enrol-confirm").performClick()
        compose.onNodeWithTag("enrol-cancel").performClick()
        compose.runOnIdle {
            assertTrue(controller.actions.contains("reEnrolSpeaker:ana"))
            assertTrue(controller.actions.contains("cancelEnrolment"))
            assertTrue(controller.state.value.profiles.single { it.isOwner } == ana)
        }
    }

    @Test fun editorOffersAClipButNeverTurnsANameIntoEnrolment() {
        val controller = show(live = false)
        compose.onNodeWithTag("profile-edit-ben").performScrollTo().performClick()
        compose.onNodeWithTag("speaker-sample").performScrollTo().performClick()
        compose.onNodeWithTag("speaker-sample-missing").assertExists()
        compose.onNodeWithTag("speaker-profile-save").assertExists()
        compose.runOnIdle {
            assertFalse(controller.actions.any { it.startsWith("enrolSpeaker") || it == "prepareStart" })
        }
    }

    @Test fun sampleIsBlockedWhileRecording() {
        show()
        compose.onNodeWithTag("profile-edit-ben").performScrollTo().performClick()
        compose.onNodeWithTag("speaker-sample").assertIsNotEnabled()
    }

    private fun show(live: Boolean = true): FakeAppController {
        val controller = FakeAppController(AppSnapshot(consentAccepted = true, setupComplete = true,
            liveSessionId = if (live) "synthetic-live" else null,
            phase = if (live) SessionPhase.RECORDING else SessionPhase.IDLE, profiles = listOf(ana, ben)))
        compose.setContent {
            val state by controller.state.collectAsState()
            FixtureWindow { SettingsScreen(controller, state) }
        }
        compose.onNodeWithTag("settings-speakers").performScrollTo().performClick()
        return controller
    }
}
