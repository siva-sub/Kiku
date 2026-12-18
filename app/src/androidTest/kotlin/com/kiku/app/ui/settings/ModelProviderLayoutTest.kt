package com.kiku.app.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.controller.ModelCheckUiState
import com.kiku.app.controller.ProviderSetting
import com.kiku.app.fake.TestData
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.setup.SetupTaskRows
import com.kiku.core.SlotName
import com.kiku.pipeline.gateway.ProviderClass
import com.kiku.pipeline.gateway.Role
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ModelProviderLayoutTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun configureMovesBelowSpeechLabelsAndStillOpensTheCorrectProvider() {
        val speech = ProviderSetting(Role.ASR)
        var edited: ProviderSetting? = null
        compact {
            ProvidersSection(AppSnapshot(providers = listOf(speech)), onEdit = { edited = it }, onCheck = {})
        }
        val action = compose.onNodeWithTag("provider-configure-ASR")
        val label = compose.onNodeWithText("On device").fetchSemanticsNode().boundsInRoot
        assertTrue(action.fetchSemanticsNode().boundsInRoot.top >= label.bottom)
        action.assertHeightIsAtLeast(48.dp).performClick()
        compose.runOnIdle { assertEquals(speech, edited) }
    }

    @Test
    fun longCloudProviderLabelDoesNotCrowdOutTheSetupTask() {
        val speech = ProviderSetting(Role.ASR, ProviderClass.NETWORK)
        var edited: ProviderSetting? = null
        compact { SetupTaskRows(AppSnapshot(providers = listOf(speech)), onConfigure = { edited = it }) }
        val title = compose.onNodeWithText("Speech recognition").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val provider = compose.onNodeWithText("OpenAI-compatible · cloud endpoint").fetchSemanticsNode().boundsInRoot
        assertTrue(title.bottom <= provider.top)
        compose.onNodeWithText("Choose provider").performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
        compose.runOnIdle { assertEquals(speech, edited) }
    }

    @Test
    fun experimentalAndSelectedBadgesLeaveRoomForTheModelNameAndDetails() {
        val row = TestData.modelRow("dual", installed = true)
        compact {
            ModelCard(row.copy(pack = row.pack.copy(experimental = true)), selected = true,
                onInstall = {}, onCancel = {}, onVerify = {}, onDelete = {}, onSelect = {},
                checks = ModelCheckUiState(), onCheck = {}, onCancelCheck = {})
        }
        val title = compose.onNodeWithText(row.pack.displayName).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val badge = compose.onNodeWithText("Experimental").fetchSemanticsNode().boundsInRoot
        assertTrue(title.bottom <= badge.top)
        compose.onNodeWithText("Selected").assertIsDisplayed()
        compose.onNodeWithTag("model-details-dual").performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithText("Hide technical details").assertExists()
    }

    @Test
    fun roleSelectionIsAnnouncedAndChangesTheVisibleModelGroup() {
        val models = listOf(TestData.modelRow("notes"), TestData.modelRow("speech", slot = SlotName.LIVE_ASR))
        compact {
            ModelsSection(AppSnapshot(models = models), onInstall = {}, onInstallGated = { _, _ -> },
                onCancel = {}, onVerify = {}, onCheckRuntime = {}, onCancelRuntimeCheck = {},
                onDelete = {}, onSelect = {}, onRefresh = {})
        }
        compose.onNodeWithTag("model-role-live").assertIsSelected()
        compose.onNodeWithTag("model-role-notes").performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithTag("model-role-notes").assertIsSelected()
        compose.onNodeWithTag("model-role-live").assertIsNotSelected()
        compose.onNodeWithTag("model-notes").assertExists()
        compose.onNodeWithTag("model-speech").assertDoesNotExist()
    }

    private fun compact(content: @Composable () -> Unit) {
        compose.setContent {
            val density = Density(LocalDensity.current.density, fontScale = 1.8f)
            CompositionLocalProvider(LocalDensity provides density) {
                KikuTheme { Column(Modifier.width(248.dp).verticalScroll(rememberScrollState())) { content() } }
            }
        }
    }
}
