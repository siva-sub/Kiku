package com.kiku.app.controller

import com.kiku.pipeline.gateway.ModelTuning
import com.kiku.pipeline.gateway.ProviderClass
import com.kiku.pipeline.gateway.ProviderConfiguration
import com.kiku.pipeline.gateway.ProviderConnectionResult
import com.kiku.pipeline.gateway.ProviderFailureCode
import com.kiku.pipeline.gateway.Role

/**
 * The explicit connection check, projected without touching [AppSnapshot].
 *
 * `Reachability` and `inference` are separate outcomes in [ProviderConnectionResult]; this state only says
 * whether a check is idle, running, completed, or was refused before any socket opened.
 */
sealed interface ProviderConnectionCheck {
    val role: Role
    val providerClass: ProviderClass

    data class Idle(override val role: Role, override val providerClass: ProviderClass) : ProviderConnectionCheck

    data class Running(override val role: Role, override val providerClass: ProviderClass) : ProviderConnectionCheck

    data class Completed(val result: ProviderConnectionResult) : ProviderConnectionCheck {
        override val role: Role get() = result.role
        override val providerClass: ProviderClass get() = result.providerClass
    }

    data class Refused(
        override val role: Role,
        override val providerClass: ProviderClass,
        val code: ProviderFailureCode,
        val detail: String
    ) : ProviderConnectionCheck
}

/** A provider settings edit, including the per-profile cleartext opt-in the old card did not carry. */
data class ProviderSaveRequest(
    val role: Role,
    val providerClass: ProviderClass,
    val endpoint: String,
    val model: String,
    val apiKey: String?,
    val allowInsecureLocal: Boolean = false,
    val diarize: Boolean = false,
    val tuning: ModelTuning? = null
)

internal fun ProviderSetting.saveRequest(key: String?) = ProviderSaveRequest(
    role, providerClass, endpoint, model, key, allowInsecureLocal, diarize, tuning
)

internal fun ProviderConfiguration.setting() = ProviderSetting(
    role, providerClass, endpoint, model, hasKey, allowInsecureLocal, diarize, this
)
