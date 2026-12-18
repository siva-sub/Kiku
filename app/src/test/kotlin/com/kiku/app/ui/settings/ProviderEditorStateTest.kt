package com.kiku.app.ui.settings

import com.kiku.app.controller.ProviderSetting
import com.kiku.pipeline.gateway.ProviderClass
import com.kiku.pipeline.gateway.ProviderClassPolicy
import com.kiku.pipeline.gateway.ProviderConfiguration
import com.kiku.pipeline.gateway.ProviderId
import com.kiku.pipeline.gateway.ProviderProfileConfig
import com.kiku.pipeline.gateway.ProviderReadiness
import com.kiku.pipeline.gateway.Role
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderEditorStateTest {
    @Test
    fun endpointEditDropsDraftCredentialsAndRequiresFreshHttpApproval() {
        val original = ProviderEditorState(ProviderClass.LOCAL_SERVER, "http://192.168.1.2/v1", "m",
            allowInsecureLocal = true, key = "fixture", removeKey = true)
        val changed = original.changeEndpoint("http://192.168.1.3/v1")
        assertFalse(changed.allowInsecureLocal)
        assertEquals("", changed.key)
        assertFalse(changed.removeKey)
        assertNull(changed.keyChange())
    }

    @Test
    fun savedKeyOnlyAppliesAtTheOriginalEndpointIncludingItsPath() {
        val base = "https://opencode.ai/inference/go/openai/v1"
        val original = ProviderSetting(Role.NOTES, ProviderClass.NETWORK, base, "first", hasKey = true)
        val draft = providerEditorState(original)
        assertTrue(draft.copy(model = "other").setting(original).hasKey)
        val changed = draft.changeEndpoint("$base/responses").setting(original)
        assertEquals("$base/responses", changed.endpoint)
        assertFalse(changed.hasKey)
    }

    @Test
    fun pickingACloudPresetNeverReusesThePreviousHostKey() {
        val original = ProviderEditorState(ProviderClass.NETWORK, "https://old.example.test/v1", "old", key = "fixture")
        val deepSeek = original.deepSeek()
        val xiaomi = original.mimo()
        assertEquals("https://api.xiaomimimo.com/v1", xiaomi.endpoint)
        assertEquals("mimo-v2.6-flash", xiaomi.model)
        assertNull(xiaomi.keyChange())
        assertFalse(xiaomi.allowInsecureLocal)
        assertEquals("https://api.deepseek.com/v1", deepSeek.endpoint)
        assertEquals("deepseek-flash", deepSeek.model)
        assertFalse(deepSeek.allowInsecureLocal)
        assertNull(deepSeek.keyChange())
        assertEquals("https://api.deepseek.com/v1", deepSeek.changeEndpoint(
            "https://api.deepseek.com/v1/chat/completions/").baseUrl())
        assertEquals("https://proxy.example.test/custom", original.changeEndpoint(
            "https://proxy.example.test/custom").baseUrl())
    }

    @Test
    fun deepgramDiarizationRoundTripsThroughTheEditor() {
        val profile = ProviderConfiguration(
            Role.ASR, ProviderClass.DEEPGRAM, ProviderId("deepgram"),
            "https://api.deepgram.com", "nova-3", false, true, true, ProviderReadiness.Ready,
            ProviderClassPolicy.supportedClasses(Role.ASR),
            mapOf(ProviderClass.DEEPGRAM to ProviderProfileConfig(
                "https://api.deepgram.com", "nova-3", false, diarize = true
            ))
        )
        val setting = ProviderSetting(
            role = Role.ASR, providerClass = ProviderClass.DEEPGRAM,
            endpoint = "https://api.deepgram.com", model = "nova-3",
            hasKey = true, diarize = true, configuration = profile
        )
        val draft = providerEditorState(setting)
        assertTrue(draft.diarize)
        assertTrue(draft.setting(setting).diarize)
        // Switching to another class must not carry Deepgram's flag.
        assertFalse(draft.copy(providerClass = ProviderClass.NETWORK).setting(setting).diarize)
    }

    @Test
    fun switchingRouteUsesItsOwnSavedProfileWithoutCopyingACloudKey() {
        val profile = ProviderConfiguration(Role.CHAT, ProviderClass.NETWORK, ProviderId("openai-compatible"),
            "https://cloud.example/v1", "cloud", false, false, true, ProviderReadiness.Ready,
            ProviderClassPolicy.supportedClasses(Role.CHAT), mapOf(
                ProviderClass.LOCAL_SERVER to ProviderProfileConfig("http://192.168.1.2/v1", "local", true)
            ))
        val setting = ProviderSetting(Role.CHAT, ProviderClass.NETWORK, profile.endpoint, profile.model,
            hasKey = true, configuration = profile)
        val draft = providerEditorState(setting, ProviderClass.LOCAL_SERVER)
        assertEquals("http://192.168.1.2/v1", draft.endpoint)
        assertEquals("local", draft.model)
        assertEquals("", draft.key)
        assertEquals(true, draft.allowInsecureLocal)
        assertEquals(ProviderEditorState(ProviderClass.ON_DEVICE), providerEditorState(setting, ProviderClass.ON_DEVICE))
    }

    @Test
    fun absentSavedProfileStartsBlankInsteadOfInheritingAnotherEndpoint() {
        val original = ProviderSetting(Role.NOTES, ProviderClass.NETWORK, "https://cloud.example/v1", "cloud")
        assertEquals(ProviderEditorState(ProviderClass.LOCAL_SERVER),
            providerEditorState(original, ProviderClass.LOCAL_SERVER))
    }

    @Test
    fun explicitKeyRemovalIsDistinctFromLeavingTheSavedKeyAlone() {
        assertNull(ProviderEditorState(ProviderClass.NETWORK).keyChange())
        assertEquals("", ProviderEditorState(ProviderClass.NETWORK, removeKey = true).keyChange())
        assertEquals("replacement", ProviderEditorState(ProviderClass.NETWORK, key = " replacement ").keyChange())
    }

    @Test
    fun nonEgressSettingCannotRetainAnEndpointOrHttpOptIn() {
        val draft = ProviderEditorState(ProviderClass.ON_DEVICE, "http://192.168.1.2/v1", "m", true)
        val saved = draft.setting(ProviderSetting(Role.CHAT))
        assertEquals("", saved.endpoint)
        assertEquals("", saved.model)
        assertFalse(saved.allowInsecureLocal)
    }
}
