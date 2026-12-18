package com.kiku.app.controller

import com.kiku.pipeline.gateway.ModelTuning
import com.kiku.pipeline.gateway.ProviderClass
import com.kiku.pipeline.gateway.Role
import com.kiku.pipeline.gateway.ThinkingLevel
import com.kiku.pipeline.gateway.ThinkingOverride
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelTuningPreferencesTest {
    private val values = mutableMapOf<String, String>()
    private fun store() = ModelTuningPreferences(values::get) { changes ->
        changes.forEach { (key, value) -> if (value == null) values.remove(key) else values[key] = value }
    }

    private val go = "https://opencode.ai/inference/go/openai/v1"
    private val deepSeek = "https://api.deepseek.com/v1"
    private val model = ModelTuning(go, "sample.v2", 64000, 4096, 56000, listOf("medium", "high"), "medium", 9000)
    private val draft = ProviderSaveRequest(Role.CHAT, ProviderClass.NETWORK, go, model.model, "not-a-model-key",
        tuning = model)
    private val chat = ProviderSetting(Role.CHAT, ProviderClass.NETWORK, go, model.model)

    @Test fun restartRestoresOnlyTheChosenTaskEndpointAndModelWithoutCredentials() {
        store().save(chat.copy(tuning = model).saveRequest("not-a-model-key"))
        assertFalse(values.toString().contains("not-a-model-key"))
        assertEquals(model, store().load(chat))
        assertNull(store().load(chat.copy(role = Role.NOTES)))
        assertNull(store().load(chat.copy(endpoint = "$go/responses")))
        assertNull(store().load(chat.copy(model = "replacement")))
        assertNull(store().load(chat.copy(providerClass = ProviderClass.LOCAL_SERVER)))
        val notes = model.copy(effort = "high", budget = 5000)
        store().save(draft.copy(role = Role.NOTES, tuning = notes))
        assertEquals(notes, store().load(chat.copy(role = Role.NOTES)))
        assertEquals(model, store().load(chat))
    }

    @Test fun staleSelectionOrResetCannotBringBackOldTuningEvenWhenSwitchingBack() {
        listOf(draft.copy(model = "replacement"), draft.copy(endpoint = "$go/responses"),
            draft.copy(providerClass = ProviderClass.ON_DEVICE), draft.copy(tuning = null)).forEach { change ->
            store().save(draft)
            store().save(change)
            assertNull(store().load(chat))
            assertNull(store().load(chat.copy(endpoint = change.endpoint, model = change.model)))
        }
    }

    @Test fun aLateResponseCannotAttachMetadataToAReplacementRouteAtRequestTime() {
        val selected = chat.copy(tuning = model)
        val state = AppSnapshot(providers = listOf(selected))
        assertEquals(model, state.tuningFor(Role.CHAT))
        val custom = "https://custom.example/v1"
        listOf(selected.copy(model = "replacement"), selected.copy(endpoint = "$go/responses"),
            selected.copy(endpoint = custom, tuning = model.copy(endpoint = custom)),
            selected.copy(role = Role.ASR)).forEach { changed ->
            assertNull(state.copy(providers = listOf(changed)).tuningFor(changed.role))
        }
    }

    @Test fun corruptStoredFieldsCannotOverflowOrInjectUnsupportedEfforts() {
        store().save(draft)
        values["tuning.CHAT.output"] = "2147483648"
        values["tuning.CHAT.input"] = "3.5"
        values["tuning.CHAT.budget"] = "-1"
        values["tuning.CHAT.effort"] = "unknown"
        assertEquals(model.copy(output = null, input = null, budget = null, effort = null), store().load(chat))
    }

    @Test fun onlyOfficialTextCatalogsAreEligible() {
        listOf("$go/external", "https://api.deepseek.com.example.org/v1", "https://unknown.example/v1").forEach { url ->
            store().save(draft.copy(endpoint = url, tuning = model.copy(endpoint = url)))
            assertNull(store().load(chat.copy(endpoint = url)))
        }
        listOf(Role.ASR, Role.EMBEDDINGS).forEach { role ->
            store().save(draft.copy(role = role))
            assertNull(store().load(chat.copy(role = role)))
        }
        assertTrue(values.isEmpty())
    }

    @Test fun invalidCapsAndUnsupportedEffortsAreNotRestored() {
        val response = "$go/responses"
        val bad = model.copy(endpoint = response, input = -1, output = 0, budget = 64001,
            efforts = listOf("high", "unknown", "high"), effort = "medium")
        store().save(draft.copy(endpoint = response, tuning = bad))
        assertEquals(ModelTuning(response, model.model, context = 64000, efforts = listOf("high")),
            store().load(chat.copy(endpoint = response)))
        assertFalse(values.toString().contains("unknown"))
        val mimo = "https://api.xiaomimimo.com/v1"
        val idOnly = ModelTuning(mimo, "mimo-sample")
        store().save(draft.copy(endpoint = mimo, model = idOnly.model, tuning = idOnly))
        assertEquals(idOnly, store().load(chat.copy(endpoint = mimo, model = idOnly.model)))
    }

    @Test fun deepSeekMirrorsTheActualTaskDefaultAndDoesNotReplaceItOnUnrelatedSaves() {
        val tuning = model.copy(endpoint = deepSeek, efforts = listOf("high", "low"), effort = "high")
        val direct = chat.copy(endpoint = deepSeek)
        val request = draft.copy(endpoint = deepSeek, tuning = tuning)
        store().save(request)
        assertEquals("HIGH", values["thinking.CHAT"])
        assertEquals(tuning, store().load(direct))
        values["thinking.CHAT"] = "LOW"
        assertEquals(tuning.copy(effort = "low"), store().load(direct))
        store().save(request.copy(tuning = null))
        assertEquals("LOW", values["thinking.CHAT"])
        store().save(draft)
        assertEquals("LOW", values["thinking.CHAT"])
        store().save(request.copy(tuning = tuning.copy(effort = null)))
        assertEquals("OFF", values["thinking.CHAT"])
        assertNull(store().load(direct)?.effort)
    }

    @Test fun singleRequestDeepSeekOverrideNeverChangesTheDefault() = runTest {
        val direct = chat.copy(endpoint = deepSeek, tuning = model.copy(endpoint = deepSeek,
            efforts = listOf("low", "high"), effort = "high"))
        val state = AppSnapshot(providers = listOf(direct), thinkingLevels = mapOf(Role.CHAT to ThinkingLevel.HIGH))
        assertEquals(listOf(ThinkingLevel.OFF, ThinkingLevel.LOW, ThinkingLevel.HIGH),
            state.allowedThinkingLevels(Role.CHAT))
        withContext(ThinkingOverride(ThinkingLevel.LOW)) {
            assertEquals(ThinkingLevel.LOW, state.requestThinking(Role.CHAT))
        }
        withContext(ThinkingOverride(ThinkingLevel.OFF)) {
            assertEquals(ThinkingLevel.OFF, state.requestThinking(Role.CHAT))
        }
        withContext(ThinkingOverride(ThinkingLevel.MAX)) {
            assertEquals(ThinkingLevel.HIGH, state.requestThinking(Role.CHAT))
        }
        assertEquals(ThinkingLevel.HIGH, state.requestThinking(Role.CHAT))
        assertEquals(ThinkingLevel.entries, state.copy(providers = listOf(direct.copy(tuning = null)))
            .allowedThinkingLevels(Role.CHAT))
        val unadvertised = direct.copy(tuning = ModelTuning(deepSeek, direct.model))
        assertEquals(listOf(ThinkingLevel.OFF), state.copy(providers = listOf(unadvertised))
            .allowedThinkingLevels(Role.CHAT))
        val other = state.copy(providers = listOf(chat.copy(tuning = model)))
        withContext(ThinkingOverride(ThinkingLevel.HIGH)) {
            assertEquals(ThinkingLevel.OFF, other.requestThinking(Role.CHAT))
            assertEquals(model, other.tuningFor(Role.CHAT))
        }
    }
}
