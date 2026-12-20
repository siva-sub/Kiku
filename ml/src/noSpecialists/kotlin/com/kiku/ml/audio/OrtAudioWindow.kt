package com.kiku.ml.audio

import android.content.res.AssetManager

/** Alternate builds omit the matching ORT Java/JNI pair. */
@Suppress("UNUSED_PARAMETER")
internal fun openAudioWindow(graph: AudioGraph, assets: AssetManager): AudioWindow =
    error("Audio enhancement requires a specialists build")
