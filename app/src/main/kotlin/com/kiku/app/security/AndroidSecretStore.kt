package com.kiku.app.security

import android.content.Context
import com.kiku.pipeline.gateway.ProviderProfileKey
import com.kiku.pipeline.gateway.ProviderSecretStore
import com.kiku.pipeline.gateway.Role
import java.io.File

/**
 * Provider API keys under a Keystore-backed AEAD (ADR-0022 rule 5).
 *
 * The encrypted file name is [ProviderProfileKey.secretName], which includes role, class and a hash of the
 * normalized endpoint. A key therefore cannot be read for a different host, scheme, port or base path, and
 * moving one encrypted blob onto another profile name fails authentication.
 *
 * `has` authenticates the stored blob, so a corrupted key is reported absent and the provider is disabled
 * rather than retried with garbage. There is no export method and no plaintext file. The old role-wide name
 * is readable only through [legacy]/[removeLegacy] for the one-way migration, never as an active key.
 */
class AndroidSecretStore private constructor(
    private val store: EncryptedFileStore
) : ProviderSecretStore {

    constructor(context: Context, keyAlias: String = "kiku.provider.keys.v1") : this(
        EncryptedFileStore(
            root = File(context.filesDir, "secure/provider-keys"),
            aead = KeystoreAead(keyAlias),
            scope = "provider-key"
        )
    )

    internal constructor(root: File, aead: Aead) : this(EncryptedFileStore(root, aead, "provider-key"))

    override fun get(profile: ProviderProfileKey): String? =
        store.read(profile.secretName)?.toString(Charsets.UTF_8)

    override fun put(profile: ProviderProfileKey, key: String) {
        require(key.isNotBlank()) { "provider key must not be blank" }
        store.write(profile.secretName, key.toByteArray(Charsets.UTF_8))
    }

    override fun remove(profile: ProviderProfileKey) {
        store.delete(profile.secretName)
    }

    override fun has(profile: ProviderProfileKey): Boolean =
        runCatching { store.read(profile.secretName) != null }.getOrDefault(false)

    override fun legacy(role: Role): String? =
        runCatching { store.read(legacyName(role))?.toString(Charsets.UTF_8) }.getOrNull()

    override fun removeLegacy(role: Role) {
        store.delete(legacyName(role))
    }

    private fun legacyName(role: Role): String = role.name.lowercase()
}
