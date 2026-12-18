package com.kiku.app.ui.setup

import androidx.annotation.DrawableRes
import com.kiku.core.SlotName
import com.kiku.pipeline.gateway.ProviderClass
import com.kiku.pipeline.gateway.ProviderClassPolicy
import com.kiku.pipeline.gateway.Role

/**
 * The task-first projection shared by Settings and onboarding: one row per role, the provider that answers
 * it, the local pack behind that role, and only the provider classes the role can actually use.
 */
data class SetupTask(
    val role: Role,
    val slot: SlotName?,
    val localModelSlot: String,
    @param:DrawableRes val icon: Int
)

fun setupTasks(): List<SetupTask> = listOf(
    SetupTask(Role.ASR, SlotName.LIVE_ASR, "Speech recognition", com.kiku.app.R.drawable.ic_mic),
    SetupTask(Role.NOTES, SlotName.NOTES, "Summaries", com.kiku.app.R.drawable.ic_notes),
    SetupTask(Role.CHAT, SlotName.NOTES, "Chat across meetings", com.kiku.app.R.drawable.ic_chat),
    SetupTask(Role.SUGGESTIONS, SlotName.NOTES, "Live assistance", com.kiku.app.R.drawable.ic_chat),
    SetupTask(Role.EMBEDDINGS, SlotName.EMBEDDING, "Search and retrieval", com.kiku.app.R.drawable.ic_search)
)

/** ADR-0022: a network endpoint is offered for ASR and notes only; the system recogniser is ASR-only. */
fun supportedProviderClasses(role: Role): List<ProviderClass> = ProviderClassPolicy.supportedClasses(role)

/** The three slots a first meeting needs; the rest of the catalogue stays an explicit download. */
val REQUIRED_SETUP_SLOTS = listOf(SlotName.LIVE_ASR, SlotName.VAD, SlotName.NOTES)
