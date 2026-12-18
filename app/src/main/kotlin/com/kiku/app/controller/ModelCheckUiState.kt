package com.kiku.app.controller

import com.kiku.app.models.runtime.ModelRuntimeCheckResult

/** A file download, successful model load and actual inference are deliberately separate claims. */
data class ModelCheckUiState(
    val runningPackId: String? = null,
    val results: Map<String, ModelRuntimeCheckResult> = emptyMap(),
    val error: String? = null
)
