package com.kiku.app.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.controller.OptionalEngineRow
import com.kiku.app.fake.FakeAppController
import com.kiku.app.fake.TestData
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.LocalReduceMotion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Exercise narrow settings content without a device picker, a real profile or any model downloads. */
@RunWith(AndroidJUnit4::class)
class SettingsSectionsUiTest {
    @get:Rule val compose = createComposeRule()

    private fun show(content: @Composable () -> Unit) {
        compose.setContent {
            KikuTheme {
                CompositionLocalProvider(
                    LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.5f),
                    LocalReduceMotion provides true
                ) {
                    Column(Modifier.width(280.dp).testTag("page").verticalScroll(rememberScrollState())) {
                        content()
                    }
                }
            }
        }
    }

    private fun bounds(tag: String) = compose.onNodeWithTag(tag).getUnclippedBoundsInRoot()

    @Test fun optionalCardsUseThePageWidthAndOnlyOneGapBetweenAvailableEngines() {
        val row = OptionalEngineRow("a", "First engine", available = true, downloaded = false, enabled = false)
        val rows = listOf(row, row.copy(id = "hidden", available = false), row.copy(id = "b", label = "Second engine"))
        show { OptionalEnginesSection(rows, onToggle = { _, _ -> }, onDownload = {}) }
        compose.onNodeWithTag("engine-hidden").assertDoesNotExist()
        val first = bounds("engine-a")
        val page = bounds("page")
        assertEquals(page.left.value, first.left.value, 1f)
        assertEquals(page.right.value, first.right.value, 1f)
        assertEquals(12f, (bounds("engine-b").top - first.bottom).value, 1f)
    }

    @Test fun largeTextGivesEachBrightnessModeItsOwnFullSizeTarget() {
        show { AppearanceSection() }
        val system = bounds("theme-mode-SYSTEM")
        val light = bounds("theme-mode-LIGHT")
        assertTrue(system.bottom - system.top >= 48.dp && light.bottom - light.top >= 48.dp)
        assertTrue(system.bottom <= light.top && light.bottom <= bounds("theme-mode-DARK").top)
    }

    @Test fun profileActionsStaySeparatedAndEditingDoesNotChangeTheOwner() {
        val person = TestData.profile("p", "Long synthetic display name")
        var edited = false
        show {
            PrivacySection(AppSnapshot(profiles = listOf(person)), onEnrol = { _, _ -> }, onDelete = {},
                onChooseOwner = { error("Unexpected owner selection") }, onEditProfile = { edited = it == person },
                onReEnrol = {}, onCancelEnrolment = {})
        }
        compose.onNodeWithText("Speaker profiles").assertDoesNotExist()
        val edit = bounds("profile-edit-p")
        assertTrue(edit.top - bounds("owner-select-p").bottom >= 7.dp)
        assertTrue(bounds("profile-reenrol-p").top - edit.bottom >= 7.dp)
        compose.onNodeWithTag("profile-edit-p").performScrollTo().performClick()
        compose.runOnIdle { assertTrue(edited) }
    }

    @Test fun advancedRecordingDisclosureNeverRequestsAccessOnItsOwn() {
        val state = AppSnapshot(liveSessionId = "synthetic")
        val fake = FakeAppController(state)
        show { CaptureSettingsSection(fake, state) }
        compose.onNodeWithTag("shizuku-request").assertDoesNotExist()
        compose.onNodeWithText("Advanced · Shizuku").performScrollTo().performClick()
        compose.onNodeWithTag("shizuku-request").performScrollTo().assertIsDisplayed().assertIsNotEnabled()
        compose.onNodeWithText("Hide Shizuku settings").performScrollTo().performClick()
        compose.onNodeWithTag("shizuku-request").assertDoesNotExist()
        compose.runOnIdle { assertTrue(fake.actions.isEmpty()) }
    }
}
