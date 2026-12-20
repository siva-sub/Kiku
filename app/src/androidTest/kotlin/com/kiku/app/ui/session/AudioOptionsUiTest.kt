package com.kiku.app.ui.session

import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kiku.app.audio.AudioVersion
import com.kiku.app.audio.AudioVersions
import com.kiku.app.ui.FixtureWindow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class AudioOptionsUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun dualAudioCanRecoverRoomSpeechWithoutAnEnhancementModel() {
        val versions = AudioVersions(File("recording"), canRecoverRoom = true)
        val requests = mutableListOf<AudioVersion>()
        compose.setContent {
            FixtureWindow {
                AudioOptionsDialog(versions, AudioVersion.ORIGINAL, canEnhance = false,
                    onSelect = { error("Unexpected selection") }, onCreate = { requests.add(it) }, onDismiss = {})
            }
        }
        compose.onNodeWithText("Recover room speech").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf(AudioVersion.ROOM), requests) }
    }

    @Test fun creatingACopyIsNotAPlaybackChoice() {
        val requests = mutableListOf<AudioVersion>()
        compose.setContent {
            FixtureWindow {
                AudioOptionsDialog(AudioVersions(File("recording")), AudioVersion.ORIGINAL, canEnhance = true,
                    onSelect = { error("Unexpected selection") }, onCreate = { requests.add(it) }, onDismiss = {})
            }
        }
        compose.onNodeWithText("Reduce noise on a copy").performScrollTo().performClick()
        compose.onNodeWithText("Enhance a copy · FRCRN").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf(AudioVersion.CLEANED, AudioVersion.ENHANCED), requests) }
    }

    @Test fun savedCopiesRemainSelectableWithoutAnyModelInstalled() {
        val choices = mutableListOf<AudioVersion>()
        val versions = AudioVersions(File("raw"), File("clean"), enhanced = File("enhanced"))
        compose.setContent {
            FixtureWindow {
                AudioOptionsDialog(versions, AudioVersion.CLEANED, canEnhance = false, onSelect = { choices.add(it) },
                    onCreate = { error("Already processed") }, onDismiss = {})
            }
        }
        compose.onNodeWithText("Cleaned").assertIsSelected()
        compose.onNodeWithText("Enhance a copy · FRCRN").assertDoesNotExist()
        compose.onNodeWithText("Reduce noise on a copy").assertDoesNotExist()
        compose.onNodeWithText("Enhanced").performScrollTo().performClick()
        compose.onNodeWithText("Original").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf(AudioVersion.ENHANCED, AudioVersion.ORIGINAL), choices) }
    }
}
