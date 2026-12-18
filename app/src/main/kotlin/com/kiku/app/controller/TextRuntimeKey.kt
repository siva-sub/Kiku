package com.kiku.app.controller

import com.kiku.pipeline.gateway.ProviderClass

/**
 * The identity of a cached text runtime. Every field that changes which weights or endpoint answer is part of
 * the key, so a model, provider or endpoint change invalidates the cached generator instead of silently reusing
 * the old one.
 */
internal data class TextRuntimeKey(
    val providerClass: ProviderClass,
    val providerId: String,
    val endpoint: String,
    val model: String,
    val localPackId: String?
) {
    fun value(): String = listOf(
        providerClass.name,
        providerId,
        endpoint,
        model,
        localPackId.orEmpty()
    ).joinToString("|")
}

/** The one text model on the device at a time. Notes and suggestions take turns rather than loading two. */
internal enum class TextOwner { NOTES, QUERY }
