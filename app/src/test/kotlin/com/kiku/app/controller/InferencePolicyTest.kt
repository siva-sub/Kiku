package com.kiku.app.controller

import com.kiku.pipeline.gateway.ProviderClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InferencePolicyTest {
    @Test fun splitChatFromLargeNotesWithoutOverwritingAnExplicitSelection() {
        assertFalse(attuneChatChoice(null, null))
        assertTrue(attuneChatChoice(null, true))
        assertFalse(attuneChatChoice(false, true))
        assertTrue(attuneChatChoice(true, false))
    }

    @Test fun onlyScreenedRoutedSpeechNeedsAnAnonymousVoiceGallery() {
        assertFalse(openSpeakerMatcher(routed = true, screen = false, providerLabels = false))
        assertFalse(openSpeakerMatcher(routed = false, screen = true, providerLabels = true))
        assertTrue(openSpeakerMatcher(routed = false, screen = false, providerLabels = false))
        assertTrue(openSpeakerMatcher(routed = true, screen = true, providerLabels = false))
    }

    @Test fun fullLocalSearchNeverOpensAnotherEmbeddingModelOnTopOfLiveSpeech() {
        assertTrue(allowLocalEmbeddings(live = true, provider = ProviderClass.ON_DEVICE, cacheReady = true))
        assertFalse(allowLocalEmbeddings(live = true, provider = ProviderClass.NETWORK, cacheReady = true))
        assertEquals(false, allowLocalEmbeddings(live = true, provider = ProviderClass.ON_DEVICE))
        assertEquals(true, allowLocalEmbeddings(live = false, provider = ProviderClass.ON_DEVICE))
        assertEquals(false, allowLocalEmbeddings(live = false, provider = ProviderClass.NETWORK))
    }
}
