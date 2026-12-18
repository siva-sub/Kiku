package com.kiku.pipeline.gateway

import java.net.URI
import java.util.UUID

/** Catalog family and wire protocol are determined by the selected endpoint, not the model id. */
internal enum class OpenCodeFamily(root: String) {
    GO("https://opencode.ai/inference/go"),
    STANDARD("https://opencode.ai/inference");

    val chatBase = "$root/openai/v1"
    val responses = "$chatBase/responses"
    val catalog = "$root/v1/models"

    /** Go requires a session even for probes, which never borrow a meeting identity. */
    fun session(alias: UUID? = null): UUID? = if (this == GO) alias ?: UUID.randomUUID() else null

    companion object {
        fun forPlan(go: Boolean): OpenCodeFamily = if (go) GO else STANDARD

        fun from(endpoint: String, providerClass: ProviderClass): OpenCodeFamily? {
            if (providerClass != ProviderClass.NETWORK) return null
            val uri = URI(endpoint)
            if (!uri.isDirectApi("opencode.ai")) return null
            val canonical = "https://opencode.ai" + uri.rawPath.trimEnd('/')
            return entries.firstOrNull { canonical == it.chatBase || canonical == it.responses }
        }
    }
}
