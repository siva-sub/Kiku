package com.kiku.ml.acoustic

import java.io.File

/** Alternate builds have no compatible ORT JNI pair. Standalone LiteRT event detection still works. */
@Suppress("UNUSED_PARAMETER")
internal fun openExpressionModel(graph: File, head: File): AcousticModel =
    error("Vocal expression requires a specialists build")
