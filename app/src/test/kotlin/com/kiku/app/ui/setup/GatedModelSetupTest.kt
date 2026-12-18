package com.kiku.app.ui.setup

import com.kiku.app.controller.AppSnapshot
import com.kiku.app.controller.ModelRow
import com.kiku.app.controller.ModelUiState
import com.kiku.core.SlotName
import com.kiku.pipeline.model.KikuCatalogue
import org.junit.Assert.assertEquals
import org.junit.Test

class GatedModelSetupTest {
    private val live = requireNotNull(KikuCatalogue.defaultFor(SlotName.LIVE_ASR))
    private val standard = ModelRow(live, ModelUiState.NotDownloaded)
    private val gated = ModelRow(
        requireNotNull(KikuCatalogue.pack("live-voxnexus-en-zh-int8")), ModelUiState.NotDownloaded
    )

    @Test
    fun `first run never offers a gated model even if the catalogue order changes`() {
        val snapshot = AppSnapshot(models = listOf(gated, standard))
        assertEquals(listOf(standard), requiredModelRows(snapshot))
        assertEquals(emptyList<ModelRow>(), requiredModelRows(snapshot.copy(models = listOf(gated))))
    }

    @Test
    fun `setup review counts a selected gated pack but bulk download must not start it`() {
        val vad = ModelRow(requireNotNull(KikuCatalogue.defaultFor(SlotName.VAD)), ModelUiState.NotDownloaded)
        val snapshot = AppSnapshot(
            models = listOf(standard, gated, vad),
            selectedModels = mapOf(SlotName.LIVE_ASR.name to gated.pack.id)
        )
        val rows = requiredModelRows(snapshot)
        assertEquals(listOf(gated, vad), rows)
        assertEquals(listOf(vad), setupDownloads(rows))
    }
}
