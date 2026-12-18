package com.kiku.app.ui.settings

import com.kiku.app.controller.ProviderSetting
import com.kiku.pipeline.gateway.OpenCodeModel
import com.kiku.pipeline.gateway.ProviderClass
import com.kiku.pipeline.gateway.Role
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class ProviderEditorOpenCodeTest {
    private val standard = OpenCodeModel(
        id = "shared-v1", name = "Nova", endpoint = "https://opencode.ai/inference/openai/v1",
        go = false, free = true, training = null, limitedRegions = false
    )
    private val go = standard.copy(
        endpoint = "https://opencode.ai/inference/go/openai/v1/responses",
        go = true, training = true, limitedRegions = true
    )
    private val paid = go.copy(id = "bolt", name = "Bolt Pro", free = false, training = false)
    private val listings = OpenCodeListings(
        go = listOf(go, paid), standard = listOf(standard, standard.copy(id = "premium", free = false))
    )

    @Test
    fun goIncludesItsPaidAndFreeModelsWhileFreeKeepsBothRoutesForSharedIds() {
        assertEquals(listOf(go, paid), listings.visible(OpenCodeTab.GO, ""))
        assertEquals(listOf(standard, go), listings.visible(OpenCodeTab.FREE, ""))
    }

    @Test
    fun searchMatchesNameOrIdWithinTheSelectedFilter() {
        assertEquals(listOf(paid), listings.visible(OpenCodeTab.GO, "  PrO "))
        assertEquals(listOf(standard, go), listings.visible(OpenCodeTab.FREE, "V1"))
        assertTrue(listings.visible(OpenCodeTab.FREE, "bolt").isEmpty())
    }

    @Test
    fun selectingAModelUsesItsExactRouteAndDropsDraftCredentialsAndFlags() {
        val original = ProviderSetting(Role.CHAT, ProviderClass.NETWORK, standard.endpoint, "old", hasKey = true)
        val draft = providerEditorState(original).copy(key = "fixture", removeKey = true, allowInsecureLocal = true)
        for (model in listOf(go, standard)) {
            val selected = draft.openCode(model)
            assertEquals(ProviderEditorState(ProviderClass.NETWORK, model.endpoint, model.id), selected)
            assertNull(selected.keyChange())
            val setting = selected.setting(original)
            assertEquals(model.id, setting.model)
            assertEquals(model.endpoint, setting.endpoint)
        }
        assertFalse(draft.openCode(go).setting(original).hasKey)
    }

    @Test
    fun loadsBothPublicCatalogsOffTheCallerThreadAndRetainsPartialResults() = runBlocking {
        val caller = Thread.currentThread()
        val result = loadOpenCodeListings { isGo ->
            assertNotSame(caller, Thread.currentThread())
            if (isGo) throw IOException("offline")
            listOf(standard)
        }
        assertTrue(result.go.isEmpty())
        assertEquals(listOf(standard), result.visible(OpenCodeTab.FREE, ""))
    }
}
