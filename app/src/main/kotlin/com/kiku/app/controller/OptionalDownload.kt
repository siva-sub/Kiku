package com.kiku.app.controller

internal fun AppEnvironment.downloadEngine(optionalEngines: OptionalEngineSelection, id: String) {
    if (!com.kiku.ml.optional.OptionalEngines.available()) return
    update {
        it.copy(
            status = "Downloading ${optionalEngines.label(id)}",
            optionalEngines = optionalEngines.rows(busy = id)
        )
    }
    optionalEngines.download(
        id,
        onProgress = { fraction ->
            update {
                it.copy(
                    status = "Downloading ${optionalEngines.label(id)}: ${(fraction * 100).toInt()}%"
                )
            }
        }
    ) { failure ->
        optionalEngines.close()
        update {
            it.copy(
                status = "Ready",
                error = failure?.let { error -> "Download failed: ${error.message ?: error::class.simpleName}" },
                optionalEngines = optionalEngines.rows()
            )
        }
    }
}
