package com.kiku.app.ui.settings

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kiku.app.controller.ProviderSetting
import com.kiku.app.ui.FixtureWindow
import com.kiku.pipeline.gateway.OpenCodeModel
import com.kiku.pipeline.gateway.ProviderClass
import com.kiku.pipeline.gateway.Role
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class ProviderEditorOpenCodeUiTest {
    @get:Rule
    val compose = createComposeRule()

    private val standard = OpenCodeModel(
        id = "sample", name = "Atlas", endpoint = "https://opencode.ai/inference/openai/v1",
        go = false, free = true, training = null, limitedRegions = false
    )
    private val go = standard.copy(
        endpoint = "https://opencode.ai/inference/go/openai/v1/responses",
        go = true, training = true, limitedRegions = true
    )
    private val paid = go.copy(id = "pro", name = "Premium", free = false, training = false, limitedRegions = false)
    private val original = ProviderSetting(
        Role.NOTES, ProviderClass.NETWORK, "https://old.example.test/v1", "old", hasKey = true
    )

    @Test
    fun onlyCloudTextRolesOfferTheBrowserAndDiscoveryIsNotAutomaticUntilOpened() {
        val calls = AtomicInteger()
        val current = mutableStateOf(ProviderSetting(Role.ASR, ProviderClass.NETWORK))
        compose.setContent {
            FixtureWindow {
                ProviderEditor(current.value, onSave = { _, _ -> }, onDismiss = {}, loadOpenCode = {
                    calls.incrementAndGet()
                    emptyList()
                })
            }
        }
        compose.onNodeWithTag("provider-opencode").assertDoesNotExist()
        compose.runOnIdle { current.value = ProviderSetting(Role.EMBEDDINGS) }
        compose.onNodeWithTag("provider-opencode").assertDoesNotExist()
        for (role in listOf(Role.NOTES, Role.CHAT, Role.SUGGESTIONS)) {
            compose.runOnIdle { current.value = ProviderSetting(role) }
            compose.onNodeWithTag("provider-opencode").assertDoesNotExist()
            click("provider-class-NETWORK")
            compose.onNodeWithTag("provider-mimo").assertExists()
            compose.onNodeWithTag("provider-deepseek").assertExists()
            compose.onNodeWithTag("provider-opencode").assertExists()
        }
        assertEquals(0, calls.get())
    }

    @Test
    fun browseSearchAndChooseGoWithoutReusingTheOldKeyOrSavingUntilConfirmed() {
        val calls = AtomicInteger()
        var saved: ProviderSetting? = null
        compose.setContent {
            FixtureWindow {
                ProviderEditor(original, onSave = { setting, key ->
                    saved = setting
                    assertNull(key)
                }, onDismiss = {}, loadOpenCode = { isGo ->
                    calls.incrementAndGet()
                    if (isGo) listOf(go, paid) else listOf(standard)
                })
            }
        }
        compose.onNodeWithTag("provider-key").performScrollTo().performTextReplacement("fixture")
        click("provider-opencode")
        compose.onNodeWithTag("opencode-search").assertExists()
        awaitTag("opencode-go-pro")
        compose.onNodeWithTag("opencode-go-pro").assertTextContains("Go · Paid", substring = true)
            .assertTextContains("Training: no", substring = true)
        compose.onNodeWithTag("opencode-search").performTextReplacement("PREM")
        compose.onNodeWithTag("opencode-go-sample").assertDoesNotExist()
        compose.onNodeWithContentDescription("Clear search").performClick()
        click("opencode-FREE")
        compose.onNodeWithTag("opencode-go-pro").assertDoesNotExist()
        compose.onNodeWithTag("opencode-standard-sample").assertTextContains("Standard · Free", substring = true)
            .assertHasNoClickAction()
            .assertTextContains("Training: unknown", substring = true)
        compose.onNodeWithTag("opencode-go-sample").assertTextContains("Go · Free", substring = true)
            .assertTextContains("Training: yes", substring = true)
            .assertTextContains("Limited regions", substring = true)
        assertEquals(2, calls.get())
        click("opencode-go-sample")
        compose.onNodeWithText("Remove stored key on Save").assertDoesNotExist()
        compose.runOnIdle { assertNull(saved) }
        compose.onNodeWithTag("provider-save").performClick()
        compose.runOnIdle {
            assertEquals(original.copy(endpoint = go.endpoint, model = go.id, hasKey = false), saved?.copy(tuning = null))
            assertEquals(go.id, saved?.tuning?.model)
        }
    }

    @Test
    fun refreshAfterFailureRecoversAndDismissingLeavesTheDraftAlone() {
        val offline = AtomicBoolean(true)
        var saved: ProviderSetting? = null
        compose.setContent {
            FixtureWindow {
                ProviderEditor(original, onSave = { setting, key ->
                    saved = setting
                    assertEquals("fixture", key)
                }, onDismiss = {}, loadOpenCode = { isGo ->
                    if (offline.get()) emptyList() else if (isGo) listOf(go) else listOf(standard)
                })
            }
        }
        compose.onNodeWithTag("provider-key").performScrollTo().performTextReplacement("fixture")
        click("provider-opencode")
        awaitTag("opencode-unavailable")
        offline.set(false)
        click("opencode-refresh")
        awaitTag("opencode-go-sample")
        compose.onNodeWithContentDescription("Close sheet").performClick()
        compose.onNodeWithTag("provider-save").performClick()
        compose.runOnIdle { assertEquals(original, saved) }
    }

    private fun click(tag: String) {
        compose.onNodeWithTag(tag).performScrollTo().performClick()
    }

    private fun awaitTag(tag: String) {
        compose.waitUntil(5_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
    }
}
