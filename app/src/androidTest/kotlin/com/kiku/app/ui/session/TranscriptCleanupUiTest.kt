package com.kiku.app.ui.session

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kiku.app.controller.TranscriptCleanupActions
import com.kiku.app.ui.FixtureWindow
import com.kiku.core.SessionMeta
import com.kiku.core.SessionPhase
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import com.kiku.pipeline.session.CleanupPreview
import com.kiku.pipeline.session.CleanupRequest
import com.kiku.pipeline.session.SessionEvent
import com.kiku.pipeline.session.SessionStore
import com.kiku.pipeline.session.TranscriptHistory
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TranscriptCleanupUiTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val temp = TemporaryFolder()
    private val id = "finished"
    private var saved = emptySet<String>()

    @Test fun reviewerMustChooseAPassAndApproveEachChange() {
        val store = SessionStore(temp.root)
        val line = Utterance("one", id, Stream.ME, SpeakerLabel.You, "hello world", startMs = 0, endMs = 1000)
        store.writeMeeting(SessionMeta(id, 1, 2000, phase = SessionPhase.DONE), "Test", null, listOf(line))
        assertTrue(store.append(SessionEvent.Heard(line)))
        show { request ->
            TranscriptHistory(store).previewCleanup(id, request) { text, _ -> "$text." }
        }
        compose.onNodeWithText("Preview changes").assertIsNotEnabled()
        compose.onNodeWithText("Lectio").performScrollTo().performClick()
        compose.onNodeWithText("Preview changes").assertIsNotEnabled()
        compose.onNodeWithTag("cleanup-glossary").performScrollTo().performTextReplacement("World")
        compose.onNodeWithText("Preview changes").assertIsEnabled()
        compose.onNodeWithText("Horizon").performScrollTo().performClick()
        compose.onNodeWithText("Preview changes").performClick()
        val change = compose.onNodeWithTag("cleanup-change-one")
        val save = compose.onNodeWithTag("cleanup-save")
        change.assertIsOff()
        save.assertIsNotEnabled()
        change.performClick()
        save.assertIsEnabled()
        change.performClick()
        save.assertIsNotEnabled()
        compose.runOnIdle { assertTrue(saved.isEmpty()) }
        change.performClick()
        save.performClick()
        compose.runOnIdle { assertEquals(setOf("one"), saved) }
    }

    @Test fun cancellingPreviewCancelsInferenceAndSavesNothing() {
        var stopped = false
        show { try { awaitCancellation() } finally { stopped = true } }
        compose.onNodeWithText("Spokenly").performScrollTo().performClick()
        compose.onNodeWithText("Preview changes").performClick()
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle {
            assertTrue(stopped)
            assertTrue(saved.isEmpty())
        }
    }

    private fun show(result: suspend (CleanupRequest) -> CleanupPreview) {
        val actions = object : TranscriptCleanupActions {
            override suspend fun preview(
                sessionId: String, request: CleanupRequest, progress: (Int, Int) -> Unit
            ): CleanupPreview = result(request)

            override suspend fun save(preview: CleanupPreview, approved: Set<String>) { saved = approved }
        }
        compose.setContent { FixtureWindow { TranscriptCleanupSheet(id, actions) {} } }
    }
}
