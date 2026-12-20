package com.kiku.app.ui

import android.graphics.Bitmap
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kiku.app.controller.AppController
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.controller.commitSpeech
import com.kiku.app.controller.previewSpeech
import com.kiku.pipeline.asr.SpeechProgress
import com.kiku.pipeline.asr.SpeechStage
import com.kiku.app.fake.FakeAppController
import com.kiku.app.fake.TestData
import com.kiku.core.CaptureTier
import com.kiku.core.Evidence
import com.kiku.core.Perspective
import com.kiku.core.SessionPhase
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Suggestion
import com.kiku.core.SuggestionDecision
import com.kiku.core.SuggestionKind
import com.kiku.core.TriggerKind
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Synthetic, deterministic speech stream. Never start audio capture, contact a provider or grant permissions. */
@RunWith(AndroidJUnit4::class)
class LiveReadingTest {
    @Test fun simultaneousDraftsAreLabelledBySourceAndKeepTheirOwnPlace() {
        val drafts = initial.copy(captureTier = CaptureTier.PLAYBACK, transcript = emptyList())
            .previewSpeech(Stream.ME, "s/me/0", "In the room")
            .previewSpeech(Stream.THEM, "s/them/0", "On the phone")
        show(drafts)
        node("provisional-line-me").assertIsDisplayed().assertHasNoClickAction()
        node("provisional-line-them").assertIsDisplayed().assertHasNoClickAction()
        compose.onNodeWithText("Draft · Microphone").assertIsDisplayed()
        compose.onNodeWithText("Draft · System audio").assertIsDisplayed()
        val before = rect("provisional-line-me").top
        val updated = drafts.previewSpeech(Stream.ME, "s/me/0", "In our room")
        frame("both-drafts", updated)
        assertEquals(before, rect("provisional-line-me").top, 1f)
        compose.onNodeWithText("In the room").assertDoesNotExist()
        compose.onNodeWithText("In our room").assertIsDisplayed()
        compose.onNodeWithText("On the phone").assertIsDisplayed()
        val local = first.copy(id = "s/me/0", stream = Stream.ME)
        frame("one-draft", updated.commitSpeech(listOf(local), local.id))
        node("provisional-line-me").assertDoesNotExist()
        node("provisional-line-them").assertIsDisplayed()
        compose.onNodeWithText("On the phone").assertIsDisplayed()
    }

    @Test fun liveOverlapHasOneDraftThenTwoTimedLinesOrOneMixedLine() {
        val pending = SpeechProgress("turn", 5000, "Check the price first.", SpeechStage.SEPARATING)
        val waiting = initial.copy(transcript = listOf(first, second), pendingSpeech = listOf(pending),
            provisional = "After that, we can…", provisionalId = "next")
        show(waiting)
        frame("separating")
        node("pending-turn").assertIsDisplayed().assertHasNoClickAction()
        compose.onNodeWithText(pending.text).assertIsDisplayed()
        val other = TestData.line("b2", "Let’s check it now.", 5500, ana).copy(endMs = 7400)
        val pair = waiting.copy(transcript = listOf(first, second, third.copy(endMs = 7200), other),
            pendingSpeech = emptyList())
        frame("concurrent", pair)
        node("pending-turn").assertDoesNotExist()
        node("concurrent-b1").assertIsDisplayed()
        node("transcript-row-b1").assertIsDisplayed()
        node("transcript-row-b2").assertIsDisplayed()
        node("provisional-line").assertIsDisplayed()
        frame("mixed", pair.copy(transcript = listOf(first, second, third.copy(speaker = SpeakerLabel.Overlap))))
        node("mixed-b1").assertIsDisplayed()
        node("transcript-row-b2").assertDoesNotExist()
        node("provisional-line").assertIsDisplayed()
    }
    @get:Rule val compose = createComposeRule()
    private val ana = TestData.transcript()[1].speaker
    private val first = TestData.line("a1", "Let’s review the renewal.", 0, ana)
    private val second = TestData.line("a2", "Can we start with fewer seats?", 2_100, ana)
    private val third = TestData.line("b1", "I’ll check the pricing sheet.", 5_000)
    private val initial = AppSnapshot(
        consentAccepted = true, setupComplete = true, phase = SessionPhase.RECORDING,
        liveSessionId = TestData.SESSION_ID, elapsedMs = 12_000, micLevel = 0.54f, remoteLevel = 0.32f,
        transcript = listOf(first, second, third)
    )
    private val flow = MutableStateFlow(initial)
    private val fake = FakeAppController(initial)
    private fun show(initialState: AppSnapshot = initial) {
        flow.value = initialState
        val controller = object : AppController by fake { override val state = flow }
        compose.setContent { KikuApp(controller, Modifier.testTag("live-audit")) }
    }
    private fun node(tag: String) = compose.onNodeWithTag(tag)
    private fun rect(tag: String) = node(tag).fetchSemanticsNode().boundsInRoot
    private fun frame(name: String, state: AppSnapshot = flow.value) {
        compose.runOnIdle { flow.value = state }
        compose.waitForIdle()
        if (InstrumentationRegistry.getArguments().getString("kiku.visual") != "1") return
        val bitmap = node("live-audit").captureToImage().asAndroidBitmap()
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        File(cache, "geometry-$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun partialWordIsReplacedAndConsecutiveTurnsShareOneHeader() {
        show()
        frame("draft", initial.copy(provisional = "The minimum is four"))
        node("provisional-line").assertHasNoClickAction()
        val unit = rect("live-group-a1").left / 16f
        assertEquals(12f, (rect("live-dock").top - rect("provisional-line").bottom) / unit, 1f)
        fun offset(row: String) = rect("transcript-row-$row").top - rect("live-group-$row").top
        assertEquals(offset("a1"), offset("b1"), 1f)
        frame("rewrite", initial.copy(provisional = "The minimum is forty sea"))
        compose.onNodeWithText("The minimum is four").assertDoesNotExist()
        compose.onNodeWithText("The minimum is forty sea").assertIsDisplayed()
        val final = TestData.line("a3", "The minimum is forty seats.", 7_400, ana)
        frame("committed", initial.copy(transcript = initial.transcript + final))
        node("provisional-line").assertDoesNotExist()
        val update = final.copy(cleaned = "The minimum is 40 seats.")
        frame("refined", initial.copy(transcript = initial.transcript + update))
        compose.onNodeWithText(final.text).assertDoesNotExist()
        compose.onNodeWithText(update.displayText).assertIsDisplayed()
        assertTrue(rect("transcript-row-a1").top < rect("transcript-row-a2").top)
        assertTrue(rect("transcript-row-a2").top < rect("transcript-row-b1").top)
        node("live-group-a1").assertIsDisplayed()
        node("live-group-a2").assertDoesNotExist()
        node("live-group-a3").assertIsDisplayed()
    }

    @Test fun readingOlderLinesSurvivesNewWordsAndJumpReturnsToLatest() {
        val lines = (0..32).map { index ->
            TestData.line("turn-$index", "Review item ${index + 1} before the next call.",
                3_000L * index, if (index % 2 == 0) ana else SpeakerLabel.You)
        }
        val page = initial.copy(transcript = lines, elapsedMs = 100_000)
        show(page)
        node("live-transcript").performTouchInput { swipeDown() }
        frame("paused-reader")
        node("jump-to-live").assertIsDisplayed()
        val anchor = lines.map { "transcript-row-${it.id}" }.first { tag ->
            runCatching { rect(tag).let { it.top > rect("live-transcript").top && it.height > 0 } }.getOrDefault(false)
        }
        val before = rect(anchor)
        frame("reading-update", page.copy(provisional = "We can send it by Wed"))
        assertEquals(before, rect(anchor))
        node("jump-to-live").performClick()
        node("provisional-line").assertIsDisplayed()
        node("jump-to-live").assertDoesNotExist()
        frame("caught-up")
    }

    @Test fun proactivePromptOpensItsSourceWithoutSendingAQuestion() {
        val prompt = Suggestion(
            id = "price", kind = SuggestionKind.SURFACE, angle = "contract floor",
            text = "Can we start with 40 seats and add more later?",
            evidence = listOf(Evidence("Pricing.md", "Team plans", "Minimum order: 40 seats.", 0.9)),
            decision = SuggestionDecision(true, 0.9, 0.8, 0.7, 0.6, "Relevant terms", TriggerKind.QUESTION),
            shownAtMs = 10_000, perspective = Perspective.THEIR_CLAIM, subjectUtteranceId = second.id
        )
        show()
        frame("prompt", initial.copy(suggestions = listOf(prompt)))
        node("suggestion-peek").assertIsDisplayed().performClick()
        frame("prompt-source")
        compose.onNodeWithText("Minimum order: 40 seats.").assertIsDisplayed()
        assertTrue(fake.actions.none { it.startsWith("ask:") })
    }
}
