package com.kiku.pipeline.gateway

/**
 * One-way import of the pre-profile layout. It runs only when no new selection exists, so a newer save is
 * never overwritten. A legacy key moves only to a validated cloud endpoint, even if its model is not yet
 * configured. Otherwise the key stays encrypted and unused, never attached to a local profile. An old
 * cleartext local profile keeps its opt-in off until the reader explicitly enables it.
 */
internal class LegacyProviderMigration(
    private val configStore: ProviderConfigStore,
    private val secrets: ProviderSecretStore
) {

    /** Returns the class that became selected, or null when there was nothing safe to migrate. */
    fun migrate(role: Role, legacyClass: ProviderClass?): ProviderClass? {
        if (legacyClass == null || configStore.selectedClass(role) != null) return null
        if (!ProviderClassPolicy.supports(role, legacyClass)) return null
        val legacy = configStore.legacyProfile(role) ?: return null
        if (!legacyClass.mayEgress) {
            configStore.putSelectedClass(role, legacyClass)
            configStore.clearLegacy(role)
            // An inactive role-wide key has no proven endpoint. Keep it encrypted and unused rather
            // than deleting a credential merely because the selected route is now on-device.
            return legacyClass
        }
        val endpoint = legacy.endpoint.trim().trimEnd('/')
        val model = legacy.model.trim()
        val validation = if (endpoint.isNotBlank()) {
            EndpointPolicy.validate(endpoint, legacyClass, allowInsecureLocal = false)
        } else {
            EndpointValidation.Invalid("endpoint is empty", ProviderFailureCode.ENDPOINT_MISSING)
        }
        val stored = if (validation is EndpointValidation.Valid) validation.baseUrl else endpoint
        configStore.putProfile(role, legacyClass, ProviderProfileConfig(stored, model, allowInsecureLocal = false))
        configStore.putSelectedClass(role, legacyClass)
        if (validation is EndpointValidation.Valid && legacyClass == ProviderClass.NETWORK) {
            secrets.legacy(role)?.let { oldKey ->
                secrets.put(ProviderProfileKey(role, legacyClass, validation.baseUrl), oldKey)
                secrets.removeLegacy(role)
            }
        }
        configStore.clearLegacy(role)
        return legacyClass
    }
}
