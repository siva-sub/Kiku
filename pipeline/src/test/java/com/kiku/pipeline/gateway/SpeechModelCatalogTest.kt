package com.kiku.pipeline.gateway

import org.junit.Assert.assertEquals
import org.junit.Test

class SpeechModelCatalogTest {
    @Test fun combinesOnlyCompatibleLiveAndFileVariantsInTheSameLanguage() {
        val response = """{"stt":[
          {"canonical_name":"nova-3-general","languages":["en","zh","unsafe tag"],"streaming":true},
          {"canonical_name":"nova-3-general","languages":["en","ms"],"batch":true},
          {"canonical_name":"nova-2-meeting","languages":["en"],"streaming":true,"batch":true},
          {"canonical_name":"/invalid","languages":["en"],"streaming":true,"batch":true},
          {"canonical_name":"wrong","languages":["en"],"streaming":true},
          {"canonical_name":"wrong","languages":["ta"],"batch":true},
          {"canonical_name":"file-only","languages":["ta"],"streaming":"true","batch":true}],
          "tts":[{"name":"aura"}]}"""
        val result = SpeechModelCatalog.parse(ProviderClass.DEEPGRAM, response) as ModelList.Loaded
        assertEquals(listOf("nova-3-general", "nova-2-meeting"), result.models.map { it.id })
        assertEquals(listOf("en"), result.models.first().languages)
    }

    @Test fun neverConvertsAnElevenLabsVoiceOrASocketIdToAFileModel() {
        val response = """[{"model_id":"eleven_v3","can_do_text_to_speech":true},
            {"model_id":"scribe_v2_realtime"}, {"model_id":"scribe_v2"}]"""
        val result = SpeechModelCatalog.parse(ProviderClass.ELEVENLABS, response) as ModelList.Loaded
        assertEquals(listOf("scribe_v2"), result.models.map { it.id })
        assertEquals(ModelList.Loaded(emptyList()), SpeechModelCatalog.parse(ProviderClass.ELEVENLABS,
            """[{"model_id":"eleven_v3"}]"""))
    }

    @Test fun errorsAreNotLists() {
        for (bad in listOf("{}", "[", """{"error":true,"stt":[]}""", """{"stt":[],"stt":[]}""")) {
            assertEquals(ModelList.Unavailable, SpeechModelCatalog.parse(ProviderClass.DEEPGRAM, bad))
        }
    }
}
