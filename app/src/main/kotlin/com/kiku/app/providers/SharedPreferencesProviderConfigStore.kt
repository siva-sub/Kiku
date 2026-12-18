package com.kiku.app.providers

import android.content.Context
import com.kiku.pipeline.gateway.ProviderClass
import com.kiku.pipeline.gateway.ProviderConfigStore
import com.kiku.pipeline.gateway.ProviderProfileConfig
import com.kiku.pipeline.gateway.Role

/** The small string surface a settings store needs; implemented by SharedPreferences and by test fakes. */
internal interface ProviderPreferences {
    fun string(key: String): String?
    fun contains(key: String): Boolean
    fun put(values: Map<String, String>)
    fun remove(keys: Set<String>)
}

private class AndroidProviderPreferences(private val prefs: android.content.SharedPreferences) : ProviderPreferences {
    override fun string(key: String): String? = prefs.getString(key, null)
    override fun contains(key: String): Boolean = prefs.contains(key)

    override fun put(values: Map<String, String>) {
        val editor = prefs.edit()
        values.forEach { (key, value) -> editor.putString(key, value) }
        editor.apply()
    }

    override fun remove(keys: Set<String>) {
        val editor = prefs.edit()
        keys.forEach(editor::remove)
        editor.apply()
    }
}

/**
 * Endpoint/model profiles only. Keys are deliberately not here: they belong in the Keystore-backed
 * [com.kiku.app.security.AndroidSecretStore] (ADR-0022 rule 5).
 *
 * New layout is one profile per role and class, so switching local/cloud preserves both. The two old
 * role-wide keys are exposed only through [legacyProfile] and are removed after a one-way migration.
 */
class SharedPreferencesProviderConfigStore internal constructor(
    private val prefs: ProviderPreferences
) : ProviderConfigStore {

    constructor(context: Context) : this(
        AndroidProviderPreferences(context.getSharedPreferences("kiku.providers", Context.MODE_PRIVATE))
    )

    override fun selectedClass(role: Role): ProviderClass? =
        prefs.string(selectedKey(role))?.let { runCatching { ProviderClass.valueOf(it) }.getOrNull() }

    override fun putSelectedClass(role: Role, providerClass: ProviderClass) {
        prefs.put(mapOf(selectedKey(role) to providerClass.name))
    }

    override fun profile(role: Role, providerClass: ProviderClass): ProviderProfileConfig? {
        val prefix = prefix(role, providerClass)
        val endpointKey = "$prefix.endpoint"
        val modelKey = "$prefix.model"
        val optInKey = "$prefix.allowInsecureLocal"
        val diarizeKey = "$prefix.diarize"
        if (!prefs.contains(endpointKey) && !prefs.contains(modelKey) && !prefs.contains(optInKey)) return null
        return ProviderProfileConfig(
            endpoint = prefs.string(endpointKey).orEmpty(),
            model = prefs.string(modelKey).orEmpty(),
            allowInsecureLocal = prefs.string(optInKey) == "true",
            diarize = prefs.string(diarizeKey) == "true"
        )
    }

    override fun putProfile(role: Role, providerClass: ProviderClass, profile: ProviderProfileConfig) {
        val prefix = prefix(role, providerClass)
        prefs.put(
            mapOf(
                "$prefix.endpoint" to profile.endpoint,
                "$prefix.model" to profile.model,
                "$prefix.allowInsecureLocal" to profile.allowInsecureLocal.toString(),
                "$prefix.diarize" to profile.diarize.toString()
            )
        )
    }

    override fun clearProfile(role: Role, providerClass: ProviderClass) {
        val prefix = prefix(role, providerClass)
        prefs.remove(setOf("$prefix.endpoint", "$prefix.model", "$prefix.allowInsecureLocal", "$prefix.diarize"))
    }

    override fun legacyProfile(role: Role): ProviderProfileConfig? {
        val endpointKey = legacyKey(role, "endpoint")
        val modelKey = legacyKey(role, "model")
        if (!prefs.contains(endpointKey) && !prefs.contains(modelKey)) return null
        return ProviderProfileConfig(
            endpoint = prefs.string(endpointKey).orEmpty(),
            model = prefs.string(modelKey).orEmpty(),
            allowInsecureLocal = false
        )
    }

    override fun clearLegacy(role: Role) {
        prefs.remove(setOf(legacyKey(role, "endpoint"), legacyKey(role, "model")))
    }

    private fun selectedKey(role: Role) = "${role.name.lowercase()}.selected"

    private fun prefix(role: Role, providerClass: ProviderClass) =
        "${role.name.lowercase()}.${providerClass.name.lowercase()}"

    private fun legacyKey(role: Role, field: String) = "${role.name.lowercase()}.$field"
}
