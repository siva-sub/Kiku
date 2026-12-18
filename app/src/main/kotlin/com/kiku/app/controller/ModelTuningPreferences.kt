package com.kiku.app.controller

import android.content.SharedPreferences
import com.kiku.pipeline.gateway.ModelTuning
import com.kiku.pipeline.gateway.ProviderClass
import com.kiku.pipeline.gateway.Role
import com.kiku.pipeline.gateway.ThinkingLevel

private const val DEEPSEEK = "https://api.deepseek.com/v1"
private val modelId = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")

/** One active choice per task. A null string removes that field in the same edit as the new choice. */
internal class ModelTuningPreferences(
    private val read: (String) -> String?,
    private val write: (Map<String, String?>) -> Unit
) {
    constructor(prefs: SharedPreferences) : this({ prefs.getString(it, null) }, { changes ->
        val edit = prefs.edit()
        changes.forEach { (key, value) -> edit.putString(key, value) }
        edit.apply()
    })

    /** Call only after a successful gateway configuration; never serialize a draft or its credential. */
    @Synchronized
    fun save(request: ProviderSaveRequest) = with(request) {
        val choice = tuning?.matching(role, providerClass, endpoint, model)
        val prefix = "tuning.${role.name}."
        write(buildMap {
            put("provider.${role.name}", null) // Retire any legacy selection with this same edit.
            put(prefix + "endpoint", choice?.endpoint)
            put(prefix + "model", choice?.model)
            put(prefix + "context", choice?.context?.toString())
            put(prefix + "input", choice?.input?.toString())
            put(prefix + "output", choice?.output?.toString())
            put(prefix + "budget", choice?.budget?.toString())
            put(prefix + "efforts", choice?.efforts?.joinToString(","))
            // Direct DeepSeek has one source of truth, also editable in the task defaults menu.
            put(prefix + "effort", choice?.takeUnless { it.endpoint == DEEPSEEK }?.effort)
            if (choice?.endpoint == DEEPSEEK) {
                put("thinking.${role.name}", choice.effort?.uppercase() ?: ThinkingLevel.OFF.name)
            }
        })
    }

    /** Read all fields under one lock so a concurrent save cannot mix two models. */
    @Synchronized
    fun load(setting: ProviderSetting): ModelTuning? {
        val prefix = "tuning.${setting.role.name}."
        val endpoint = read(prefix + "endpoint") ?: return null
        val model = read(prefix + "model") ?: return null
        val effort = if (endpoint == DEEPSEEK) read("thinking.${setting.role.name}")?.lowercase()
            else read(prefix + "effort")
        return ModelTuning(
            endpoint, model,
            context = read(prefix + "context")?.toIntOrNull(),
            input = read(prefix + "input")?.toIntOrNull(),
            output = read(prefix + "output")?.toIntOrNull(),
            budget = read(prefix + "budget")?.toIntOrNull(),
            efforts = read(prefix + "efforts")?.split(",").orEmpty(),
            effort = effort
        ).matching(setting.role, setting.providerClass, setting.endpoint, setting.model)
    }
}

internal fun AppSnapshot.tuningFor(role: Role): ModelTuning? = providers.firstOrNull { it.role == role }?.run {
    tuning?.matching(role, providerClass, endpoint, model)
}

private fun ModelTuning.matching(
    role: Role, providerClass: ProviderClass, activeEndpoint: String, activeModel: String
): ModelTuning? = takeIf {
    role in textRoles && providerClass == ProviderClass.NETWORK && isCatalogRoute() &&
        endpoint == activeEndpoint && model == activeModel && modelId.matches(model)
}?.sanitized()
