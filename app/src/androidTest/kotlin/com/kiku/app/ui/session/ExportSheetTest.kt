package com.kiku.app.ui.session

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kiku.app.controller.AppController
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.fake.FakeAppController
import com.kiku.app.files.ExportFormat
import com.kiku.app.files.ExportOptions
import com.kiku.app.files.ExportSource
import com.kiku.app.ui.KikuTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ExportSheetTest {
    @get:Rule val compose = createComposeRule()
    private val requests = mutableListOf<Pair<ExportOptions, Uri?>>()
    private val picker = TestPicker()

    private fun show(hasTranscript: Boolean = true, audio: ExportFormat? = null) {
        val source = ExportSource("meeting", "Private title", hasTranscript, audio)
        val snapshot = AppSnapshot(pendingExport = source)
        val controller = object : AppController by FakeAppController(snapshot) {
            override fun finishExport(sessionId: String, options: ExportOptions, saveTo: Uri?) {
                assertEquals("meeting", sessionId)
                requests += options to saveTo
            }
        }
        compose.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                KikuTheme { ExportHost(controller, snapshot) }
            }
        }
    }

    private fun tap(tag: String) = compose.onNodeWithTag(tag).performScrollTo().performClick()

    @Test
    fun shareUsesOnlyTheSelectedTranscriptOptions() {
        show()
        compose.onNodeWithTag("export-speakers").assertIsOff()
        tap("export-speakers")
        tap("export-timestamps")
        tap("export-markdown")
        tap("export-share")
        compose.runOnIdle {
            assertEquals(ExportOptions(ExportFormat.MARKDOWN, true, true), requests.single().first)
            assertEquals(null, requests.single().second)
        }
        tap("export-srt")
        compose.onNodeWithTag("export-speakers").assertIsOn()
        compose.onNodeWithTag("export-timestamps").assertDoesNotExist()
    }

    @Test
    fun onlyTheMeetingFormatIsOfferedForNotesOnlyAndDisclosesMyNotes() {
        show(hasTranscript = false)
        compose.onNodeWithTag("export-audio").assertDoesNotExist()
        compose.onNodeWithTag("export-text").assertDoesNotExist()
        compose.onNodeWithTag("export-speakers").assertDoesNotExist()
        compose.onNodeWithText("Includes My notes", substring = true).assertExists()
        tap("export-share")
        compose.runOnIdle { assertEquals(ExportFormat.MEETING, requests.single().first.format) }
    }

    @Test
    fun audioSaveAsUsesTheRecordingMimeAndCancelNeverSharesInstead() {
        show(audio = ExportFormat.M4A)
        tap("export-audio")
        compose.onNodeWithTag("export-speakers").assertDoesNotExist()
        tap("export-save")
        compose.runOnIdle {
            assertEquals(Intent.ACTION_CREATE_DOCUMENT, picker.intent.action)
            assertEquals("recording.m4a", picker.intent.getStringExtra(Intent.EXTRA_TITLE))
            assertEquals("audio/mp4", picker.intent.type)
            assertTrue(requests.isEmpty())
            picker.destination = Uri.parse("content://documents/recording")
        }
        tap("export-save")
        compose.runOnIdle { assertEquals(ExportOptions(ExportFormat.M4A) to picker.destination, requests.single()) }
    }

    @Test
    fun aPendingPickerCannotTurnALabelFreeSaveIntoAFullMeetingExport() {
        picker.defer = true
        show()
        tap("export-save")
        tap("export-meeting")
        compose.runOnIdle {
            val destination = Uri.parse("content://documents/transcript")
            picker.complete(destination)
            assertEquals(ExportOptions(ExportFormat.TEXT) to destination, requests.single())
        }
    }

    private class TestPicker : ActivityResultRegistryOwner {
        var destination: Uri? = null
        var defer = false
        lateinit var complete: (Uri?) -> Unit
        lateinit var intent: Intent
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?
            ) {
                intent = contract.createIntent(InstrumentationRegistry.getInstrumentation().targetContext, input)
                complete = { uri ->
                    val result = if (uri != null) Activity.RESULT_OK else Activity.RESULT_CANCELED
                    dispatchResult(requestCode, result, Intent().setData(uri))
                }
                if (!defer) complete(destination)
            }
        }
    }
}
