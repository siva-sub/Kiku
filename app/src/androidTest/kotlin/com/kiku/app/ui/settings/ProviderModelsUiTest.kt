package com.kiku.app.ui.settings

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import com.kiku.app.controller.ProviderSetting
import com.kiku.app.ui.FixtureWindow
import com.kiku.app.ui.fixturePhoto
import com.kiku.pipeline.gateway.ModelList
import com.kiku.pipeline.gateway.ProviderClass
import com.kiku.pipeline.gateway.ProviderModel
import com.kiku.pipeline.gateway.Role
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

/** Fixture catalogs: these tests never contact a provider or read a saved credential. */
class ProviderModelsUiTest {
    @get:Rule val compose = createComposeRule()
    private fun node(tag: String) = compose.onNodeWithTag(tag)
    private fun click(tag: String) = node(tag).performScrollTo().performClick()
    private fun loaded(tag: String) = compose.waitUntil(5_000) {
        compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
    }

    @Test fun deepSeekListsLimitsAndChoosingPreservesTheDraftUntilSave() {
        var calls = 0
        var saved: ProviderSetting? = null
        compose.setContent {
            FixtureWindow {
                ProviderEditor(ProviderSetting(Role.NOTES), onSave = { setting, key ->
                    assertEquals("dummy-only", key)
                    saved = setting
                }, onDismiss = {}, loadModels = { draft, key ->
                    check(draft.endpoint == "https://api.deepseek.com/v1" && key == "dummy-only")
                    calls++
                    ModelList.Loaded(listOf(
                        ProviderModel("deepseek-flash", 1048576, 393216, "DeepSeek-V4.1-Flash", listOf("low", "high", "max")),
                        ProviderModel("deepseek-v4-pro", 1048576, 393216, "DeepSeek-V4-Pro", listOf("low", "high", "max"))
                    ))
                })
            }
        }
        click("provider-class-NETWORK")
        click("provider-deepseek")
        node("provider-key").performScrollTo().performTextReplacement("dummy-only")
        compose.runOnIdle { assertEquals(0, calls) }
        click("provider-models")
        loaded("select-deepseek-v4-pro")
        node("select-deepseek-v4-pro").assertTextContains("1,048,576", substring = true)
            .assertTextContains("393,216", substring = true)
            .assertTextContains("low, high, max", substring = true)
        node("select-deepseek-flash").assertIsDisplayed()
        node("catalog-search").performTextReplacement("pro")
        node("select-deepseek-flash").assertDoesNotExist()
        click("select-deepseek-v4-pro")
        node("provider-model").assertTextContains("deepseek-v4-pro")
        click("model-effort")
        node("effort-high").performClick()
        click("model-budget")
        node("budget-32768").performClick()
        node("model-limits").assertTextContains("1,048,576", substring = true)
        compose.runOnIdle { assertEquals(1, calls); assertNull(saved) }
        node("provider-save").assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals("deepseek-v4-pro", saved?.model)
            assertEquals(32768, saved?.tuning?.budget)
            assertEquals("high", saved?.tuning?.effort)
            assertEquals(1048576, saved?.tuning?.context)
        }
    }

    @Test fun pickerReopensWithSupportedSettingsOnly() {
        val model = ProviderModel("deepseek-flash", 1048576, 393216, "DeepSeek-V4.1-Flash", listOf("low", "high", "max"))
        val initial = ProviderSetting(Role.NOTES, ProviderClass.NETWORK, "https://api.deepseek.com/v1", model.id)
        compose.setContent { FixtureWindow {
            ProviderEditor(initial, { _, _ -> }, {}, loadModels = { _, _ -> ModelList.Loaded(listOf(model,
                model.copy(id = "deepseek-v4-pro", name = "DeepSeek-V4-Pro"))) })
        } }
        click("provider-models")
        loaded("select-deepseek-v4-pro")
        node("select-deepseek-flash").fixturePhoto("model-list")
        click("select-deepseek-flash")
        click("model-effort")
        node("effort-medium").assertDoesNotExist()
        node("effort-low").performClick()
        click("model-budget")
        node("budget-32768").performClick()
        node("model-budget").fixturePhoto("model-tuning")
        node("provider-model").performScrollTo().performTextReplacement("custom")
        node("model-effort").assertDoesNotExist()
        node("model-budget").assertDoesNotExist()
    }

    @Test fun mimoUsesDocumentedToggleWithoutInventingEffortLevels() {
        val model = ProviderModel("mimo-v2.6-flash")
        val initial = ProviderSetting(Role.NOTES, ProviderClass.NETWORK, "https://api.xiaomimimo.com/v1", model.id)
        var saved: ProviderSetting? = null
        compose.setContent { FixtureWindow {
            ProviderEditor(initial, { setting, _ -> saved = setting }, {},
                loadModels = { _, _ -> ModelList.Loaded(listOf(model)) })
        } }
        click("provider-models")
        loaded("select-mimo-v2.6-flash")
        node("select-mimo-v2.6-flash").assertTextContains("Xiaomi specs", substring = true)
        click("select-mimo-v2.6-flash")
        node("model-limits").assertTextContains("128K", substring = true)
        click("model-effort")
        node("effort-high").assertDoesNotExist()
        node("effort-enabled").performClick()
        node("provider-save").performClick()
        compose.runOnIdle { assertEquals("enabled", saved?.tuning?.effort) }
    }

    @Test fun scribeAccessCanOutliveCatalogPermissions() {
        compose.setContent { FixtureWindow {
            ProviderEditor(ProviderSetting(Role.ASR), { _, _ -> }, {}, loadModels = { _, _ -> ModelList.CatalogDenied })
        } }
        click("provider-class-ELEVENLABS")
        click("provider-models")
        loaded("catalog-denied")
        node("catalog-denied").assertTextContains("Transcription may still work", substring = true)
        node("catalog-back").performClick()
        node("provider-model").assertTextContains("Files: scribe_v2", substring = true)
        node("provider-save").assertIsDisplayed()
    }

    @Test fun missingMiMoKeyAndCustomEndpointNeverInventModels() {
        compose.setContent { FixtureWindow {
            ProviderEditor(ProviderSetting(Role.CHAT), { _, _ -> }, {}, loadModels = { _, _ -> ModelList.NeedsKey })
        } }
        click("provider-class-NETWORK")
        click("provider-mimo")
        click("provider-models")
        loaded("catalog-needs-key")
        node("catalog-back").assertIsDisplayed().performClick()
        node("provider-model").assertTextContains("mimo-v2.6-flash")
        node("provider-endpoint").performScrollTo().performTextReplacement("https://example.test/v1")
        node("provider-models").assertDoesNotExist()
    }

    @Test fun deepgramLanguagesAndElevenLabsModeDoNotCrossProviders() {
        compose.setContent { FixtureWindow {
            ProviderEditor(ProviderSetting(Role.ASR), { _, _ -> }, {}, loadModels = { draft, _ ->
                if (draft.providerClass == ProviderClass.DEEPGRAM) {
                    ModelList.Loaded(listOf(ProviderModel("nova-2-meeting", languages = listOf("en", "ms"))))
                } else ModelList.Loaded(emptyList())
            })
        } }
        click("provider-class-DEEPGRAM")
        click("provider-models")
        loaded("select-nova-2-meeting")
        node("select-nova-2-meeting").assertTextContains("en, ms", substring = true)
        click("select-nova-2-meeting")
        node("provider-model").assertTextContains("nova-2-meeting")
        click("provider-class-ELEVENLABS")
        click("provider-models")
        loaded("catalog-empty")
        compose.onNodeWithText("scribe_v2_realtime", substring = true).assertExists()
        node("select-nova-2-meeting").assertDoesNotExist()
    }
}
