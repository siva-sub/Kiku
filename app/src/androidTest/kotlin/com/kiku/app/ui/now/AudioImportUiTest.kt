package com.kiku.app.ui.now

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kiku.app.controller.AppController
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.fake.FakeAppController
import com.kiku.app.ui.KikuApp
import com.kiku.core.SessionPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AudioImportUiTest {
    @get:Rule val compose = createComposeRule()
    private val ready = AppSnapshot(consentAccepted = true, setupComplete = true)
    private val uri = Uri.parse("content://recorder.test/recordings/1")
    private val selection = listOf(uri, Uri.parse("content://recorder.test/recordings/2"))
    private lateinit var imports: AudioImports

    @Test fun nowOpensTheAudioPickerAndWaitsForExplicitConfirmation() {
        val controller = showPicker()
        compose.onNodeWithTag("now-import-audio").performClick()
        compose.onNodeWithText("Import 2 recordings?").assertExists()
        assertTrue(controller.batches.isEmpty())
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithTag("now-import-audio").performClick()
        compose.onNodeWithText("Import").performClick()
        compose.onNodeWithText("Import 2 recordings?").assertDoesNotExist()
        assertEquals(listOf(selection), controller.batches)
    }

    @Test fun filesAndFoldersUsesTheSameMultiPickerAndWaitsForConfirmation() {
        val controller = showPicker()
        compose.onNodeWithText("Settings").performClick()
        for (tag in listOf("settings-files", "import-audio")) {
            compose.onNodeWithTag("settings-list").performScrollToNode(hasTestTag(tag))
            compose.onNodeWithTag(tag).performScrollTo().performClick()
        }
        compose.onNodeWithText("Import 2 recordings?").assertExists()
        assertTrue(controller.batches.isEmpty())
        compose.onNodeWithText("Import").performClick()
        assertEquals(listOf(selection), controller.batches)
    }

    private fun showPicker(): BatchController {
        val picker = AudioPicker(selection)
        val controller = BatchController(ready)
        compose.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                KikuApp(controller)
                AudioImportDialog(controller, hasGrant = { it in selection })
            }
        }
        return controller
    }

    @Test fun activeImportAllowsOneConfirmedBatchWhileRespectingTemporaryGrants() {
        val controller = BatchController(ready.copy(importingAudio = true, phase = SessionPhase.TRANSCRIBING))
        compose.setContent {
            imports = viewModel()
            AudioImportDialog(controller, hasGrant = { it in selection })
        }
        compose.runOnIdle { imports.offer(selection) }
        compose.onNodeWithText("background", substring = true).assertExists()
        compose.onNodeWithText("Add to queue").performClick()
        compose.runOnIdle { imports.offer(selection + Uri.parse("content://recorder.test/missing")) }
        compose.onNodeWithText("Add to queue").performClick()
        compose.onNodeWithText("Can’t open audio").assertExists()
        assertEquals(listOf(selection), controller.batches)
    }

    @Test fun setupComesFirstAndRevokedAccessDoesNotStartAnImport() {
        val controller = FakeAppController(ready.copy(setupComplete = false))
        showShare(controller, hasGrant = false)
        compose.onNodeWithText("Import audio?").assertDoesNotExist()
        compose.runOnIdle { controller.completeSetup() }
        compose.onNodeWithText("Import").performClick()
        compose.onNodeWithText("Can’t open audio").assertExists()
        assertTrue(controller.actions.none { it.startsWith("importAudio:") })
    }

    @Test fun sharingDuringRecordingNeverStopsOrReplacesTheSession() {
        val controller = FakeAppController(ready.copy(liveSessionId = "live", phase = SessionPhase.RECORDING))
        showShare(controller)
        compose.onNodeWithText("Import unavailable").assertExists()
        compose.onNodeWithText("OK").performClick()
        compose.onNodeWithTag("live-dock").assertExists()
        assertTrue(controller.actions.none { it == "stop" || it.startsWith("importAudio:") })
    }

    @Test fun replacementAndRepeatedTapsCannotImportAStaleRequestOrImportTwice() {
        val controller = FakeAppController(ready)
        showShare(controller)
        val other = Uri.parse("content://recorder.test/recordings/2")
        compose.runOnIdle {
            val first = requireNotNull(imports.pending)
            imports.offer(listOf(other))
            val second = requireNotNull(imports.pending)
            imports.confirm(first, controller) { true }
            repeat(2) { imports.confirm(second, controller) { true } }
        }
        assertEquals(listOf("importAudio:$other"), controller.actions.filter { it.startsWith("importAudio:") })
    }

    private fun showShare(controller: FakeAppController, hasGrant: Boolean = true) {
        compose.setContent {
            imports = viewModel()
            KikuApp(controller)
            AudioImportDialog(controller, hasGrant = { hasGrant })
        }
        compose.runOnIdle { imports.offer(listOf(uri)) }
    }
}

private class BatchController(snapshot: AppSnapshot) : AppController by FakeAppController(snapshot) {
    val batches = mutableListOf<List<Uri>>()
    override fun importAudioFiles(uris: List<Uri>) { batches.add(uris) }
}

private class AudioPicker(private val selected: List<Uri>) : ActivityResultRegistryOwner {
    override val activityResultRegistry = object : ActivityResultRegistry() {
        override fun <I, O> onLaunch(
            requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?
        ) {
            val intent = contract.createIntent(InstrumentationRegistry.getInstrumentation().targetContext, input)
            assertEquals(Intent.ACTION_OPEN_DOCUMENT, intent.action)
            assertTrue(intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false))
            assertEquals(listOf("audio/*"), intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)?.toList())
            val clips = ClipData.newRawUri("Audio", selected.first())
            selected.drop(1).forEach { clips.addItem(ClipData.Item(it)) }
            dispatchResult(requestCode, Activity.RESULT_OK, Intent().apply { clipData = clips })
        }
    }
}
