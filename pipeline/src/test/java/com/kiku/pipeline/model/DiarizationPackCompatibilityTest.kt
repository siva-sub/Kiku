package com.kiku.pipeline.model

import com.kiku.core.SlotName
import org.junit.Assert.*
import org.junit.Test

class DiarizationPackCompatibilityTest {
    @Test fun `the default diarization pack contains the two actually tested LiteRT graphs`() {
        val pack = requireNotNull(KikuCatalogue.defaultFor(SlotName.DIARIZATION))
        assertEquals(setOf("pyannote-segmentation.tflite", "wespeaker-resnet34.tflite"),
            pack.artifacts.map { it.name }.toSet())
        assertEquals(33_878_336L, pack.downloadBytes)
        assertTrue(pack.artifacts.all { it.deliverable.pinnedUrl.contains("/soniqo/") })
    }

    @Test fun `enrolment shares the exact diarization embedding artifact`() {
        val diarize = requireNotNull(KikuCatalogue.defaultFor(SlotName.DIARIZATION))
        val enrol = requireNotNull(KikuCatalogue.defaultFor(SlotName.SPEAKER_EMBEDDING))
        assertEquals(enrol.artifacts.single().deliverable,
            diarize.artifacts.single { it.name == "wespeaker-resnet34.tflite" }.deliverable)
    }
}
