package com.kiku.pipeline.gateway

import java.util.concurrent.ConcurrentHashMap

/**
 * One non-secret endpoint profile. Cleartext local HTTP is opt-in per profile and defaults off; the flag is
 * never inferred from a legacy value, so an old `http://` profile opens disabled until the reader opts in.
 */
data class ProviderProfileConfig(
    val endpoint: String = "",
    val model: String = "",
    val allowInsecureLocal: Boolean = false,
    /** Explicit opt-in to provider speaker labels for speech files and streams. */
    val diarize: Boolean = false
)

/**
 * Non-secret provider configuration: the selected class and one endpoint/model profile per class.
 *
 * Keeping profiles separate is what lets a reader switch between their LAN server and a cloud endpoint
 * without discarding either. Keys never live here (see [ProviderSecretStore]).
 */
interface ProviderConfigStore {
    fun selectedClass(role: Role): ProviderClass?
    fun putSelectedClass(role: Role, providerClass: ProviderClass)
    fun profile(role: Role, providerClass: ProviderClass): ProviderProfileConfig?
    fun putProfile(role: Role, providerClass: ProviderClass, profile: ProviderProfileConfig)
    fun clearProfile(role: Role, providerClass: ProviderClass)

    /** The selected class's endpoint/model, retained for callers that only need the active route. */
    fun endpoint(role: Role): String? =
        selectedClass(role)?.let { profile(role, it)?.endpoint?.takeIf(String::isNotBlank) }

    fun model(role: Role): String? =
        selectedClass(role)?.let { profile(role, it)?.model?.takeIf(String::isNotBlank) }

    /** A pre-profile entry. It is migrated only by [ProviderGateway.migrateLegacy], never read as active. */
    fun legacyProfile(role: Role): ProviderProfileConfig? = null

    fun clearLegacy(role: Role) = Unit
}

class InMemoryProviderConfigStore : ProviderConfigStore {
    private val selected = ConcurrentHashMap<Role, ProviderClass>()
    private val profiles = ConcurrentHashMap<Pair<Role, ProviderClass>, ProviderProfileConfig>()
    private val legacy = ConcurrentHashMap<Role, ProviderProfileConfig>()

    override fun selectedClass(role: Role): ProviderClass? = selected[role]

    override fun putSelectedClass(role: Role, providerClass: ProviderClass) {
        selected[role] = providerClass
    }

    override fun profile(role: Role, providerClass: ProviderClass): ProviderProfileConfig? =
        profiles[role to providerClass]

    override fun putProfile(role: Role, providerClass: ProviderClass, profile: ProviderProfileConfig) {
        profiles[role to providerClass] = profile
    }

    override fun clearProfile(role: Role, providerClass: ProviderClass) {
        profiles.remove(role to providerClass)
    }

    override fun legacyProfile(role: Role): ProviderProfileConfig? = legacy[role]

    override fun clearLegacy(role: Role) {
        legacy.remove(role)
    }

    fun putLegacy(role: Role, profile: ProviderProfileConfig) {
        legacy[role] = profile
    }
}

/**
 * The API keys. Implementations wrap them with an Android Keystore-backed AEAD and expose no export path.
 * [ProviderProfileKey] includes the endpoint, so a key is only ever asked for under the exact profile that
 * stored it.
 */
interface ProviderSecretStore {
    fun get(profile: ProviderProfileKey): String?
    fun put(profile: ProviderProfileKey, key: String)
    fun remove(profile: ProviderProfileKey)
    fun has(profile: ProviderProfileKey): Boolean

    /** Pre-profile key name, used only by the one-way migration. */
    fun legacy(role: Role): String? = null

    fun removeLegacy(role: Role) = Unit
}

class InMemoryProviderSecretStore : ProviderSecretStore {
    private val keys = ConcurrentHashMap<ProviderProfileKey, String>()
    private val legacyKeys = ConcurrentHashMap<Role, String>()

    override fun get(profile: ProviderProfileKey): String? = keys[profile]
    override fun put(profile: ProviderProfileKey, key: String) { keys[profile] = key }
    override fun remove(profile: ProviderProfileKey) { keys.remove(profile) }
    override fun has(profile: ProviderProfileKey): Boolean = keys.containsKey(profile)
    override fun legacy(role: Role): String? = legacyKeys[role]
    override fun removeLegacy(role: Role) { legacyKeys.remove(role) }

    fun putLegacy(role: Role, key: String) {
        legacyKeys[role] = key
    }
}

object NoProviderSecrets : ProviderSecretStore {
    override fun get(profile: ProviderProfileKey): String? = null
    override fun put(profile: ProviderProfileKey, key: String) = Unit
    override fun remove(profile: ProviderProfileKey) = Unit
    override fun has(profile: ProviderProfileKey): Boolean = false
}
