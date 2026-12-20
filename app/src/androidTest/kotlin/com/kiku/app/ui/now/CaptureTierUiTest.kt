package com.kiku.app.ui.now

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kiku.app.BuildConfig
import com.kiku.app.capture.TierAvailability
import com.kiku.app.controller.AppController
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.controller.CaptureUiState
import com.kiku.app.fake.FakeAppController
import com.kiku.app.ui.KikuApp
import com.kiku.app.ui.components.PermissionState
import com.kiku.core.CaptureTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CaptureTierUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun microphoneSetupDoesNotLockPlaybackOnNowOrStartARecording() {
        val fake = FakeAppController(AppSnapshot(consentAccepted = true, setupComplete = false))
        val permission = show(fake)
        repeat(2) { compose.onNodeWithTag("onboarding-continue").performScrollTo().performClick() }
        compose.runOnIdle { permission.granted = true }
        compose.onNodeWithText("Change what Kiku hears").performScrollTo().performClick()
        compose.onNodeWithText("Microphone").performScrollTo().assertIsEnabled().performClick()
        compose.onNodeWithText("Done").performScrollTo().performClick()
        compose.onNodeWithTag("setup-finish").performScrollTo().performClick()
        compose.onNodeWithTag("capture-tier-row").assertExists()
        compose.runOnIdle {
            assertEquals(CaptureTier.MIC_ONLY, fake.state.value.captureTier)
            fake.publishAvailability(CaptureUiState.uncheckedTiers())
        }
        compose.onNodeWithTag("capture-tier-row").performScrollTo().performClick()
        compose.onNodeWithText("Microphone + playback").performScrollTo().assertIsEnabled().performClick()
        compose.onNodeWithText("Privileged (Shizuku)").assertIsNotEnabled()
        compose.onNodeWithText("Done").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(CaptureTier.PLAYBACK, fake.state.value.captureTier)
            assertTrue(fake.actions.none {
                it == "prepareStart" || it.startsWith("commitStart") || it == "requestShizukuAccess"
            })
        }
    }

    @Test fun microphoneResultEnablesPlaybackInPlaceWithoutAnActivityRestart() {
        val fake = FakeAppController(AppSnapshot(consentAccepted = true, setupComplete = true))
        show(fake)
        compose.onNodeWithTag("capture-tier-row").performScrollTo().performClick()
        val playback = compose.onNodeWithText("Microphone + playback")
        playback.assertIsNotEnabled()
        compose.onNode(hasAnyAncestor(hasTestTag("tier-sheet")) and hasText("Allow"))
            .performScrollTo().performClick()
        playback.performScrollTo().assertIsEnabled()
        assertEquals(CaptureTier.MIC_ONLY, fake.state.value.captureTier)
        assertTrue("prepareStart" !in fake.actions)
    }

    @Test fun settingsPickerAlsoUpdatesOnThePermissionResultWithoutManualRefresh() {
        val fake = FakeAppController(AppSnapshot(consentAccepted = true, setupComplete = true))
        show(fake)
        compose.onNodeWithText("Settings").performClick()
        compose.onNodeWithTag("settings-list").performScrollToNode(hasTestTag("settings-recording"))
        compose.onNodeWithTag("settings-recording").performClick()
        val playback = compose.onNodeWithText("Microphone + playback")
        playback.assertIsNotEnabled()
        compose.onNodeWithText("Allow").performScrollTo().performClick()
        playback.performScrollTo().assertIsEnabled().performClick()
        assertEquals(CaptureTier.PLAYBACK, fake.state.value.captureTier)
        assertTrue("prepareStart" !in fake.actions)
    }

    @Test fun resumeRechecksAnOpenPickerWithoutOverridingMissingProjectionOrRevocation() {
        val permission = show(FakeAppController(AppSnapshot(consentAccepted = true, setupComplete = true)))
        compose.runOnIdle {
            permission.granted = true
            permission.supportsProjection = false
        }
        compose.onNodeWithTag("capture-tier-row").performScrollTo().performClick()
        val playback = compose.onNodeWithText("Microphone + playback")
        playback.assertIsNotEnabled()
        compose.onNodeWithText("No media projection service").assertExists()
        compose.runOnIdle {
            permission.lifecycle.currentState = Lifecycle.State.STARTED
            permission.supportsProjection = true
            permission.lifecycle.currentState = Lifecycle.State.RESUMED
        }
        playback.assertIsEnabled()
        compose.runOnIdle {
            permission.lifecycle.currentState = Lifecycle.State.STARTED
            permission.granted = false
            permission.lifecycle.currentState = Lifecycle.State.RESUMED
        }
        playback.assertIsNotEnabled()
    }

    @Test fun personalMicAppliesToOnePrepareEvenIfTheRequestIsRefused() {
        assumeTrue(BuildConfig.AUDIO_QUALITY)
        val fake = FakeAppController(AppSnapshot(consentAccepted = true, setupComplete = true))
        val choices = mutableListOf<Boolean>()
        val permission = show(fake, onPrepare = { choices += it })
        compose.runOnIdle {
            permission.granted = true
            permission.lifecycle.currentState = Lifecycle.State.STARTED
            permission.lifecycle.currentState = Lifecycle.State.RESUMED
        }
        compose.onNodeWithTag("start-disc").performClick()
        compose.onNodeWithTag("personal-mic").performScrollTo().performClick()
        repeat(2) { compose.onNodeWithTag("start-disc").performScrollTo().performClick() }
        compose.runOnIdle { assertEquals(listOf(false, true, false), choices) }
    }

    private fun show(fake: FakeAppController, onPrepare: (Boolean) -> Unit = fake::prepareStart): Microphone {
        val permission = Microphone(InstrumentationRegistry.getInstrumentation().targetContext)
        compose.runOnUiThread { permission.lifecycle.currentState = Lifecycle.State.RESUMED }
        val controller = object : AppController by fake {
            override fun prepareStart(personalMic: Boolean) = onPrepare(personalMic)
            override fun refreshCaptureSettings(includeCatalog: Boolean) {
                fake.publishAvailability(listOf(
                    TierAvailability(CaptureTier.MIC_ONLY, permission.granted, null),
                    TierAvailability(CaptureTier.PLAYBACK, permission.granted && permission.supportsProjection,
                        if (permission.supportsProjection) null else "No media projection service"),
                    TierAvailability(CaptureTier.PRIVILEGED, false, "Shizuku not set up")
                ))
            }
        }
        compose.setContent {
            CompositionLocalProvider(
                LocalContext provides permission,
                LocalLifecycleOwner provides permission,
                LocalActivityResultRegistryOwner provides permission
            ) { KikuApp(controller) }
        }
        return permission
    }

    /** Fake both the result and the subsequent platform check, never a device permission grant. */
    private class Microphone(context: Context) : ContextWrapper(context), ActivityResultRegistryOwner, LifecycleOwner {
        override val lifecycle = LifecycleRegistry(this)
        var granted = false
        var supportsProjection = true
        override fun checkSelfPermission(permission: String): Int = when {
            permission != Manifest.permission.RECORD_AUDIO -> super.checkSelfPermission(permission)
            granted -> PackageManager.PERMISSION_GRANTED
            else -> PackageManager.PERMISSION_DENIED
        }

        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?
            ) {
                assertEquals(Manifest.permission.RECORD_AUDIO, input)
                granted = true
                dispatchResult(requestCode, true)
            }
        }
    }

    @Test fun processingControlsExplainWhyRoomRecoveryNeedsTwoInputs() {
        val fake = FakeAppController(AppSnapshot(setupComplete = true, consentAccepted = true))
        show(fake)
        compose.onNodeWithTag("now-list").performScrollToNode(hasTestTag("room-recovery"))
        compose.onNodeWithTag("room-recovery").assertIsNotEnabled()
        compose.onNodeWithTag("now-list").performScrollToNode(hasTestTag("now-environment"))
        compose.onNodeWithTag("now-environment").assertIsEnabled()
        compose.onNodeWithTag("now-list").performScrollToNode(hasTestTag("record-only"))
        compose.onNodeWithTag("record-only").assertIsEnabled()
        compose.runOnIdle { assertTrue("prepareStart" !in fake.actions) }
    }

    @Test fun aSecondGestureCannotAdoptAPreparedMicrophone() {
        val fake = FakeAppController(AppSnapshot(captureTier = CaptureTier.PLAYBACK))
        val press = starter(fake)
        assertTrue(press.start())
        assertTrue(!starter(fake).start())
        assertEquals(listOf("prepareStart"), fake.actions)
    }

    @Test fun refusedPrepareDoesNotAskForProjectionOrCommitOnReleaseOrAccessibilityClick() {
        val fake = FakeAppController(AppSnapshot(captureTier = CaptureTier.PLAYBACK))
        val controller = object : AppController by fake {
            override fun prepareStart(personalMic: Boolean) = Unit
        }
        val starter = starter(controller)
        starter.start()
        starter.commit()
        starter.accessibilityStart()
        assertTrue(fake.actions.isEmpty())
    }

    @Test fun canceledPlaybackIgnoresALateProjectionGrant() {
        val fake = FakeAppController(AppSnapshot(captureTier = CaptureTier.PLAYBACK))
        val starter = starter(fake)
        assertTrue(starter.start())
        starter.projectionResult(Activity.RESULT_CANCELED, null)
        starter.projectionResult(Activity.RESULT_OK, Intent())
        assertEquals(listOf("prepareStart", "cancelStart"), fake.actions)
    }

    private fun starter(controller: AppController) = NowStarter(
        controller = controller,
        microphone = PermissionState(granted = true, request = { error("Unexpected permission request") },
            openSettings = {}),
        context = InstrumentationRegistry.getInstrumentation().targetContext,
        tier = CaptureTier.PLAYBACK,
        launchProjection = { error("Unexpected projection prompt") },
        setError = {}
    )
}
