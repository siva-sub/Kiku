package com.kiku.app.controller

import com.kiku.pipeline.gateway.ProviderClass
import com.kiku.pipeline.gateway.Role
import com.kiku.pipeline.gateway.ThinkingLevel
import com.kiku.pipeline.gateway.ThinkingOverride
import kotlinx.coroutines.currentCoroutineContext
import java.net.URI

internal val textRoles = listOf(Role.SUGGESTIONS, Role.NOTES, Role.CHAT)

internal fun AppSnapshot.usesDeepSeek(role: Role): Boolean = aiEnabled && role in textRoles && providers.any {
    it.role == role && it.providerClass == ProviderClass.NETWORK && runCatching {
        val url = URI(it.endpoint)
        url.scheme.equals("https", true) && url.host.equals("api.deepseek.com", true) &&
            url.userInfo == null && url.port in setOf(-1, 443)
    }.getOrDefault(false)
}

/** Legacy direct profiles have no discovery data and keep the original menu. */
internal fun AppSnapshot.allowedThinkingLevels(role: Role): List<ThinkingLevel> {
    if (!usesDeepSeek(role)) return listOf(ThinkingLevel.OFF)
    val advertised = tuningFor(role)?.efforts ?: return ThinkingLevel.entries
    return ThinkingLevel.entries.filter {
        it == ThinkingLevel.OFF || it.name.lowercase() in advertised
    }
}

internal suspend fun AppSnapshot.requestThinking(role: Role): ThinkingLevel {
    val requested = currentCoroutineContext()[ThinkingOverride]?.level ?: thinkingFor(role)
    // A model change can leave a pending override above the new model’s supported levels.
    return allowedThinkingLevels(role).last { it <= requested }
}

internal fun AppEnvironment.loadThinking(): Map<Role, ThinkingLevel> = textRoles.associateWith { role ->
    val saved = preferences.getString("thinking.${role.name}", null)
    ThinkingLevel.entries.firstOrNull { it.name == saved } ?: ThinkingLevel.OFF
}

internal fun AppEnvironment.refreshProviderPreferences(settings: List<ProviderSetting>? = null) {
    update { state ->
        state.copy(
            providers = (settings ?: state.providers).map { it.copy(tuning = modelTuning.load(it)) },
            thinkingLevels = loadThinking()
        )
    }
}

internal fun AppEnvironment.chooseThinking(role: Role, level: ThinkingLevel) {
    val state = snapshot.value
    if (!state.usesDeepSeek(role) || level !in state.allowedThinkingLevels(role)) return
    preferences.edit().putString("thinking.${role.name}", level.name).apply()
    refreshProviderPreferences()
}
